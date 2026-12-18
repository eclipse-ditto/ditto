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

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import javax.annotation.Nullable;

import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.entity.id.WithEntityId;
import org.eclipse.ditto.base.model.exceptions.DittoInternalErrorException;
import org.eclipse.ditto.base.model.exceptions.DittoRuntimeException;
import org.eclipse.ditto.base.model.headers.DittoHeaderDefinition;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.headers.DittoHeadersBuilder;
import org.eclipse.ditto.base.model.headers.entitytag.EntityTagMatchers;
import org.eclipse.ditto.base.model.signals.Signal;
import org.eclipse.ditto.base.model.signals.commands.Command;
import org.eclipse.ditto.base.model.signals.commands.CommandToExceptionRegistry;
import org.eclipse.ditto.base.model.signals.commands.streaming.StreamingSubscriptionCommand;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonFieldSelector;
import org.eclipse.ditto.json.JsonKey;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.policies.api.Permission;
import org.eclipse.ditto.policies.enforcement.AbstractEnforcementReloaded;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.model.Label;
import org.eclipse.ditto.policies.model.Permissions;
import org.eclipse.ditto.policies.model.PoliciesResourceType;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyEntry;
import org.eclipse.ditto.policies.model.PolicyId;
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
import org.eclipse.ditto.policies.model.signals.commands.modify.PolicyModifyCommand;
import org.eclipse.ditto.policies.model.signals.commands.query.PolicyQueryCommandResponse;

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

    @Override
    public CompletionStage<Signal<?>> authorizeSignal(final Signal<?> signal,
            final PolicyEnforcer policyEnforcer) {

        if (signal instanceof Command<?> command &&
                command.getCategory() == Command.Category.QUERY && !command.getDittoHeaders().isResponseRequired()) {
            // ignore query command with response-required=false
            return CompletableFuture.completedFuture(null);
        }

        final Enforcer enforcer = policyEnforcer.getEnforcer();
        final var policyResourceKey = PoliciesResourceType.policyResource(signal.getResourcePath());
        final var authorizationContext = signal.getDittoHeaders().getAuthorizationContext();
        final Signal<?> authorizedCommand;
        if (signal instanceof CreatePolicy createPolicy) {
            authorizedCommand = authorizeCreatePolicy(enforcer, createPolicy, policyResourceKey, authorizationContext);
        } else if (signal instanceof PolicyActionCommand) {
            authorizedCommand = authorizeActionCommand(policyEnforcer, signal, policyResourceKey,
                    authorizationContext).orElseThrow(() -> errorForPolicyCommand(signal));
        } else if (signal instanceof PolicyModifyCommand) {
            if (hasUnrestrictedWritePermission(enforcer, policyResourceKey, authorizationContext)) {
                authorizedCommand = restrictPreconditionHeadersToReadableResource(signal, enforcer);
            } else {
                throw errorForPolicyCommand(signal);
            }
        } else if (signal instanceof StreamingSubscriptionCommand<?>) {
            // The streamed events are not filtered by the policy, and the requested resource path does not narrow
            // them either: READ is therefore required on the whole policy, independent of the path of the command.
            if (enforcer.hasUnrestrictedPermissions(PoliciesResourceType.policyResource(JsonPointer.empty()),
                    authorizationContext, Permission.READ)) {
                authorizedCommand = signal;
            } else {
                throw errorForPolicyCommand(signal);
            }
        } else {
            final String permission = Permission.READ;
            if (enforcer.hasPartialPermissions(policyResourceKey,
                    authorizationContext,
                    permission)) {
                authorizedCommand = restrictPreconditionHeadersToReadableResource(signal, enforcer);
            } else {
                throw errorForPolicyCommand(signal);
            }
        }

        return CompletableFuture.completedFuture(authorizedCommand);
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
        return commandResponse instanceof PolicyQueryCommandResponse<?>;
    }

    @Override
    public CompletionStage<PolicyCommandResponse<?>> filterResponse(final PolicyCommandResponse<?> commandResponse,
            final PolicyEnforcer policyEnforcer) {

        final PolicyCommandResponse<?> result;
        if (commandResponse instanceof PolicyQueryCommandResponse<?> policyQueryCommandResponse) {
            try {
                result = buildJsonViewForPolicyQueryCommandResponse(policyQueryCommandResponse,
                        policyEnforcer.getEnforcer());
            } catch (final RuntimeException e) {
                throw reportError("Error after building JsonView", e, commandResponse.getDittoHeaders());
            }
        } else {
            // no JSON view required for non PolicyQueryCommandResponses:
            result = commandResponse;
        }
        return CompletableFuture.completedFuture(
                removeEntityTagOfNotCompletelyReadableSubResource(result, policyEnforcer.getEnforcer()));
    }

    /**
     * Restricts the precondition headers of an authorized policy command to what the requester may read.
     * <p>
     * The policies persistence evaluates {@code If-Match}, {@code If-None-Match} and {@code if-equal} against the
     * complete current value of the addressed resource. The entity tag of a sub-resource (e.g. the entries, the
     * subjects or the resources of an entry) is computed from the values of all its fields, and a failed
     * {@code If-Match} even returns the current entity tag. If the requester may not read the addressed resource
     * completely (e.g. only some of the entries, or a resource it may only write), the outcome of these headers would
     * reveal values the requester may not read. Therefore, in that case:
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
        if (isCompletelyReadable(signal.getResourcePath(), dittoHeaders, enforcer)) {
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
        final JsonPointer resourcePath = response.getResourcePath();
        if (dittoHeaders.getETag().isEmpty() || resourcePath.isEmpty() ||
                isCompletelyReadable(resourcePath, dittoHeaders, enforcer)) {
            return response;
        }
        @SuppressWarnings("unchecked") final T responseWithoutEntityTag = (T) response.setDittoHeaders(
                dittoHeaders.toBuilder().removeHeader(DittoHeaderDefinition.ETAG.getKey()).build());
        return responseWithoutEntityTag;
    }

    private static boolean listsEntityTags(@Nullable final EntityTagMatchers entityTagMatchers) {
        return null != entityTagMatchers && entityTagMatchers.stream().anyMatch(matcher -> !matcher.isAsterisk());
    }

    private static boolean isCompletelyReadable(final JsonPointer resourcePath, final DittoHeaders dittoHeaders,
            final Enforcer enforcer) {

        return enforcer.hasUnrestrictedPermissions(PoliciesResourceType.policyResource(resourcePath),
                dittoHeaders.getAuthorizationContext(), Permission.READ);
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

        final var resourceKey = ResourceKey.newInstance(PolicyCommand.RESOURCE_TYPE, response.getResourcePath());
        final var authorizationContext = response.getDittoHeaders().getAuthorizationContext();

        return enforcer.buildJsonView(resourceKey, responseEntity, authorizationContext,
                POLICY_QUERY_COMMAND_RESPONSE_ALLOWLIST, Permissions.newInstance(Permission.READ));
    }

    /**
     * Create error due to failing to execute a policy-command in the expected way.
     *
     * @param policySignal the signal.
     * @return the error.
     */
    private static DittoRuntimeException errorForPolicyCommand(final Signal<?> policySignal) {

        if (policySignal instanceof PolicyCommand<?> policyCommand) {
            final CommandToExceptionRegistry<PolicyCommand<?>, DittoRuntimeException> registry;
            if (policyCommand instanceof PolicyActionCommand) {
                registry = PolicyCommandToActionsExceptionRegistry.getInstance();
            } else if (policyCommand instanceof PolicyModifyCommand) {
                registry = PolicyCommandToModifyExceptionRegistry.getInstance();
            } else {
                registry = PolicyCommandToAccessExceptionRegistry.getInstance();
            }
            return registry.exceptionFrom(policyCommand);
        } else if (policySignal instanceof WithEntityId withEntityId) {
            return PolicyNotAccessibleException.newBuilder(PolicyId.of(withEntityId.getEntityId()))
                    .dittoHeaders(policySignal.getDittoHeaders())
                    .build();
        } else {
            LOGGER.error("Received signal for which no DittoRuntimeException due to lack of access " +
                    "could be determined: {}", policySignal);
            return DittoInternalErrorException.newBuilder()
                    .dittoHeaders(policySignal.getDittoHeaders())
                    .build();
        }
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
