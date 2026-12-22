/*
 * Copyright (c) 2022 Contributors to the Eclipse Foundation
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information regarding copyright ownership.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.ditto.policies.service.enforcement;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.stream.Stream;

import javax.annotation.Nullable;

import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.entity.id.WithEntityId;
import org.eclipse.ditto.base.model.exceptions.DittoInternalErrorException;
import org.eclipse.ditto.base.model.exceptions.DittoRuntimeException;
import org.eclipse.ditto.base.model.headers.DittoHeaderDefinition;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.headers.DittoHeadersBuilder;
import org.eclipse.ditto.base.model.headers.entitytag.EntityTagMatchers;
import org.eclipse.ditto.base.model.json.FieldType;
import org.eclipse.ditto.base.model.json.JsonSchemaVersion;
import org.eclipse.ditto.base.model.signals.FeatureToggle;
import org.eclipse.ditto.base.model.signals.Signal;
import org.eclipse.ditto.base.model.signals.commands.Command;
import org.eclipse.ditto.base.model.signals.commands.CommandToExceptionRegistry;
import org.eclipse.ditto.base.model.signals.commands.streaming.StreamingSubscriptionCommand;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonFieldSelector;
import org.eclipse.ditto.json.JsonKey;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonObjectBuilder;
import org.eclipse.ditto.json.JsonParseOptions;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.policies.api.Permission;
import org.eclipse.ditto.policies.enforcement.AbstractEnforcementReloaded;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.enforcement.config.NamespacePoliciesConfig;
import org.eclipse.ditto.policies.model.EffectedImports;
import org.eclipse.ditto.policies.model.ImportableType;
import org.eclipse.ditto.policies.model.Label;
import org.eclipse.ditto.policies.model.PoliciesModelFactory;
import org.eclipse.ditto.policies.model.Permissions;
import org.eclipse.ditto.policies.model.PoliciesResourceType;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyEntry;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.PolicyImport;
import org.eclipse.ditto.policies.model.PolicyView;
import org.eclipse.ditto.policies.model.PolicyViewInvalidException;
import org.eclipse.ditto.policies.model.ResourceKey;
import org.eclipse.ditto.policies.model.enforcers.Enforcer;
import org.eclipse.ditto.policies.model.signals.commands.PolicyCommand;
import org.eclipse.ditto.policies.model.signals.commands.PolicyCommandResponse;
import org.eclipse.ditto.policies.model.signals.commands.actions.PolicyActionCommand;
import org.eclipse.ditto.policies.model.signals.commands.actions.TopLevelPolicyActionCommand;
import org.eclipse.ditto.policies.model.signals.commands.exceptions.PolicyCommandToAccessExceptionRegistry;
import org.eclipse.ditto.policies.model.signals.commands.exceptions.PolicyCommandToActionsExceptionRegistry;
import org.eclipse.ditto.policies.model.signals.commands.exceptions.PolicyCommandToModifyExceptionRegistry;
import org.eclipse.ditto.policies.model.signals.commands.exceptions.PolicyNotAccessibleException;
import org.eclipse.ditto.policies.model.signals.commands.exceptions.PolicyPreconditionFailedException;
import org.eclipse.ditto.policies.model.signals.commands.modify.CreatePolicy;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicyImportEntries;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicyImportEntriesResponse;
import org.eclipse.ditto.policies.model.signals.commands.modify.PolicyModifyCommand;
import org.eclipse.ditto.policies.model.signals.commands.query.PolicyQueryCommandResponse;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrievePolicy;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrievePolicyResponse;

/**
 * Authorizes {@link PolicyCommand}s and filters {@link PolicyCommandResponse}s.
 */
