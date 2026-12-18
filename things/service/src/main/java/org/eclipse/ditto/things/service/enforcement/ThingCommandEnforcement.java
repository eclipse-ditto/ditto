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
package org.eclipse.ditto.things.service.enforcement;

import static org.eclipse.ditto.policies.enforcement.AbstractEnforcerActor.ENFORCEMENT_DISPATCHER;

import java.text.MessageFormat;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.annotation.Nullable;

import org.apache.pekko.Done;
import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.ActorSystem;
import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.exceptions.DittoHeaderInvalidException;
import org.eclipse.ditto.base.model.exceptions.DittoRuntimeException;
import org.eclipse.ditto.base.model.exceptions.DittoRuntimeExceptionBuilder;
import org.eclipse.ditto.base.model.headers.DittoHeaderDefinition;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.headers.DittoHeadersBuilder;
import org.eclipse.ditto.base.model.headers.contenttype.ContentType;
import org.eclipse.ditto.base.model.headers.entitytag.EntityTagMatchers;
import org.eclipse.ditto.base.model.signals.FeatureToggle;
import org.eclipse.ditto.base.model.signals.Signal;
import org.eclipse.ditto.base.model.signals.commands.Command;
import org.eclipse.ditto.base.model.signals.commands.CommandResponse;
import org.eclipse.ditto.base.model.signals.commands.CommandToExceptionRegistry;
import org.eclipse.ditto.internal.utils.cacheloaders.AskWithRetry;
import org.eclipse.ditto.internal.utils.cacheloaders.config.AskWithRetryConfig;
import org.eclipse.ditto.internal.utils.pekko.logging.DittoLoggerFactory;
import org.eclipse.ditto.internal.utils.pekko.logging.ThreadSafeDittoLogger;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonFieldSelector;
import org.eclipse.ditto.json.JsonKey;
import org.eclipse.ditto.json.JsonMergePatch;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonPointerInvalidException;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.policies.api.Permission;
import org.eclipse.ditto.policies.enforcement.AbstractEnforcementReloaded;
import org.eclipse.ditto.policies.enforcement.EnforcementReloaded;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.enforcement.config.EnforcementConfig;
import org.eclipse.ditto.policies.model.Permissions;
import org.eclipse.ditto.policies.model.PoliciesResourceType;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.ResourceKey;
import org.eclipse.ditto.policies.model.enforcers.Enforcer;
import org.eclipse.ditto.policies.model.signals.commands.exceptions.PolicyNotAccessibleException;
import org.eclipse.ditto.policies.model.signals.commands.modify.DeletePolicy;
import org.eclipse.ditto.policies.model.signals.commands.modify.DeletePolicyResponse;
import org.eclipse.ditto.rql.model.ParserException;
import org.eclipse.ditto.rql.model.predicates.ast.RootNode;
import org.eclipse.ditto.rql.parser.RqlPredicateParser;
import org.eclipse.ditto.rql.query.things.FieldNamesPredicateVisitor;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingConstants;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.things.model.signals.commands.ThingCommand;
import org.eclipse.ditto.things.model.signals.commands.ThingCommandResponse;
import org.eclipse.ditto.things.model.signals.commands.exceptions.AttributeNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.AttributesNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.FeatureDefinitionNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.FeatureDesiredPropertiesNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.FeatureDesiredPropertyNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.FeatureNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.FeaturePropertiesNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.FeaturePropertyNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.FeaturesNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.LiveChannelConditionNotAllowedException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.PolicyIdNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingCommandToAccessExceptionRegistry;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingCommandToModifyExceptionRegistry;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingConditionFailedException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingConditionInvalidException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingDefinitionNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingPreconditionFailedException;
import org.eclipse.ditto.things.model.signals.commands.modify.CreateThing;
import org.eclipse.ditto.things.model.signals.commands.modify.MergeThing;
import org.eclipse.ditto.things.model.signals.commands.modify.MergeThingResponse;
import org.eclipse.ditto.things.model.signals.commands.modify.ThingModifyCommand;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveAttributeResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveAttributesResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeature;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeatureDefinitionResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeatureDesiredPropertiesResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeatureDesiredPropertyResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeaturePropertiesResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeaturePropertyResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeatureResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeaturesResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrievePolicyIdResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveThing;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveThingDefinitionResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveWotThingDescriptionResponse;
import org.eclipse.ditto.things.model.signals.commands.query.ThingQueryCommand;
import org.eclipse.ditto.things.model.signals.commands.query.ThingQueryCommandResponse;
import org.eclipse.ditto.things.model.devops.commands.WotValidationConfigCommand;
import org.eclipse.ditto.things.model.devops.commands.WotValidationConfigCommandResponse;

/**
 * Authorizes {@link ThingCommand}s and filters {@link ThingCommandResponse}s.
 */
final class ThingCommandEnforcement
        extends AbstractEnforcementReloaded<ThingCommand<?>, ThingCommandResponse<?>>
        implements ThingEnforcementStrategy {

    private static final Map<String, ThreadSafeDittoLogger> NAMESPACE_INSPECTION_LOGGERS = new HashMap<>();
    private static final ThreadSafeDittoLogger LOGGER =
            DittoLoggerFactory.getThreadSafeLogger(ThingCommandEnforcement.class.getName());

    /**
     * Json fields that are always shown regardless of authorization, provided the subject has at
     * least partial read permissions on the thing. Covers entity identity ({@code thingId},
     * {@code _namespace}) and audit metadata ({@code _revision}, {@code _modified},
     * {@code _created}) which do not carry user data and which subscribers need in order to make
     * sense of the response.
     */
    private static final JsonFieldSelector THING_QUERY_COMMAND_RESPONSE_ALLOWLIST =
            JsonFactory.newFieldSelector(
                    Thing.JsonFields.ID,
                    Thing.JsonFields.NAMESPACE,
                    Thing.JsonFields.REVISION,
                    Thing.JsonFields.MODIFIED,
                    Thing.JsonFields.CREATED
            );
    private final ActorSystem actorSystem;
    private final ActorRef policiesShardRegion;
    private final AskWithRetryConfig askWithRetryConfig;
    private final Executor enforcementExecutor;
    private final boolean partialAccessEventsEnabled;
    private final boolean wotTdPermissionFilteringEnabled;

    /**
     * Creates a new instance of the thing command enforcer.
     *
     * @param actorSystem the actor system to load config, dispatchers from.
     * @param policiesShardRegion the policies shard region to load policies from and to use in order to create new
     * (inline) policies when creating new things.
     * @param enforcementConfig the configuration to apply for this command enforcement implementation.
     */
    public ThingCommandEnforcement(
            final ActorSystem actorSystem,
            final ActorRef policiesShardRegion,
            final EnforcementConfig enforcementConfig,
            final boolean partialAccessEventsEnabled) {

        this(actorSystem, policiesShardRegion, enforcementConfig, partialAccessEventsEnabled,
                FeatureToggle.isWotTdPermissionFilteringEnabled());
    }

    ThingCommandEnforcement(
            final ActorSystem actorSystem,
            final ActorRef policiesShardRegion,
            final EnforcementConfig enforcementConfig,
            final boolean partialAccessEventsEnabled,
            final boolean wotTdPermissionFilteringEnabled) {

        this.actorSystem = actorSystem;
        this.policiesShardRegion = policiesShardRegion;
        this.askWithRetryConfig = enforcementConfig.getAskWithRetryConfig();
        this.partialAccessEventsEnabled = partialAccessEventsEnabled;
        this.wotTdPermissionFilteringEnabled = wotTdPermissionFilteringEnabled;
        enforcementExecutor = actorSystem.dispatchers().lookup(ENFORCEMENT_DISPATCHER);
        enforcementConfig.getSpecialLoggingInspectedNamespaces()
                .forEach(loggedNamespace -> NAMESPACE_INSPECTION_LOGGERS.put(
                        loggedNamespace,
                        DittoLoggerFactory.getThreadSafeLogger(ThingCommandEnforcement.class.getName() +
                                ".namespace." + loggedNamespace)));
    }

    @Override
    public boolean isApplicable(final Signal<?> signal) {
        return signal instanceof ThingCommand<?> &&
                !(signal instanceof WotValidationConfigCommand) &&
                !Command.isLiveCommand(signal);
    }

    @Override
    public boolean responseIsApplicable(final CommandResponse<?> commandResponse) {
        return commandResponse instanceof ThingCommandResponse<?> && !CommandResponse.isLiveCommandResponse(
                commandResponse);
    }

    @Override
    @SuppressWarnings("unchecked")
    public EnforcementReloaded<ThingCommand<?>, ThingCommandResponse<?>> getEnforcement() {
        return this;
    }

    @Override
    public CompletionStage<ThingCommand<?>> authorizeSignal(final ThingCommand<?> command,
            final PolicyEnforcer policyEnforcer) {

        if (command.getCategory() == Command.Category.QUERY && !command.getDittoHeaders().isResponseRequired()) {
            // ignore query command with response-required=false
            return CompletableFuture.completedFuture(null);
        }

        final ThingCommand<?> authorizedCommand;
        if (isWotTdRequestingThingQueryCommand(command)) {
            FeatureToggle.checkWotIntegrationFeatureEnabled(command.getType(), command.getDittoHeaders());
            // conditions would be evaluated against the full thing, even when the TD itself is public information,
            // so they are rejected for TD requests
            if (wotTdPermissionFilteringEnabled) {
                // user needs at least partial READ permission; TD will be filtered in filterResponse()
                final var commandWithReadSubjects =
                        authorizeByPolicyOrThrow(policyEnforcer, command, partialAccessEventsEnabled);
                // rejected only after authorization in order to not reveal the thing's existence:
                rejectConditionHeadersOfWotTdRequest(command.getDittoHeaders());
                authorizedCommand = prepareThingCommandBeforeSendingToPersistence(
                        ensureTwinChannel((ThingQueryCommand<?>) commandWithReadSubjects));
            } else {
                // legacy behavior: TD is public information, no authorization check
                rejectConditionHeadersOfWotTdRequest(command.getDittoHeaders());
                authorizedCommand = prepareThingCommandBeforeSendingToPersistence(command);
            }
        } else {
            try {
                final var commandWithReadSubjects = restrictPreconditionHeadersToReadableResource(
                        authorizeByPolicyOrThrow(policyEnforcer, command, partialAccessEventsEnabled),
                        policyEnforcer.getEnforcer());
                if (commandWithReadSubjects instanceof ThingQueryCommand<?> thingQueryCommand) {
                    authorizedCommand = prepareThingCommandBeforeSendingToPersistence(
                            ensureTwinChannel(thingQueryCommand)
                    );
                } else if (commandWithReadSubjects.getDittoHeaders()
                        .getLiveChannelCondition()
                        .isPresent()) {
                    throw LiveChannelConditionNotAllowedException.newBuilder()
                            .dittoHeaders(commandWithReadSubjects.getDittoHeaders())
                            .build();
                } else {
                    authorizedCommand = prepareThingCommandBeforeSendingToPersistence(commandWithReadSubjects);
                }
            } catch (final Throwable error) {
                if (command instanceof CreateThing createThing && !Signal.isChannelLive(createThing)) {
                    return handleFailedCreateThing(createThing, policyEnforcer)
                            .thenCompose(done -> CompletableFuture.failedStage(error));
                }
                return CompletableFuture.failedStage(error);
            }
        }
        return CompletableFuture.completedFuture(authorizedCommand);
    }

    private static ThingQueryCommand<?> ensureTwinChannel(final ThingQueryCommand<?> command) {

        if (Signal.isChannelLive(command)) {
            return command.setDittoHeaders(command.getDittoHeaders()
                    .toBuilder()
                    .channel(Signal.CHANNEL_TWIN)
                    .build());
        } else {
            return command;
        }
    }

    @Override
    public CompletionStage<ThingCommand<?>> authorizeSignalWithMissingEnforcer(final ThingCommand<?> signal) {
        throw ThingNotAccessibleException.newBuilder(signal.getEntityId())
                .dittoHeaders(signal.getDittoHeaders())
                .build();
    }

    @Override
    public boolean shouldFilterCommandResponse(final ThingCommandResponse<?> commandResponse) {
        return (commandResponse instanceof ThingQueryCommandResponse<?> &&
                !(commandResponse instanceof WotValidationConfigCommandResponse)) ||
                // the entity tag of a merged sub-resource is computed from all of its fields:
                (commandResponse instanceof MergeThingResponse &&
                        commandResponse.getDittoHeaders().getETag().isPresent());
    }

    @Override
    public CompletionStage<ThingCommandResponse<?>> filterResponse(final ThingCommandResponse<?> commandResponse,
            final PolicyEnforcer policyEnforcer) {

        if (commandResponse instanceof RetrieveWotThingDescriptionResponse tdResponse
                && wotTdPermissionFilteringEnabled) {
            try {
                return WotThingDescriptionEnforcement.filterThingDescription(tdResponse,
                        policyEnforcer.getEnforcer())
                        .thenApply(ThingCommandResponse.class::cast);
            } catch (final RuntimeException e) {
                throw reportError("Error after filtering WoT TD", e, commandResponse.getDittoHeaders());
            }
        } else if (commandResponse instanceof ThingQueryCommandResponse<?> thingQueryCommandResponse) {
            try {
                final ThingQueryCommandResponse<?> filteredResponse =
                        removeEntityTagOfNotCompletelyReadableSubResource(
                                buildJsonViewForThingQueryCommandResponse(thingQueryCommandResponse,
                                        policyEnforcer.getEnforcer()),
                                policyEnforcer.getEnforcer());
                return CompletableFuture.completedFuture(filteredResponse);
            } catch (final RuntimeException e) {
                throw reportError("Error after building JsonView", e, commandResponse.getDittoHeaders());
            }
        } else if (commandResponse instanceof MergeThingResponse mergeThingResponse) {
            return CompletableFuture.completedFuture(
                    removeEntityTagOfNotCompletelyReadableSubResource(mergeThingResponse,
                            policyEnforcer.getEnforcer()));
        } else {
            // no filtering required for non ThingQueryCommandResponse:
            return CompletableFuture.completedFuture(commandResponse);
        }
    }

    private boolean isWotTdRequestingThingQueryCommand(final ThingCommand<?> thingCommand) {

        // all listed thingCommand types here must handle "Accept: application/td+json", otherwise access control
        // will be bypassed when using the header "Accept: application/td+json"!
        return (thingCommand instanceof RetrieveThing || thingCommand instanceof RetrieveFeature) &&
                thingCommand.getDittoHeaders().getAccept()
                        .filter(ContentType.APPLICATION_TD_JSON.getValue()::equals)
                        .isPresent();
    }

    private static void rejectConditionHeadersOfWotTdRequest(final DittoHeaders dittoHeaders) {
        if (dittoHeaders.getCondition().isPresent()) {
            throw conditionHeaderNotAllowedForWotTdRequest(DittoHeaderDefinition.CONDITION, dittoHeaders);
        }
        if (dittoHeaders.getLiveChannelCondition().isPresent()) {
            throw conditionHeaderNotAllowedForWotTdRequest(DittoHeaderDefinition.LIVE_CHANNEL_CONDITION,
                    dittoHeaders);
        }
    }

    private static DittoHeaderInvalidException conditionHeaderNotAllowedForWotTdRequest(
            final DittoHeaderDefinition headerDefinition, final DittoHeaders dittoHeaders) {

        final String headerKey = headerDefinition.getKey();
        return DittoHeaderInvalidException.newBuilder()
                .withInvalidHeaderKey(headerKey)
                .message(MessageFormat.format(
                        "The header ''{0}'' is not supported when requesting a WoT Thing Description.", headerKey))
                .description(MessageFormat.format("Remove the ''{0}'' header or request the Thing without " +
                        "''Accept: {1}''.", headerKey, ContentType.APPLICATION_TD_JSON.getValue()))
                .dittoHeaders(dittoHeaders)
                .build();
    }

    /**
     * Limit view on entity of {@code ThingQueryCommandResponse} by enforcer.
     *
     * @param response the response.
     * @param enforcer the enforcer.
     * @return response with view on entity restricted by enforcer.
     */
    @SuppressWarnings("unchecked")
    <T extends ThingQueryCommandResponse<T>> T buildJsonViewForThingQueryCommandResponse(
            final ThingQueryCommandResponse<T> response, final Enforcer enforcer) {

        final JsonValue entity = response.getEntity();
        final JsonValue filteredView = getJsonViewForThingQueryCommandResponse(entity, response, enforcer);
        if (isFilterableObject(entity) || !filteredView.equals(entity)) {
            return response.setEntity(filteredView);
        } else {
            // a value which is not a JSON object and is readable as a whole:
            return (T) response;
        }
    }

    /**
     * Indicates whether the passed value is a JSON object whose fields can be filtered. JSON {@code null} is an object
     * as well, but cannot be filtered.
     *
     * @param value the value.
     * @return {@code true} if the value is a JSON object other than {@code null}.
     */
    static boolean isFilterableObject(final JsonValue value) {
        return value.isObject() && !value.isNull();
    }

    /**
     * Restricts the view on the entity of a {@code ThingQueryCommandResponse} by enforcer.
     * <p>
     * Retrieving a part of a thing only requires {@code READ} permission on its path or on any path below it. The
     * retrieved part is therefore returned as it would be part of the view the requester gets when retrieving the
     * whole thing: the fields of JSON objects, also of JSON objects contained in arrays, are filtered. Other values
     * (string, number, boolean, {@code null}) cannot be filtered and are only part of that view if the requester may
     * read them completely.
     * </p>
     *
     * @param entity the entity of the response.
     * @param response the response containing the entity.
     * @param enforcer the enforcer.
     * @return the view on the entity restricted by enforcer.
     * @throws DittoRuntimeException the "not accessible" error of the retrieved resource if nothing of a value which is
     * not a JSON object is part of that view.
     */
    static JsonValue getJsonViewForThingQueryCommandResponse(final JsonValue entity,
            final ThingQueryCommandResponse<?> response, final Enforcer enforcer) {

        if (isFilterableObject(entity)) {
            return getJsonViewForCommandResponse(entity.asObject(), response, enforcer);
        } else {
            final JsonPointer resourcePath = response.getResourcePath();
            if (resourcePath.isEmpty()) {
                throw notAccessible(response);
            }
            final AuthorizationContext authorizationContext = response.getDittoHeaders().getAuthorizationContext();
            if (entity.isNull()) {
                // a JSON null - also a "null" array like the one of a deleted feature definition - has nothing to
                // filter: it is returned as it is if a null at its path is part of the view on the whole thing (the
                // view of an array would be built from its elements, turning a "null" array into an empty one)
                return buildJsonViewAtPath(resourcePath, JsonFactory.nullLiteral(), authorizationContext, enforcer)
                        .map(view -> entity)
                        .orElseThrow(() -> notAccessible(response));
            }
            return buildJsonViewAtPath(resourcePath, entity, authorizationContext, enforcer)
                    .orElseThrow(() -> notAccessible(response));
        }
    }

    private static DittoRuntimeException notAccessible(final ThingCommandResponse<?> response) {
        final ThingId thingId = response.getEntityId();
        final DittoRuntimeExceptionBuilder<?> builder;
        if (response instanceof RetrieveAttributeResponse) {
            builder = AttributeNotAccessibleException.newBuilder(thingId,
                    response.getResourcePath().getSubPointer(1).orElseGet(JsonPointer::empty));
        } else if (response instanceof RetrieveAttributesResponse) {
            builder = AttributesNotAccessibleException.newBuilder(thingId);
        } else if (response instanceof RetrieveFeaturesResponse) {
            builder = FeaturesNotAccessibleException.newBuilder(thingId);
        } else if (response instanceof RetrieveFeatureResponse featureResponse) {
            builder = FeatureNotAccessibleException.newBuilder(thingId, featureResponse.getFeatureId());
        } else if (response instanceof RetrieveFeaturePropertiesResponse propertiesResponse) {
            builder = FeaturePropertiesNotAccessibleException.newBuilder(thingId, propertiesResponse.getFeatureId());
        } else if (response instanceof RetrieveFeatureDesiredPropertiesResponse desiredPropertiesResponse) {
            builder = FeatureDesiredPropertiesNotAccessibleException.newBuilder(thingId,
                    desiredPropertiesResponse.getFeatureId());
        } else if (response instanceof RetrieveFeaturePropertyResponse propertyResponse) {
            builder = FeaturePropertyNotAccessibleException.newBuilder(thingId, propertyResponse.getFeatureId(),
                    propertyResponse.getPropertyPointer());
        } else if (response instanceof RetrieveFeatureDesiredPropertyResponse desiredPropertyResponse) {
            builder = FeatureDesiredPropertyNotAccessibleException.newBuilder(thingId,
                    desiredPropertyResponse.getFeatureId(), desiredPropertyResponse.getDesiredPropertyPointer());
        } else if (response instanceof RetrieveFeatureDefinitionResponse definitionResponse) {
            builder = FeatureDefinitionNotAccessibleException.newBuilder(thingId, definitionResponse.getFeatureId());
        } else if (response instanceof RetrieveThingDefinitionResponse) {
            builder = ThingDefinitionNotAccessibleException.newBuilder(thingId);
        } else if (response instanceof RetrievePolicyIdResponse) {
            builder = PolicyIdNotAccessibleException.newBuilder(thingId);
        } else {
            builder = ThingNotAccessibleException.newBuilder(thingId);
        }
        return builder.dittoHeaders(response.getDittoHeaders()).build();
    }

    /**
     * Restricts the precondition headers of an authorized twin command to what the requester may read.
     * <p>
     * The things persistence evaluates {@code If-Match}, {@code If-None-Match} and {@code if-equal} against the
     * complete current value of the addressed resource. The entity tag of a sub-resource is computed from the values
     * of all its fields, and a failed {@code If-Match} even returns the current entity tag. If the requester may not
     * read the addressed resource completely (e.g. only some of its fields, or a field it may only write), the
     * outcome of these headers would reveal values the requester may not read. Therefore, in that case:
     * </p>
     * <ul>
     *     <li>{@code If-Match} and {@code If-None-Match} listing entity tags are removed from query commands (the
     *     response is the filtered resource, as if the header had not been sent) and rejected with status
     *     {@code 412} for modify commands, independently of the current value; the wildcard {@code *} only depends
     *     on the existence of the resource and is kept. The entity tag of a whole thing is based on its revision,
     *     which reveals no values, so entity tags addressing the whole thing are kept as well;</li>
     *     <li>{@code if-equal} is removed, so that the default {@code update} applies. This also applies to the
     *     whole thing, as {@code if-equal} compares the values sent with the current ones, e.g. of a merge patch
     *     containing only fields the requester may not read.</li>
     * </ul>
     *
     * @param command the authorized command.
     * @param enforcer the enforcer.
     * @return the command with the precondition headers the requester may use.
     * @throws ThingPreconditionFailedException if a modify command lists entity tags in {@code If-Match} or
     * {@code If-None-Match} for a sub-resource the requester may not read completely.
     */
    static ThingCommand<?> restrictPreconditionHeadersToReadableResource(final ThingCommand<?> command,
            final Enforcer enforcer) {

        final DittoHeaders dittoHeaders = command.getDittoHeaders();
        final boolean ifMatchListsEntityTags = listsEntityTags(dittoHeaders.getIfMatch().orElse(null));
        final boolean ifNoneMatchListsEntityTags = listsEntityTags(dittoHeaders.getIfNoneMatch().orElse(null));
        final boolean hasIfEqual = dittoHeaders.containsKey(DittoHeaderDefinition.IF_EQUAL.getKey());
        if ((!ifMatchListsEntityTags && !ifNoneMatchListsEntityTags && !hasIfEqual) ||
                command instanceof CreateThing) {
            return command;
        }
        final JsonPointer resourcePath = command.getResourcePath();
        if (isCompletelyReadable(resourcePath, dittoHeaders, enforcer)) {
            return command;
        }
        final boolean restrictEntityTags =
                (ifMatchListsEntityTags || ifNoneMatchListsEntityTags) && !resourcePath.isEmpty();
        if (restrictEntityTags && command instanceof ThingModifyCommand) {
            throw ThingPreconditionFailedException.newBuilder()
                    .message("The precondition headers 'If-Match' and 'If-None-Match' with entity tags are not " +
                            "supported for a resource you may not read completely.")
                    .description("Remove the entity tags from the headers, use '*', or ask for READ permission " +
                            "on the complete resource.")
                    .dittoHeaders(dittoHeaders)
                    .build();
        }
        if (!restrictEntityTags && !hasIfEqual) {
            return command;
        }
        final DittoHeadersBuilder<?, ?> headersBuilder = dittoHeaders.toBuilder()
                .removeHeader(DittoHeaderDefinition.IF_EQUAL.getKey());
        if (restrictEntityTags && ifMatchListsEntityTags) {
            headersBuilder.removeHeader(DittoHeaderDefinition.IF_MATCH.getKey());
        }
        if (restrictEntityTags && ifNoneMatchListsEntityTags) {
            headersBuilder.removeHeader(DittoHeaderDefinition.IF_NONE_MATCH.getKey());
        }
        return command.setDittoHeaders(headersBuilder.build());
    }

    /**
     * Removes the entity tag from a response for a sub-resource of a thing which the requester may not read
     * completely: the entity tag is computed from the values of all fields of the sub-resource (for a merge, of the
     * merged sub-resource) and would reveal values of fields the requester may not read. The entity tag of a whole
     * thing is based on its revision and is kept.
     *
     * @param response the (filtered) response.
     * @param enforcer the enforcer.
     * @return the response without entity tag if the requester may not read its sub-resource completely.
     */
    static <T extends ThingCommandResponse<?>> T removeEntityTagOfNotCompletelyReadableSubResource(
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

        return enforcer.hasUnrestrictedPermissions(PoliciesResourceType.thingResource(resourcePath),
                dittoHeaders.getAuthorizationContext(), Permission.READ);
    }

    /**
     * Prepares a passed in {@code authorizedThingCommand} before sending it to the persistence.
     *
     * @param authorizedThingCommand command to prepare.
     * @return the passed in authorizedThingCommand.
     */
    private ThingCommand<?> prepareThingCommandBeforeSendingToPersistence(
            final ThingCommand<?> authorizedThingCommand) {

        if (NAMESPACE_INSPECTION_LOGGERS.containsKey(authorizedThingCommand.getEntityId().getNamespace())) {
            final ThreadSafeDittoLogger namespaceLogger = NAMESPACE_INSPECTION_LOGGERS
                    .get(authorizedThingCommand.getEntityId().getNamespace()).withCorrelationId(authorizedThingCommand);
            if (authorizedThingCommand instanceof ThingModifyCommand) {
                final JsonValue value = ((ThingModifyCommand<?>) authorizedThingCommand).getEntity().orElse(null);
                if (null != value) {
                    final Set<ResourceKey> resourceKeys =
                            calculateLeaves(authorizedThingCommand.getResourcePath(), value);
                    namespaceLogger.info("Forwarding modify command type <{}> with resourceKeys <{}>",
                            authorizedThingCommand.getType(),
                            resourceKeys);
                }
            }
            namespaceLogger
                    .debug("Forwarding command type <{}>: <{}>", authorizedThingCommand.getType(),
                            authorizedThingCommand);
        }
        return authorizedThingCommand;
    }

    /**
     * Restrict view on a JSON object by enforcer.
     * The allowlisted fields ({@code thingId}, {@code _revision}, ...) are fields of the thing itself: they are only
     * kept in a view on the whole thing, not in a view on a part of it, which may contain fields of the same names.
     *
     * @param responseEntity the JSON object to restrict view on.
     * @param response the command response containing the object.
     * @param enforcer the enforcer.
     * @return JSON object with view restricted by enforcer.
     */
    static JsonObject getJsonViewForCommandResponse(final JsonObject responseEntity,
            final CommandResponse<?> response,
            final Enforcer enforcer) {

        final JsonPointer resourcePath = response.getResourcePath();
        final AuthorizationContext authorizationContext = response.getDittoHeaders().getAuthorizationContext();
        if (resourcePath.isEmpty()) {
            return enforcer.buildJsonView(ResourceKey.newInstance(ThingConstants.ENTITY_TYPE, resourcePath),
                    responseEntity, authorizationContext, THING_QUERY_COMMAND_RESPONSE_ALLOWLIST,
                    Permissions.newInstance(Permission.READ));
        } else {
            return buildJsonViewAtPath(resourcePath, responseEntity, authorizationContext, enforcer)
                    .filter(JsonValue::isObject)
                    .map(JsonValue::asObject)
                    .orElseGet(JsonObject::empty);
        }
    }

    /**
     * Restrict view on a value at a path of a thing by enforcer, as the value would be part of the view on the whole
     * thing. The view is built from the root of the thing, so that the permissions of every field are determined by
     * its complete path in the thing.
     *
     * @param resourcePath the path of the value in the thing, not empty.
     * @param value the value to restrict view on.
     * @param authorizationContext the authorization context of the requester.
     * @param enforcer the enforcer.
     * @return the value with view restricted by enforcer, or an empty optional if nothing of it may be read.
     */
    private static Optional<JsonValue> buildJsonViewAtPath(final JsonPointer resourcePath, final JsonValue value,
            final AuthorizationContext authorizationContext, final Enforcer enforcer) {

        final JsonObject thingWithValue = JsonObject.newBuilder().set(resourcePath, value).build();
        return enforcer.buildJsonView(ResourceKey.newInstance(ThingConstants.ENTITY_TYPE, JsonPointer.empty()),
                        thingWithValue, authorizationContext, Permissions.newInstance(Permission.READ))
                .getValue(resourcePath);
    }

    /**
     * Create error due to failing to execute a thing-command in the expected way.
     *
     * @param thingCommand the command.
     * @return the error.
     */
    static DittoRuntimeException errorForThingCommand(final ThingCommand<?> thingCommand) {

        final CommandToExceptionRegistry<ThingCommand<?>, DittoRuntimeException> registry =
                thingCommand instanceof ThingModifyCommand
                        ? ThingCommandToModifyExceptionRegistry.getInstance()
                        : ThingCommandToAccessExceptionRegistry.getInstance();
        return registry.exceptionFrom(thingCommand);
    }

    /**
     * Authorize a thing-command by a policy enforcer.
     *
     * @param <T> type of the thing-command.
     * @param enforcer the enforcer.
     * @param command the command to authorize.
     * @return optionally the authorized command extended by read subjects.
     */
    static <T extends ThingCommand<T>> T authorizeByPolicyOrThrow(final PolicyEnforcer policyEnforcer,
            final ThingCommand<T> command,
            final boolean includePartialReadSubjects) {

        final Enforcer enforcer = policyEnforcer.getEnforcer();
        final var thingResourceKey = PoliciesResourceType.thingResource(command.getResourcePath());
        final var dittoHeaders = command.getDittoHeaders();
        final var authorizationContext = dittoHeaders.getAuthorizationContext();

        final boolean commandAuthorized;
        if (command instanceof MergeThing mergeThing) {
            commandAuthorized = enforceMergeThingCommand(enforcer, mergeThing, thingResourceKey, authorizationContext);
        } else if (command instanceof ThingModifyCommand) {
            commandAuthorized =
                    enforcer.hasUnrestrictedPermissions(thingResourceKey, authorizationContext, Permission.WRITE);
        } else {
            commandAuthorized = enforcer.hasPartialPermissions(thingResourceKey, authorizationContext, Permission.READ);
        }

        // checked before evaluating the conditions, as their errors would reveal the thing's existence as well:
        if (!commandAuthorized && !(command instanceof CreateThing) &&
                isThingExistenceToBeHidden(enforcer, authorizationContext,
                        FeatureToggle.isHideInaccessibleEntityExistenceEnabled())) {
            throw thingNotAccessible(command.getEntityId(), dittoHeaders);
        }

        final var condition = dittoHeaders.getCondition();
        if (!(command instanceof CreateThing) && condition.isPresent()) {
            enforceReadPermissionOnCondition(condition.get(), enforcer, dittoHeaders,
                    () -> ThingConditionFailedException.newBuilderForInsufficientPermission(dittoHeaders).build());
        }
        // checked independently of the condition, as both are evaluated against the full thing:
        if (command instanceof ThingQueryCommand) {
            dittoHeaders.getLiveChannelCondition()
                    .ifPresent(liveChannelCondition -> enforceReadPermissionOnCondition(liveChannelCondition, enforcer,
                            dittoHeaders,
                            () -> ThingConditionFailedException.newBuilderForInsufficientLiveChannelPermission(
                                    dittoHeaders).build()));
        }

        if (command instanceof MergeThing mergeThing) {
            mergeThing.getPatchConditions()
                    .ifPresent(patchConditions -> enforceReadPermissionOnPatchConditions(patchConditions, enforcer, dittoHeaders));
        }

        if (commandAuthorized) {
            return addEffectedReadSubjectsToThingSignal(command, policyEnforcer, includePartialReadSubjects);
        } else {
            throw errorForThingCommand(command);
        }
    }

    /**
     * Determines whether the existence of a thing must be hidden from a requester whose signal was rejected, which is
     * the case if the requester was not granted any permission on the thing or on its messages.
     * Such a requester must get the same error as for a nonexistent thing, otherwise the error could be used to
     * enumerate existing thing IDs.
     *
     * @param enforcer the enforcer of the existing thing.
     * @param authorizationContext the authorization context of the requester.
     * @param hidingEnabled whether hiding the existence of inaccessible entities is enabled at all.
     * @return {@code true} if the thing's existence must be hidden from the requester.
     */
    static boolean isThingExistenceToBeHidden(final Enforcer enforcer,
            final AuthorizationContext authorizationContext,
            final boolean hidingEnabled) {

        if (!hidingEnabled) {
            return false;
        }
        final var thingRoot = PoliciesResourceType.thingResource(JsonPointer.empty());
        final var messageRoot = PoliciesResourceType.messageResource(JsonPointer.empty());
        return Stream.of(thingRoot, messageRoot)
                .noneMatch(resourceKey ->
                        enforcer.hasPartialPermissions(resourceKey, authorizationContext, Permission.READ) ||
                                enforcer.hasPartialPermissions(resourceKey, authorizationContext, Permission.WRITE));
    }

    /**
     * Creates the error which is also returned for signals addressing a nonexistent thing.
     *
     * @param thingId the ID of the thing.
     * @param dittoHeaders the headers of the rejected signal.
     * @return the error.
     */
    static ThingNotAccessibleException thingNotAccessible(final ThingId thingId, final DittoHeaders dittoHeaders) {
        return ThingNotAccessibleException.newBuilder(thingId)
                .dittoHeaders(dittoHeaders)
                .build();
    }

    private CompletionStage<Done> handleFailedCreateThing(
            final CreateThing createThing,
            final PolicyEnforcer policyEnforcer) {

        if (shouldDeletePolicy(createThing)) {
            return deletePolicy(policyEnforcer.getPolicy().flatMap(Policy::getEntityId).orElseThrow(), createThing);
        }
        return CompletableFuture.completedFuture(Done.getInstance());
    }

    private static boolean shouldDeletePolicy(final CreateThing createThing) {
        return wasPolicyCopied(createThing)
                || wasInlinePolicyCreated(createThing)
                || wasDefaultPolicyCreated(createThing);
    }

    private static boolean wasPolicyCopied(final CreateThing createThing) {
        return createThing.getPolicyIdOrPlaceholder().isPresent();
    }

    private static boolean wasInlinePolicyCreated(final CreateThing createThing) {
        return createThing.getInitialPolicy().isPresent();
    }

    private static boolean wasDefaultPolicyCreated(final CreateThing createThing) {
        return createThing.getThing().getPolicyId().isEmpty() && createThing.getPolicyIdOrPlaceholder().isEmpty();
    }

    private CompletionStage<Done> deletePolicy(final PolicyId policyId, final CreateThing createThing) {
        final DittoHeaders dittoHeaders = createThing.getDittoHeaders();
        final var dittoHeadersForCreatePolicy = DittoHeaders.newBuilder(dittoHeaders)
                .removePreconditionHeaders()
                .responseRequired(true)
                .putHeader(DittoHeaderDefinition.DITTO_SUDO.getKey(), "true")
                .build();
        return doDeletePolicy(DeletePolicy.of(policyId, dittoHeadersForCreatePolicy));
    }

    private CompletionStage<Done> doDeletePolicy(final DeletePolicy deletePolicy) {
        return AskWithRetry.askWithRetry(policiesShardRegion, deletePolicy, askWithRetryConfig, actorSystem,
                        this::handleDeletePolicyResponse)
                .thenComposeAsync(success -> {
                    if (Boolean.FALSE.equals(success)) {
                        return doDeletePolicy(deletePolicy);
                    }
                    return CompletableFuture.completedFuture(Done.getInstance());
                }, enforcementExecutor);
    }

    private boolean handleDeletePolicyResponse(final Object policyResponse) {
        //not accessible means already deleted and can be considered as success
        return policyResponse instanceof DeletePolicyResponse || policyResponse instanceof PolicyNotAccessibleException;
    }


    /**
     * Extend a signal by subject headers given with granted and revoked READ access.
     * The subjects are provided by the given enforcer for the resource type {@link ThingConstants#ENTITY_TYPE}.
     *
     * @param signal the signal to extend.
     * @param enforcer the enforcer.
     * @return the extended signal.
     */
    static <T extends Signal<T>> T addEffectedReadSubjectsToThingSignal(final Signal<T> signal,
            final PolicyEnforcer policyEnforcer,
            final boolean includePartialReadSubjects) {

        final var eventResourcePath = signal.getResourcePath();
        final var eventResourceKey = ResourceKey.newInstance(ThingConstants.ENTITY_TYPE, eventResourcePath);

        // getReadGrantedSubjectsHeaderValue memoizes both the policy-tree walk and the rendering of the resulting
        // header value per resource on the PolicyEnforcer, so repeated events on the same resource path neither
        // re-walk the tree nor re-serialize the (unchanged) subject list per event. The rendered set is identical
        // to the previous
        //   getSubjectsWithUnrestrictedPermission(eventResourceKey) ∪ getSubjectsWithPartialPermission(root)
        // because getSubjectsWithPartialPermission(root, READ) == partialOnly(root) ∪ unrestricted(root).
        final var newHeaders = DittoHeaders.newBuilder(signal.getDittoHeaders())
                .readGrantedSubjects(
                        policyEnforcer.getReadGrantedSubjectsHeaderValue(eventResourceKey, includePartialReadSubjects))
                .build();

        return signal.setDittoHeaders(newHeaders);
    }

    /**
     * Enforces READ permission on all resources referenced in the {@code condition} header of the passed headers, if
     * present, as the condition is evaluated against the full thing.
     *
     * @param enforcer the enforcer to check the permissions with.
     * @param dittoHeaders the headers containing the condition and the authorization context.
     * @throws ThingConditionFailedException if the requester lacks READ permission on any referenced resource.
     * @throws ThingConditionInvalidException if the condition could not be parsed.
     */
    static void enforceReadPermissionOnConditionHeader(final Enforcer enforcer, final DittoHeaders dittoHeaders) {
        dittoHeaders.getCondition()
                .ifPresent(condition -> enforceReadPermissionOnCondition(condition, enforcer, dittoHeaders,
                        () -> ThingConditionFailedException.newBuilderForInsufficientPermission(dittoHeaders)
                                .build()));
    }

    private static void enforceReadPermissionOnCondition(final String condition,
            final Enforcer enforcer,
            final DittoHeaders dittoHeaders,
            final Supplier<DittoRuntimeException> exceptionSupplier) {

        final var authorizationContext = dittoHeaders.getAuthorizationContext();
        final var rootNode = tryParseRqlCondition(condition, dittoHeaders);
        final var resourceKeys = determineResourceKeys(rootNode, dittoHeaders);

        if (!enforcer.hasUnrestrictedPermissions(resourceKeys, authorizationContext, Permission.READ)) {
            throw exceptionSupplier.get();
        }
    }

    /**
     * Enforces read permissions for all RQL expressions in patch conditions.
     * This method ensures that the user has READ permission on all resources
     * referenced in the patch conditions before allowing the merge operation.
     * 
     * <p>
     * The method collects all resource keys from all RQL expressions in the
     * patch conditions and checks if the user has unrestricted READ permissions
     * on all of them.
     * </p>
     * 
     * @param patchConditions the map containing JsonPointer-to-RQL-condition mappings
     * @param enforcer the policy enforcer to check permissions against
     * @param dittoHeaders the Ditto headers for error reporting
     * @throws ThingConditionFailedException if the user lacks READ permission on any referenced resource
     * @since 3.8.0
     */
    private static void enforceReadPermissionOnPatchConditions(final Map<JsonPointer, String> patchConditions,
            final Enforcer enforcer,
            final DittoHeaders dittoHeaders) {

        final var authorizationContext = dittoHeaders.getAuthorizationContext();
        final Set<ResourceKey> allResourceKeys = new HashSet<>();

        for (final Map.Entry<JsonPointer, String> entry : patchConditions.entrySet()) {
            final String conditionExpression = entry.getValue();
            final var rootNode = tryParseRqlCondition(conditionExpression, dittoHeaders);
            final var resourceKeys = determineResourceKeys(rootNode, dittoHeaders);
            allResourceKeys.addAll(resourceKeys);
        }

        if (!enforcer.hasUnrestrictedPermissions(allResourceKeys, authorizationContext, Permission.READ)) {
            throw ThingConditionFailedException.newBuilderForInsufficientPermission(dittoHeaders).build();
        }
    }

    private static RootNode tryParseRqlCondition(final String condition, final DittoHeaders dittoHeaders) {
        try {
            return RqlPredicateParser.getInstance().parse(condition);
        } catch (final ParserException e) {
            throw ThingConditionInvalidException.newBuilder(condition, e.getMessage())
                    .dittoHeaders(dittoHeaders)
                    .build();
        }
    }

    private static Set<ResourceKey> determineResourceKeys(final RootNode rootNode, final DittoHeaders dittoHeaders) {
        final var visitor = FieldNamesPredicateVisitor.getNewInstance();
        visitor.visit(rootNode);
        final var extractedFieldNames = visitor.getFieldNames();

        return extractedFieldNames.stream()
                .map(fieldName -> tryGetResourceKey(fieldName, dittoHeaders))
                .collect(Collectors.toSet());
    }

    private static ResourceKey tryGetResourceKey(final String fieldName, final DittoHeaders dittoHeaders) {
        try {
            return PoliciesResourceType.thingResource(fieldName);
        } catch (final JsonPointerInvalidException e) {
            throw ThingConditionInvalidException.newBuilder(fieldName, e.getDescription().orElse(""))
                    .dittoHeaders(dittoHeaders)
                    .build();
        }
    }

    private static boolean enforceMergeThingCommand(final Enforcer enforcer,
            final MergeThing command,
            final ResourceKey thingResourceKey,
            final AuthorizationContext authorizationContext) {

        final JsonValue mergeValue = command.getEntity().orElseGet(command::getValue);
        final JsonPointer path = command.getPath();
        // a regex deletion key as last path segment modifies the keys of its parent:
        final boolean regexDeletionAtPath = !path.isEmpty() &&
                path.getLeaf().filter(leaf -> JsonMergePatch.isDeletionByRegex(leaf, mergeValue)).isPresent();
        final ResourceKey mergedResourceKey =
                regexDeletionAtPath ? PoliciesResourceType.thingResource(path.cutLeaf()) : thingResourceKey;

        if (enforcer.hasUnrestrictedPermissions(mergedResourceKey, authorizationContext, Permission.WRITE)) {
            // unrestricted permissions at mergedResourceKey level
            return true;
        } else if (enforcer.hasPartialPermissions(mergedResourceKey, authorizationContext, Permission.WRITE)) {
            // in case of partial permissions at mergedResourceKey level check all leaves of merge patch for
            // unrestricted permissions - the leaves are calculated on the merge patch wrapped at its path, the same
            // way as the merge patch is applied
            final JsonValue mergePatch = path.isEmpty() ? mergeValue : JsonFactory.newObject(path, mergeValue);
            final Set<ResourceKey> resourceKeys = calculateLeaves(JsonPointer.empty(), mergePatch);
            return enforcer.hasUnrestrictedPermissions(resourceKeys, authorizationContext, Permission.WRITE);
        } else {
            // not even partial permission
            return false;
        }
    }

    private static Set<ResourceKey> calculateLeaves(final JsonPointer path, final JsonValue value) {
        // a JSON null also is an (empty) JsonObject, so check for null first - deleting a field is writing it;
        // an empty JsonObject is a leaf as well, as it replaces a non-object value or creates the field:
        if (value.isNull() || !value.isObject() || value.asObject().isEmpty()) {
            return Set.of(PoliciesResourceType.thingResource(path));
        } else {
            return value.asObject().stream()
                    .map(f -> {
                        final JsonKey key = f.getKey();
                        if (JsonMergePatch.isDeletionByRegex(key, f.getValue())) {
                            // if regex is contained, writing all below that path must be granted in the policy:
                            return Set.of(PoliciesResourceType.thingResource(path));
                        } else {
                            return calculateLeaves(path.append(key.asPointer()), f.getValue());
                        }
                    })
                    .reduce(new HashSet<>(), ThingCommandEnforcement::addAll, ThingCommandEnforcement::addAll);
        }
    }

    private static Set<ResourceKey> addAll(final Set<ResourceKey> result, final Set<ResourceKey> toBeAdded) {
        result.addAll(toBeAdded);
        return result;
    }

}