public final class PolicyCommandEnforcement
        extends AbstractEnforcementReloaded<Signal<?>, PolicyCommandResponse<?>> {

    /**
     * Json fields that are always shown regardless of authorization.
     */
    private static final JsonFieldSelector POLICY_QUERY_COMMAND_RESPONSE_ALLOWLIST =
            JsonFactory.newFieldSelector(Policy.JsonFields.ID);

    private static final JsonParseOptions JSON_PARSE_OPTIONS_FOR_FIELDS_SELECTOR =
            JsonFactory.newParseOptionsBuilder().withoutUrlDecoding().build();

    private final Function<PolicyId, CompletionStage<Optional<Policy>>> policyResolver;
    private final NamespacePoliciesConfig namespacePoliciesConfig;

    public PolicyCommandEnforcement(
            final Function<PolicyId, CompletionStage<Optional<Policy>>> policyResolver,
            final NamespacePoliciesConfig namespacePoliciesConfig) {
        this.policyResolver = Objects.requireNonNull(policyResolver, "policyResolver");
        this.namespacePoliciesConfig = Objects.requireNonNull(namespacePoliciesConfig, "namespacePoliciesConfig");
    }

    @Override
    public CompletionStage<Signal<?>> authorizeSignal(final Signal<?> signal,
            final PolicyEnforcer unfilteredPolicyEnforcer) {

        if (signal instanceof Command<?> command &&
                command.getCategory() == Command.Category.QUERY && !command.getDittoHeaders().isResponseRequired()) {
            // ignore query command with response-required=false
            return CompletableFuture.completedFuture(null);
        }

        final PolicyEnforcer policyEnforcer = forNamespaceOfPolicy(unfilteredPolicyEnforcer, signal);
        final Enforcer enforcer = policyEnforcer.getEnforcer();
        final var policyResourceKey = asPolicyResourceKey(signal.getResourcePath());
        final var authorizationContext = signal.getDittoHeaders().getAuthorizationContext();
        final Signal<?> authorizedCommand;
        if (signal instanceof CreatePolicy createPolicy) {
            authorizedCommand = authorizeCreatePolicy(enforcer, createPolicy, policyResourceKey, authorizationContext);
        } else if (signal instanceof PolicyActionCommand) {
            authorizedCommand = authorizeActionCommand(policyEnforcer, signal, policyResourceKey,
                    authorizationContext).orElseThrow(() -> errorForUnauthorizedPolicySignal(signal, enforcer));
        } else if (signal instanceof PolicyModifyCommand) {
            if (hasUnrestrictedWritePermission(enforcer, policyResourceKey, authorizationContext)) {
                authorizedCommand = restrictPreconditionHeadersToReadableResource(signal, enforcer);
            } else {
                throw errorForUnauthorizedPolicySignal(signal, enforcer);
            }
        } else if (signal instanceof StreamingSubscriptionCommand<?>) {
            // The streamed events are not filtered by the policy, and the requested resource path does not narrow
            // them either: READ is therefore required on the whole policy, independent of the path of the command.
            if (enforcer.hasUnrestrictedPermissions(PoliciesResourceType.policyResource(JsonPointer.empty()),
                    authorizationContext, Permission.READ)) {
                authorizedCommand = signal;
            } else {
                throw errorForUnauthorizedPolicySignal(signal, enforcer);
            }
        } else {
            final String permission = Permission.READ;
            if (enforcer.hasPartialPermissions(policyResourceKey,
                    authorizationContext,
                    permission)) {
                authorizedCommand = restrictPreconditionHeadersToReadableResource(
                        stripConditionalHeadersForResolvedView(signal), enforcer);
            } else {
                throw errorForUnauthorizedPolicySignal(signal, enforcer);
            }
        }

        return CompletableFuture.completedFuture(authorizedCommand);
    }

    // For policy-view=resolved, drop If-Match / If-None-Match so the conditional-header strategy can't 304 on the
    // importing policy's revision alone (the merged content can change without that revision moving).
    private static Signal<?> stripConditionalHeadersForResolvedView(final Signal<?> signal) {
        if (!(signal instanceof RetrievePolicy retrievePolicy) || !isResolvedView(retrievePolicy.getDittoHeaders())) {
            return signal;
        }
        final DittoHeaders headers = retrievePolicy.getDittoHeaders();
        if (!headers.containsKey(DittoHeaderDefinition.IF_MATCH.getKey())
                && !headers.containsKey(DittoHeaderDefinition.IF_NONE_MATCH.getKey())) {
            return signal;
        }
        final DittoHeaders stripped = headers.toBuilder()
                .removeHeader(DittoHeaderDefinition.IF_MATCH.getKey())
                .removeHeader(DittoHeaderDefinition.IF_NONE_MATCH.getKey())
                .build();
        return retrievePolicy.setDittoHeaders(stripped);
    }

    private static boolean isResolvedView(final DittoHeaders headers) {
        try {
            return PolicyView.from(headers).map(PolicyView::isResolved).orElse(false);
        } catch (final PolicyViewInvalidException e) {
            throw e.setDittoHeaders(headers);
        }
    }

    private PolicyCommand<?> authorizeCreatePolicy(final Enforcer enforcer,
            final CreatePolicy createPolicy,
            final ResourceKey policyResourceKey,
            final AuthorizationContext authorizationContext) {

        if (hasUnrestrictedWritePermission(enforcer, policyResourceKey, authorizationContext) ||
                createPolicy.getDittoHeaders().isAllowPolicyLockout()) {
            return createPolicy;
        } else {
            throw errorForPolicyCommand(createPolicy);
        }
    }

    @Override
    public CompletionStage<Signal<?>> authorizeSignalWithMissingEnforcer(final Signal<?> command) {
        final PolicyId policyId;
        if (command instanceof WithEntityId withEntityId) {
            policyId = PolicyId.of(withEntityId.getEntityId());
        } else {
            LOGGER.warn("Processed signal which does not have an entityId: {}", command);
            throw DittoInternalErrorException.newBuilder()
                    .dittoHeaders(command.getDittoHeaders())
                    .build();
        }
        throw PolicyNotAccessibleException.newBuilder(policyId)
                .dittoHeaders(command.getDittoHeaders())
                .build();
    }

    @Override
    public boolean shouldFilterCommandResponse(final PolicyCommandResponse<?> commandResponse) {
        return commandResponse instanceof PolicyQueryCommandResponse<?> ||
                // the entity tag is computed from the complete policy import, not only from the sent entries:
                (commandResponse instanceof ModifyPolicyImportEntriesResponse &&
                        commandResponse.getDittoHeaders().getETag().isPresent());
    }

    @Override
    public CompletionStage<PolicyCommandResponse<?>> filterResponse(final PolicyCommandResponse<?> commandResponse,
            final PolicyEnforcer unfilteredPolicyEnforcer) {

        final PolicyEnforcer policyEnforcer = forNamespaceOfPolicy(unfilteredPolicyEnforcer, commandResponse);
        if (commandResponse instanceof RetrievePolicyResponse retrieveResp
                && isResolvedView(retrieveResp.getDittoHeaders())) {
            return resolveAndRebuildResponse(retrieveResp)
                    .thenApply(rebuilt -> applyEnforcerJsonView(rebuilt, policyEnforcer));
        }

        final PolicyCommandResponse<?> result;
        if (commandResponse instanceof PolicyQueryCommandResponse<?> policyQueryCommandResponse) {
            result = applyEnforcerJsonView(policyQueryCommandResponse, policyEnforcer);
        } else {
            // no JSON view required for non PolicyQueryCommandResponses:
            result = commandResponse;
        }
        return CompletableFuture.completedFuture(
                removeEntityTagOfNotCompletelyReadableSubResource(result, policyEnforcer.getEnforcer()));
    }

    // As for things, an entry restricted by "namespaces" grants nothing on a policy in another namespace, also when
    // it is imported.
    private static PolicyEnforcer forNamespaceOfPolicy(final PolicyEnforcer policyEnforcer, final Signal<?> signal) {
        if (signal instanceof WithEntityId withEntityId) {
            return policyEnforcer.forNamespace(PolicyId.of(withEntityId.getEntityId()).getNamespace());
        }
        LOGGER.warn("Processed signal which does not have an entityId: {}", signal);
        throw DittoInternalErrorException.newBuilder()
                .dittoHeaders(signal.getDittoHeaders())
                .build();
    }

    private <T extends PolicyQueryCommandResponse<T>> T applyEnforcerJsonView(
            final PolicyQueryCommandResponse<T> response, final PolicyEnforcer policyEnforcer) {
        try {
            return buildJsonViewForPolicyQueryCommandResponse(response, policyEnforcer.getEnforcer());
        } catch (final DittoRuntimeException dre) {
            throw dre;
        } catch (final RuntimeException e) {
            throw reportError("Error after building JsonView", e, response.getDittoHeaders());
        }
    }

    /**
     * Restricts the precondition headers of an authorized policy command to what the requester may read.
     * <p>
     * The policies persistence evaluates {@code If-Match}, {@code If-None-Match} and {@code if-equal} against the
     * complete current value of the addressed resource. The entity tag of a sub-resource (e.g. the entries, the
     * subjects or the resources of an entry) is computed from the values of all its fields, and a failed
     * {@code If-Match} even returns the current entity tag (for {@link ModifyPolicyImportEntries} the one of the
     * complete policy import). If the requester may not read the addressed resource completely (e.g. only some of the
     * entries, or a resource it may only write), the outcome of these headers would reveal values the requester may
     * not read. Therefore, in that case:
     * </p>
     * <ul>
     *     <li>{@code If-Match} and {@code If-None-Match} listing entity tags are removed from query commands (the
     *     response is the filtered resource, as if the header had not been sent) and rejected with status
     *     {@code 412} for modify commands, independently of the current value; the wildcard {@code *} only depends
     *     on the existence of the resource and is kept. The entity tag of a whole policy is based on its revision,
     *     which reveals no values, so entity tags addressing the whole policy are kept as well;</li>
     *     <li>{@code if-equal} is removed, so that the default {@code update} applies. This also applies to the
     *     whole policy, as {@code if-equal} compares the values sent with the current ones.</li>
     * </ul>
     *
     * @param signal the authorized query or modify command.
     * @param enforcer the enforcer.
     * @return the command with the precondition headers the requester may use.
     * @throws PolicyPreconditionFailedException if a modify command lists entity tags in {@code If-Match} or
     * {@code If-None-Match} for a sub-resource the requester may not read completely.
     */
    static Signal<?> restrictPreconditionHeadersToReadableResource(final Signal<?> signal, final Enforcer enforcer) {
        final DittoHeaders dittoHeaders = signal.getDittoHeaders();
        final boolean ifMatchListsEntityTags = listsEntityTags(dittoHeaders.getIfMatch().orElse(null));
        final boolean ifNoneMatchListsEntityTags = listsEntityTags(dittoHeaders.getIfNoneMatch().orElse(null));
        final boolean hasIfEqual = dittoHeaders.containsKey(DittoHeaderDefinition.IF_EQUAL.getKey());
        if ((!ifMatchListsEntityTags && !ifNoneMatchListsEntityTags && !hasIfEqual) ||
                signal instanceof CreatePolicy) {
            return signal;
        }
        final JsonPointer resourcePath = signal.getResourcePath();
        if (isCompletelyReadable(getEntityTagResourcePath(signal), dittoHeaders, enforcer)) {
            return signal;
        }
        final boolean restrictEntityTags =
                (ifMatchListsEntityTags || ifNoneMatchListsEntityTags) && !resourcePath.isEmpty();
        if (restrictEntityTags && signal instanceof PolicyModifyCommand) {
            throw PolicyPreconditionFailedException.newBuilder()
                    .message("The precondition headers 'If-Match' and 'If-None-Match' with entity tags are not " +
                            "supported for a resource you may not read completely.")
                    .description("Remove the entity tags from the headers, use '*', or ask for READ permission " +
                            "on the complete resource.")
                    .dittoHeaders(dittoHeaders)
                    .build();
        }
        if (!restrictEntityTags && !hasIfEqual) {
            return signal;
        }
        final DittoHeadersBuilder<?, ?> headersBuilder = dittoHeaders.toBuilder()
                .removeHeader(DittoHeaderDefinition.IF_EQUAL.getKey());
        if (restrictEntityTags && ifMatchListsEntityTags) {
            headersBuilder.removeHeader(DittoHeaderDefinition.IF_MATCH.getKey());
        }
        if (restrictEntityTags && ifNoneMatchListsEntityTags) {
            headersBuilder.removeHeader(DittoHeaderDefinition.IF_NONE_MATCH.getKey());
        }
        return signal.setDittoHeaders(headersBuilder.build());
    }

    /**
     * Removes the entity tag from a response for a sub-resource of a policy which the requester may not read
     * completely: the entity tag of a sub-resource is computed from the values of all its fields and would reveal
     * values of fields the requester may not read. The entity tag of a whole policy is based on its revision and is
     * kept.
     *
     * @param response the (filtered) response.
     * @param enforcer the enforcer.
     * @return the response without entity tag if the requester may not read its sub-resource completely.
     */
    static <T extends PolicyCommandResponse<?>> T removeEntityTagOfNotCompletelyReadableSubResource(
            final T response, final Enforcer enforcer) {

        final DittoHeaders dittoHeaders = response.getDittoHeaders();
        final JsonPointer resourcePath = getEntityTagResourcePath(response);
        if (dittoHeaders.getETag().isEmpty() || resourcePath.isEmpty() ||
                isCompletelyReadable(resourcePath, dittoHeaders, enforcer)) {
            return response;
        }
        @SuppressWarnings("unchecked") final T responseWithoutEntityTag = (T) response.setDittoHeaders(
                dittoHeaders.toBuilder().removeHeader(DittoHeaderDefinition.ETAG.getKey()).build());
        return responseWithoutEntityTag;
    }

    /**
     * Returns the path of the resource the entity tag of the passed signal is computed from: for
     * {@link ModifyPolicyImportEntries} this is the complete policy import, for all other signals the addressed
     * resource.
     */
    private static JsonPointer getEntityTagResourcePath(final Signal<?> signal) {
        final JsonPointer resourcePath = signal.getResourcePath();
        if (signal instanceof ModifyPolicyImportEntries || signal instanceof ModifyPolicyImportEntriesResponse) {
            return resourcePath.cutLeaf();
        }
        return resourcePath;
    }

    private static boolean listsEntityTags(@Nullable final EntityTagMatchers entityTagMatchers) {
        return null != entityTagMatchers && entityTagMatchers.stream().anyMatch(matcher -> !matcher.isAsterisk());
    }

    private static boolean isCompletelyReadable(final JsonPointer resourcePath, final DittoHeaders dittoHeaders,
            final Enforcer enforcer) {

        return enforcer.hasUnrestrictedPermissions(asPolicyResourceKey(resourcePath),
                dittoHeaders.getAuthorizationContext(), Permission.READ);
    }

    private CompletionStage<RetrievePolicyResponse> resolveAndRebuildResponse(final RetrievePolicyResponse response) {
        final PolicyId policyId = response.getEntityId();
        final AuthorizationContext authCtx = response.getDittoHeaders().getAuthorizationContext();
        final CallerReadablePolicyLoader readablePolicyLoader =
                new CallerReadablePolicyLoader(policyResolver, namespacePoliciesConfig, authCtx);
        return readablePolicyLoader.loadRawPolicy(policyId)
                .thenCompose(rawPolicyOpt -> {
                    if (rawPolicyOpt.isEmpty()) {
                        return CompletableFuture.completedFuture(response);
                    }
                    final Policy rawPolicy = rawPolicyOpt.get();
                    return mergeAndRestrictToSourceView(policyId, rawPolicy, readablePolicyLoader, authCtx,
                            response.getImplementedSchemaVersion())
                            .thenApply(filtered -> rebuildResponseWithMergedPolicy(response, filtered));
                })
                .exceptionally(throwable -> {
                    final DittoRuntimeException dre = DittoRuntimeException.asDittoRuntimeException(throwable, t -> {
                        LOGGER.withCorrelationId(response.getDittoHeaders())
                                .warn("Could not resolve effective policy view for <{}>; returning unresolved view." +
                                        " Cause: {}", policyId, t.toString());
                        return null;
                    });
                    if (dre != null) {
                        throw dre;
                    }
                    return response;
                });
    }

    /**
     * Builds the merged policy and restricts all content copied from other entries to what the caller may READ in
     * the policy it originates from.
     * <p>
     * The merge starts from the requested policy and loads every other policy via the
     * {@link CallerReadablePolicyLoader}, which restricts each policy, including the requested one, to the caller's
     * READ view of it. This covers declared imports, transitive imports, the imports of namespace-root policies and
     * content copied by {@code references}, also within the requested policy, at any depth. Own entries without
     * {@code references} are kept as persisted, as the final view of the requested policy restricts them field by
     * field anyway. Afterwards, every directly
     * imported and namespace-root entry is restricted to the caller's READ view of it within its source, i.e. the
     * view a direct read of the source policy returns, field by field. Entries without any readable field are
     * dropped. Without this, broad READ on the importing policy would expose the contents of every imported and
     * namespace-root policy, regardless of the caller's permissions on the source.
     * </p>
     */
    private CompletionStage<JsonObject> mergeAndRestrictToSourceView(final PolicyId policyId, final Policy rawPolicy,
            final CallerReadablePolicyLoader readablePolicyLoader, final AuthorizationContext authCtx,
            final JsonSchemaVersion version) {
        final List<PolicyId> nsRootIds = namespacePoliciesConfig.getRootPoliciesForNamespace(
                rawPolicy.getNamespace().orElse(""));

        final Map<PolicyId, CompletableFuture<Optional<PolicyEnforcer>>> sources = new LinkedHashMap<>();
        for (final PolicyImport imp : rawPolicy.getPolicyImports()) {
            sources.computeIfAbsent(imp.getImportedPolicyId(), readablePolicyLoader::getSourceEnforcer);
        }
        for (final PolicyId nsRootId : nsRootIds) {
            sources.computeIfAbsent(nsRootId, readablePolicyLoader::getSourceEnforcer);
        }
        // references unresolvable because the caller may not read the referenced entry are expected here
        final CompletionStage<JsonObject> mergedStage = readablePolicyLoader.apply(policyId)
                .thenCompose(readablePolicy -> PolicyEnforcer
                        .resolveImportsAndNamespacePoliciesIgnoringUnresolvedReferences(
                                readablePolicy.orElseThrow(() -> new IllegalStateException(
                                        "Loaded policy <" + policyId + "> could not be restricted.")),
                                readablePolicyLoader, namespacePoliciesConfig))
                .thenApply(merged -> withOwnEntriesWithoutReferences(
                        merged.toJson(version, FieldType.regularOrSpecial()), rawPolicy, version));
        if (sources.isEmpty()) {
            return mergedStage;
        }
        final CompletableFuture<Void> allSources = CompletableFuture.allOf(
                sources.values().toArray(new CompletableFuture[0]));

        return mergedStage.thenCombine(allSources, (mergedJson, ignored) -> {
            JsonObject entries = mergedJson.getValue(Policy.JsonFields.ENTRIES).orElseGet(JsonObject::empty);
            // Declared imports land under imported-<sourceId>-<label> (transitive imports nest as
            // imported-<B>-imported-<C>-<label>). As policy IDs may contain '-', such a label is not unique per
            // source (imported-ns:a-b-c for "ns:a" + "b-c" and for "ns:a-b" + "c"): the views of all sources
            // producing the label are then applied, which can only restrict the entry further.
            // A source without enforcer was not found by the loader either, so it contributed no entries. Removing
            // entries by the label prefix of such a source would not be reliable, as the prefix is not unique.
            for (final PolicyImport imp : rawPolicy.getPolicyImports()) {
                final PolicyEnforcer src = sources.get(imp.getImportedPolicyId()).join().orElse(null);
                if (src == null) continue;
                for (final PolicyEntry e : src.getPolicy().orElseThrow()) {
                    if (isContributedByImport(e, imp)) {
                        entries = restrictToSourceView(entries,
                                PoliciesModelFactory.newImportedLabel(imp.getImportedPolicyId(), e.getLabel()),
                                src, e.getLabel(), authCtx);
                    }
                }
            }
            // Ns-roots land under nsimported-<rootId>-<originalLabel>; the view must be applied to the rewritten
            // label or silently no-op. As for declared imports, colliding labels only lead to further restriction.
            for (final PolicyId nsRootId : nsRootIds) {
                final PolicyEnforcer src = sources.get(nsRootId).join().orElse(null);
                if (src == null) continue;
                for (final PolicyEntry e : src.getPolicy().orElseThrow()) {
                    if (ImportableType.IMPLICIT.equals(e.getImportableType())) {
                        entries = restrictToSourceView(entries,
                                PoliciesModelFactory.newNsImportedLabel(nsRootId, e.getLabel()),
                                src, e.getLabel(), authCtx);
                    }
                }
            }
            return mergedJson.set(Policy.JsonFields.ENTRIES, entries);
        });
    }

    /**
     * Replaces the merged entry {@code mergedLabel} with the caller's READ view of it in its source policy, built
     * the same way as for a direct read of {@code policy:/entries/<sourceLabel>} on the source. The merged entry is
     * removed if nothing of it is readable, so not even its label is disclosed.
     */
    private static JsonObject restrictToSourceView(final JsonObject mergedEntries, final Label mergedLabel,
            final PolicyEnforcer src, final Label sourceLabel, final AuthorizationContext authCtx) {
        // a JsonKey is used as single key as-is, whereas a plain label would be parsed as JSON pointer
        final JsonKey mergedKey = JsonKey.of(mergedLabel);
        return mergedEntries.getValue(mergedKey)
                .filter(JsonValue::isObject)
                .map(entry -> {
                    final JsonObject sourceView = src.getEnforcer().buildJsonView(
                            PoliciesResourceType.policyResource("/entries/" + sourceLabel), entry.asObject(),
                            authCtx, Permission.READ);
                    return sourceView.isEmpty()
                            ? mergedEntries.remove(mergedKey)
                            : mergedEntries.setValue(mergedKey, sourceView);
                })
                .orElse(mergedEntries);
    }

    /**
     * Replaces the own entries of the requested policy which have no {@code references} with their persisted
     * version. They contain no content of other entries, and the final view of the requested policy restricts them
     * field by field, exactly as without the resolved view.
     */
    private static JsonObject withOwnEntriesWithoutReferences(final JsonObject mergedJson, final Policy rawPolicy,
            final JsonSchemaVersion version) {
        JsonObject entries = mergedJson.getValue(Policy.JsonFields.ENTRIES).orElseGet(JsonObject::empty);
        for (final PolicyEntry entry : rawPolicy) {
            if (entry.getReferences().isEmpty()) {
                entries = entries.setValue(JsonKey.of(entry.getLabel()),
                        entry.toJson(version, FieldType.regularOrSpecial()));
            }
        }
        return mergedJson.set(Policy.JsonFields.ENTRIES, entries);
    }

    private static boolean isContributedByImport(final PolicyEntry sourceEntry, final PolicyImport imp) {
        return switch (sourceEntry.getImportableType()) {
            case IMPLICIT -> true;
            case EXPLICIT -> imp.getEffectedImports()
                    .map(EffectedImports::getImportedLabels)
                    .map(labels -> labels.contains(sourceEntry.getLabel()))
                    .orElse(false);
            case NEVER -> false;
        };
    }

    private static RetrievePolicyResponse rebuildResponseWithMergedPolicy(final RetrievePolicyResponse original,
            final JsonObject mergedJson) {
        final JsonValue originalEntity = original.getEntity(original.getImplementedSchemaVersion());
        final JsonObject projected = projectMerged(mergedJson, originalEntity, original.getDittoHeaders());

        final DittoHeaders headersWithoutEtag = original.getDittoHeaders().toBuilder()
                .removeHeader(DittoHeaderDefinition.ETAG.getKey())
                .build();
        return RetrievePolicyResponse.of(original.getEntityId(), projected, headersWithoutEtag);
    }

    private static JsonObject projectMerged(final JsonObject mergedJson,
            final JsonValue originalEntity,
            final DittoHeaders headers) {
        final String selectorString = headers.get(DittoHeaderDefinition.POLICY_VIEW_FIELDS_SELECTOR.getKey());
        if (selectorString != null && !selectorString.isEmpty()) {
            // The selector was just constructed by PoliciesRoute from a successful parse; if it fails to
            // round-trip here, that's an internal bug worth surfacing rather than silently returning a wider view.
            final JsonFieldSelector selector = JsonFactory.newFieldSelector(selectorString,
                    JSON_PARSE_OPTIONS_FOR_FIELDS_SELECTOR);
            return mergedJson.get(selector);
        }
        if (!originalEntity.isObject()) {
            return mergedJson;
        }
        final List<JsonKey> originalKeys = originalEntity.asObject().getKeys();
        if (originalKeys.isEmpty()) {
            return mergedJson;
        }
        final JsonObjectBuilder builder = JsonObject.newBuilder();
        for (final JsonKey key : originalKeys) {
            mergedJson.getValue(key).ifPresentOrElse(
                    value -> builder.set(key.toString(), value),
                    () -> originalEntity.asObject().getValue(key)
                            .ifPresent(value -> builder.set(key.toString(), value))
            );
        }
        return builder.build();
    }

    @SuppressWarnings("unchecked")
    private <T extends Signal<?>> Optional<T> authorizeActionCommand(
            final PolicyEnforcer enforcer,
            final T command, final ResourceKey resourceKey, final AuthorizationContext authorizationContext) {

        if (command instanceof TopLevelPolicyActionCommand topLevelPolicyActionCommand) {
            return (Optional<T>) authorizeTopLevelAction(enforcer, topLevelPolicyActionCommand, authorizationContext);
        } else {
            return authorizeEntryLevelAction(enforcer.getEnforcer(), command, resourceKey, authorizationContext);
        }
    }

    private <T extends Signal<?>> Optional<T> authorizeEntryLevelAction(final Enforcer enforcer,
            final T command, final ResourceKey resourceKey, final AuthorizationContext authorizationContext) {
        return enforcer.hasUnrestrictedPermissions(resourceKey, authorizationContext, Permission.EXECUTE) ?
                Optional.of(command) : Optional.empty();
    }

    private Optional<TopLevelPolicyActionCommand> authorizeTopLevelAction(
            final PolicyEnforcer policyEnforcer,
            final TopLevelPolicyActionCommand command,
            final AuthorizationContext authorizationContext) {

        final var enforcer = policyEnforcer.getEnforcer();

        final List<Label> labels = getLabelsFromPolicyEnforcer(policyEnforcer);
        final var authorizedLabels = labels.stream()
                .filter(label -> enforcer.hasUnrestrictedPermissions(asResourceKey(label, command),
                        authorizationContext, Permission.EXECUTE))
                .toList();

        if (authorizedLabels.isEmpty()) {
            return Optional.empty();
        } else {
            final var adjustedCommand =
                    TopLevelPolicyActionCommand.of(command.getPolicyActionCommand(), authorizedLabels);
            return Optional.of(adjustedCommand);
        }
    }

    private static List<Label> getLabelsFromPolicyEnforcer(final PolicyEnforcer policyEnforcer) {
        return policyEnforcer.getPolicy()
                .map(policy -> policy.getEntriesSet().stream()
                        .map(PolicyEntry::getLabel)
                        .toList()).orElse(List.of());
    }

    private boolean hasUnrestrictedWritePermission(final Enforcer enforcer,
            final ResourceKey policyResourceKey,
            final AuthorizationContext authorizationContext) {
        return enforcer.hasUnrestrictedPermissions(policyResourceKey, authorizationContext, Permission.WRITE);
    }

    /**
     * Limit view on entity of {@code PolicyQueryCommandResponse} by enforcer.
     *
     * @param response the response.
     * @param enforcer the enforcer.
     * @return a {@code CompletionStage} containing the response with view on entity restricted by enforcer.
     */
    public <T extends PolicyQueryCommandResponse<T>> T buildJsonViewForPolicyQueryCommandResponse(
            final PolicyQueryCommandResponse<T> response,
            final Enforcer enforcer) {

        final JsonValue entity = response.getEntity();
        final T result;
        if (entity.isObject()) {
            final JsonObject filteredView =
                    getJsonViewForPolicyQueryCommandResponse(entity.asObject(), response, enforcer);
            result = response.setEntity(filteredView);
        } else {
            result = response.setEntity(entity);
        }
        return result;
    }

    private JsonObject getJsonViewForPolicyQueryCommandResponse(final JsonObject responseEntity,
            final PolicyQueryCommandResponse<?> response,
            final Enforcer enforcer) {

        final var resourceKey = asPolicyResourceKey(response.getResourcePath());
        final var authorizationContext = response.getDittoHeaders().getAuthorizationContext();

        return enforcer.buildJsonView(resourceKey, responseEntity, authorizationContext,
                POLICY_QUERY_COMMAND_RESPONSE_ALLOWLIST, Permissions.newInstance(Permission.READ));
    }

    /**
     * Creates the error for a policy signal the requester is not authorized for. If the existence of the policy must be
     * hidden from the requester, this is the same error as for a nonexistent policy.
     *
     * @param policySignal the unauthorized signal.
     * @param enforcer the enforcer of the existing policy.
     * @return the error.
     */
    private static DittoRuntimeException errorForUnauthorizedPolicySignal(final Signal<?> policySignal,
            final Enforcer enforcer) {

        if (policySignal instanceof WithEntityId withEntityId &&
                isPolicyExistenceToBeHidden(enforcer, policySignal.getDittoHeaders().getAuthorizationContext(),
                        FeatureToggle.isHideInaccessibleEntityExistenceEnabled())) {
            return PolicyNotAccessibleException.newBuilder(PolicyId.of(withEntityId.getEntityId()))
                    .dittoHeaders(policySignal.getDittoHeaders())
                    .build();
        }
        return errorForPolicyCommand(policySignal);
    }

    /**
     * Determines whether the existence of a policy must be hidden from a requester whose signal was rejected, which is
     * the case if the requester was not granted any permission on the policy.
     * Such a requester must get the same error as for a nonexistent policy, otherwise the error could be used to
     * enumerate existing policy IDs.
     *
     * @param enforcer the enforcer of the existing policy.
     * @param authorizationContext the authorization context of the requester.
     * @param hidingEnabled whether hiding the existence of inaccessible entities is enabled at all.
     * @return {@code true} if the policy's existence must be hidden from the requester.
     */
    static boolean isPolicyExistenceToBeHidden(final Enforcer enforcer,
            final AuthorizationContext authorizationContext,
            final boolean hidingEnabled) {

        if (!hidingEnabled) {
            return false;
        }
        final var policyRoot = PoliciesResourceType.policyResource(JsonPointer.empty());
        return Stream.of(Permission.READ, Permission.WRITE, Permission.EXECUTE)
                .noneMatch(permission -> enforcer.hasPartialPermissions(policyRoot, authorizationContext, permission));
    }

    /**
     * Create error due to failing to execute a policy-command in the expected way.
     *
     * @param policySignal the signal.
     * @return the error.
     */
    private static DittoRuntimeException errorForPolicyCommand(final Signal<?> policySignal) {

        switch (policySignal) {
            case PolicyCommand<?> policyCommand -> {
                final CommandToExceptionRegistry<PolicyCommand<?>, DittoRuntimeException> registry =
                        getPolicyCommandDittoRuntimeExceptionCommandToExceptionRegistry(policyCommand);
                return registry.exceptionFrom(policyCommand);
            }
            case WithEntityId withEntityId -> {
                return PolicyNotAccessibleException.newBuilder(PolicyId.of(withEntityId.getEntityId()))
                        .dittoHeaders(policySignal.getDittoHeaders())
                        .build();
            }
            default -> {
                LOGGER.error("Received signal for which no DittoRuntimeException due to lack of access " +
                        "could be determined: {}", policySignal);
                return DittoInternalErrorException.newBuilder()
                        .dittoHeaders(policySignal.getDittoHeaders())
                        .build();
            }
        }
    }

    private static CommandToExceptionRegistry<PolicyCommand<?>, DittoRuntimeException>
    getPolicyCommandDittoRuntimeExceptionCommandToExceptionRegistry(final PolicyCommand<?> policyCommand) {
        final CommandToExceptionRegistry<PolicyCommand<?>, DittoRuntimeException> registry;
        if (policyCommand instanceof PolicyActionCommand) {
            registry = PolicyCommandToActionsExceptionRegistry.getInstance();
        } else if (policyCommand instanceof PolicyModifyCommand) {
            registry = PolicyCommandToModifyExceptionRegistry.getInstance();
        } else {
            registry = PolicyCommandToAccessExceptionRegistry.getInstance();
        }
        return registry;
    }

    /**
     * Converts the resource path of a signal into a resource key for authorization checks. A subject ID is a single key
     * of the resource path, but the resources of a policy are parsed from strings and thus split at each slash. To
     * match them, a subject ID containing a slash has to be split as well. Paths with consecutive slashes can't be
     * parsed, so no resource of a policy can address them.
     *
     * @param resourcePath the resource path of the signal.
     * @return the resource key.
     */
    private static ResourceKey asPolicyResourceKey(final JsonPointer resourcePath) {
        final String path = resourcePath.toString();
        return PoliciesResourceType.policyResource(path.contains("//") ? resourcePath : JsonPointer.of(path));
    }

    /**
     * Convert a policy entry label for a top-level policy action into a resource path for authorization check.
     *
     * @param label the policy entry label.
     * @param command the top-level policy action command.
     * @return the resource key.
     */
    private static ResourceKey asResourceKey(final Label label, final PolicyCommand<?> command) {
        return ResourceKey.newInstance(PoliciesResourceType.POLICY,
                Policy.JsonFields.ENTRIES.getPointer().addLeaf(JsonKey.of(label)).append(command.getResourcePath()));
    }

}
