/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.eclipse.ditto.things.service.enforcement.TestSetup.THING_ID;

import java.util.concurrent.CompletionException;
import java.util.function.UnaryOperator;

import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.ActorSystem;
import org.apache.pekko.testkit.javadsl.TestKit;
import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.auth.AuthorizationSubject;
import org.eclipse.ditto.base.model.auth.DittoAuthorizationContextType;
import org.eclipse.ditto.base.model.headers.DittoHeaderDefinition;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.headers.DittoHeadersBuilder;
import org.eclipse.ditto.base.model.headers.IfEqual;
import org.eclipse.ditto.base.model.headers.entitytag.EntityTag;
import org.eclipse.ditto.base.model.headers.entitytag.EntityTagMatchers;
import org.eclipse.ditto.internal.utils.config.DefaultScopedConfig;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.enforcement.config.DefaultEnforcementConfig;
import org.eclipse.ditto.policies.model.Permissions;
import org.eclipse.ditto.policies.model.PoliciesModelFactory;
import org.eclipse.ditto.policies.model.PoliciesResourceType;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.SubjectIssuer;
import org.eclipse.ditto.things.api.Permission;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingsModelFactory;
import org.eclipse.ditto.things.model.signals.commands.ThingCommand;
import org.eclipse.ditto.things.model.signals.commands.ThingCommandResponse;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingPreconditionFailedException;
import org.eclipse.ditto.things.model.signals.commands.modify.MergeThing;
import org.eclipse.ditto.things.model.signals.commands.modify.MergeThingResponse;
import org.eclipse.ditto.things.model.signals.commands.modify.ModifyFeatureProperty;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveAttribute;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveAttributeResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeatureProperties;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeaturePropertiesResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveThing;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveThingResponse;
import org.eclipse.ditto.things.model.signals.commands.query.ThingQueryCommandResponse;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.typesafe.config.ConfigFactory;

/**
 * Tests that {@link ThingCommandEnforcement} neither returns entity tags of sub-resources which the requester may not
 * read completely nor lets the persistence evaluate the precondition headers {@code If-Match}, {@code If-None-Match}
 * and {@code if-equal} against them, as they depend on the values of all fields of the sub-resource.
 */
public final class ThingCommandEnforcementEntityTagTest {

    private static final String PARTIAL = "partial";
    private static final String FULL = "full";
    private static final String FEATURE_ID = "f";
    private static final JsonObject PROPERTIES = JsonObject.newBuilder()
            .set("public", 1)
            .set("hidden", "pin-8308")
            .build();
    private static final EntityTag PROPERTIES_ETAG = EntityTag.fromEntity(
            ThingsModelFactory.newFeatureProperties(PROPERTIES)).orElseThrow();
    private static final EntityTagMatchers MATCHING = EntityTagMatchers.fromStrings(PROPERTIES_ETAG.toString());

    private ActorSystem system;
    private PolicyEnforcer policyEnforcer;

    @Before
    public void setUp() {
        system = ActorSystem.create("ThingCommandEnforcementEntityTagTest", ConfigFactory.load("test"));
        policyEnforcer = PolicyEnforcer.of(PoliciesModelFactory.newPolicyBuilder(PolicyId.of("policy:id"))
                .setRevision(1L)
                .forLabel("partial")
                .setSubject(SubjectIssuer.GOOGLE, PARTIAL)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.of("/thingId")),
                        Permissions.newInstance(Permission.READ))
                .setGrantedPermissions(PoliciesResourceType.thingResource(
                                JsonPointer.of("/features/" + FEATURE_ID + "/properties/public")),
                        Permissions.newInstance(Permission.READ))
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.of("/attributes/config/pin")),
                        Permissions.newInstance(Permission.READ))
                .forLabel("partial-write")
                .setSubject(SubjectIssuer.GOOGLE, PARTIAL)
                .setGrantedPermissions(PoliciesResourceType.thingResource(
                                JsonPointer.of("/features/" + FEATURE_ID + "/properties")),
                        Permissions.newInstance(Permission.WRITE))
                .forLabel("full")
                .setSubject(SubjectIssuer.GOOGLE, FULL)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .build());
    }

    @After
    public void tearDown() {
        TestKit.shutdownActorSystem(system);
    }

    @Test
    public void conditionalHeadersOfPartialReaderAreNotForwardedToPersistence() {
        final ThingCommand<?> authorized = authorize(retrieveProperties(PARTIAL,
                b -> b.ifNoneMatch(MATCHING).ifMatch(MATCHING)));

        assertThat(authorized.getDittoHeaders().getIfNoneMatch()).isEmpty();
        assertThat(authorized.getDittoHeaders().getIfMatch()).isEmpty();
    }

    @Test
    public void conditionalHeadersOfFullReaderAreForwardedToPersistence() {
        final ThingCommand<?> authorized = authorize(retrieveProperties(FULL,
                b -> b.ifNoneMatch(MATCHING).ifMatch(MATCHING)));

        assertThat(authorized.getDittoHeaders().getIfNoneMatch()).contains(MATCHING);
        assertThat(authorized.getDittoHeaders().getIfMatch()).contains(MATCHING);
    }

    @Test
    public void wildcardConditionalHeadersOfPartialReaderAreForwardedToPersistence() {
        final EntityTagMatchers wildcard = EntityTagMatchers.fromStrings("*");
        final ThingCommand<?> authorized = authorize(retrieveProperties(PARTIAL,
                b -> b.ifNoneMatch(wildcard).ifMatch(wildcard)));

        assertThat(authorized.getDittoHeaders().getIfNoneMatch()).contains(wildcard);
        assertThat(authorized.getDittoHeaders().getIfMatch()).contains(wildcard);
    }

    @Test
    public void onlyListedEntityTagsAreRemovedForPartialReader() {
        final EntityTagMatchers wildcard = EntityTagMatchers.fromStrings("*");
        final ThingCommand<?> authorized = authorize(retrieveProperties(PARTIAL,
                b -> b.ifNoneMatch(MATCHING).ifMatch(wildcard)));

        assertThat(authorized.getDittoHeaders().getIfNoneMatch()).isEmpty();
        assertThat(authorized.getDittoHeaders().getIfMatch()).contains(wildcard);
    }

    @Test
    public void ifEqualOfPartialReaderIsRemovedFromQuery() {
        final ThingCommand<?> authorized = authorize(retrieveProperties(PARTIAL, b -> b.ifEqual(IfEqual.SKIP)));

        assertThat(authorized.getDittoHeaders()).doesNotContainKey(DittoHeaderDefinition.IF_EQUAL.getKey());
    }

    @Test
    public void conditionalHeadersOnWholeThingAreForwardedForPartialReader() {
        final EntityTagMatchers revision = EntityTagMatchers.fromStrings("\"rev:3\"");
        final ThingCommand<?> authorized = authorize(RetrieveThing.of(THING_ID,
                headers(PARTIAL, b -> b.ifNoneMatch(revision))));

        assertThat(authorized.getDittoHeaders().getIfNoneMatch()).contains(revision);
    }

    @Test
    public void otherHeadersOfPartialReaderAreKept() {
        final ThingCommand<?> authorized = authorize(retrieveProperties(PARTIAL,
                b -> b.ifNoneMatch(MATCHING).correlationId("my-correlation-id")));

        assertThat(authorized.getDittoHeaders().getCorrelationId()).contains("my-correlation-id");
        assertThat(authorized.getDittoHeaders().getAuthorizationContext().getFirstAuthorizationSubject()
                .map(AuthorizationSubject::getId)).contains(SubjectIssuer.GOOGLE + ":" + PARTIAL);
    }

    @Test
    public void entityTagIsRemovedFromFilteredResponseOfPartialReader() {
        final ThingQueryCommandResponse<?> response = filter(RetrieveFeaturePropertiesResponse.of(THING_ID,
                FEATURE_ID, PROPERTIES, headers(PARTIAL, b -> b.eTag(PROPERTIES_ETAG))));

        assertThat(response.getEntity()).isEqualTo(JsonObject.newBuilder().set("public", 1).build());
        assertThat(response.getDittoHeaders().getETag()).isEmpty();
    }

    @Test
    public void entityTagIsKeptForFullReader() {
        final ThingQueryCommandResponse<?> response = filter(RetrieveFeaturePropertiesResponse.of(THING_ID,
                FEATURE_ID, PROPERTIES, headers(FULL, b -> b.eTag(PROPERTIES_ETAG))));

        assertThat(response.getEntity()).isEqualTo(PROPERTIES);
        assertThat(response.getDittoHeaders().getETag()).contains(PROPERTIES_ETAG);
    }

    @Test
    public void revisionEntityTagOfWholeThingIsKeptForPartialReader() {
        final EntityTag revision = EntityTag.fromString("\"rev:3\"");
        final Thing thing = ThingsModelFactory.newThingBuilder()
                .setId(THING_ID)
                .setFeatureProperties(FEATURE_ID, ThingsModelFactory.newFeatureProperties(PROPERTIES))
                .build();
        final ThingQueryCommandResponse<?> response = filter(RetrieveThingResponse.of(THING_ID, thing, null, null,
                headers(PARTIAL, b -> b.eTag(revision))));

        assertThat(response.getDittoHeaders().getETag()).contains(revision);
    }

    @Test
    public void entityTagOfPartiallyReadableObjectAttributeIsRemoved() {
        final JsonObject config = JsonObject.newBuilder().set("pin", 1234).set("secret", "s3cr3t").build();
        final EntityTag configEtag = EntityTag.fromEntity(config).orElseThrow();
        final ThingQueryCommandResponse<?> response = filter(RetrieveAttributeResponse.of(THING_ID,
                JsonPointer.of("config"), config, headers(PARTIAL, b -> b.eTag(configEtag))));

        assertThat(response.getEntity()).isEqualTo(JsonObject.newBuilder().set("pin", 1234).build());
        assertThat(response.getDittoHeaders().getETag()).isEmpty();
        assertThat(authorize(RetrieveAttribute.of(THING_ID, JsonPointer.of("config"),
                headers(PARTIAL, b -> b.ifNoneMatch(EntityTagMatchers.fromStrings(configEtag.toString())))))
                .getDittoHeaders().getIfNoneMatch()).isEmpty();
    }

    @Test
    public void entityTagOfFullyReadableValueIsKeptForPartialReader() {
        final EntityTag pinEtag = EntityTag.fromEntity(JsonValue.of(1234)).orElseThrow();
        final ThingQueryCommandResponse<?> response = filter(RetrieveAttributeResponse.of(THING_ID,
                JsonPointer.of("config/pin"), JsonValue.of(1234), headers(PARTIAL, b -> b.eTag(pinEtag))));

        assertThat(response.getDittoHeaders().getETag()).contains(pinEtag);
    }

    @Test
    public void modifyOfWriteOnlyFieldWithEntityTagIsRejectedWithoutRevealingTheCurrentEntityTag() {
        final EntityTagMatchers guess = EntityTagMatchers.fromStrings("\"hash:00000000\"");
        final Throwable error = authorizationError(modifyHidden(PARTIAL, b -> b.ifMatch(guess)));

        assertThat(error).isInstanceOf(ThingPreconditionFailedException.class);
        assertThat(((ThingPreconditionFailedException) error).getDittoHeaders().getETag()).isEmpty();
        assertThat(error.getMessage()).doesNotContain("hash:");
    }

    @Test
    public void modifyOfWriteOnlyFieldWithIfNoneMatchEntityTagIsRejected() {
        final Throwable error = authorizationError(modifyHidden(PARTIAL, b -> b.ifNoneMatch(MATCHING)));

        assertThat(error).isInstanceOf(ThingPreconditionFailedException.class);
    }

    @Test
    public void modifyOfWriteOnlyFieldWithWildcardIsForwarded() {
        final EntityTagMatchers wildcard = EntityTagMatchers.fromStrings("*");
        final ThingCommand<?> authorized = authorize(modifyHidden(PARTIAL, b -> b.ifMatch(wildcard)));

        assertThat(authorized.getDittoHeaders().getIfMatch()).contains(wildcard);
    }

    @Test
    public void ifEqualOfModifyOnWriteOnlyFieldIsRemoved() {
        final ThingCommand<?> authorized = authorize(modifyHidden(PARTIAL, b -> b.ifEqual(IfEqual.SKIP)));

        assertThat(authorized.getDittoHeaders()).doesNotContainKey(DittoHeaderDefinition.IF_EQUAL.getKey());
    }

    @Test
    public void ifEqualOfMergeOnWholeThingIsRemovedForPartialReader() {
        final MergeThing merge = MergeThing.of(THING_ID, JsonPointer.empty(),
                JsonObject.newBuilder()
                        .set(JsonPointer.of("features/" + FEATURE_ID + "/properties/hidden"), "pin-0000")
                        .build(),
                headers(PARTIAL, b -> b.ifEqual(IfEqual.SKIP)));

        final ThingCommand<?> authorized = authorize(merge);

        assertThat(authorized.getDittoHeaders()).doesNotContainKey(DittoHeaderDefinition.IF_EQUAL.getKey());
    }

    @Test
    public void preconditionHeadersOfFullReaderAreKeptOnModify() {
        final ThingCommand<?> authorized = authorize(modifyHidden(FULL,
                b -> b.ifMatch(MATCHING).ifEqual(IfEqual.SKIP)));

        assertThat(authorized.getDittoHeaders().getIfMatch()).contains(MATCHING);
        assertThat(authorized.getDittoHeaders().getIfEqual()).contains(IfEqual.SKIP);
    }

    @Test
    public void entityTagOfMergeResponseIsRemovedForPartialReader() {
        final MergeThingResponse response = MergeThingResponse.of(THING_ID,
                JsonPointer.of("features/" + FEATURE_ID + "/properties"),
                headers(PARTIAL, b -> b.eTag(PROPERTIES_ETAG)));

        assertThat(enforcement().shouldFilterCommandResponse(response)).isTrue();
        assertThat(filterAny(response).getDittoHeaders().getETag()).isEmpty();
    }

    @Test
    public void entityTagOfMergeResponseIsKeptForFullReaderAndForWholeThing() {
        final EntityTag revision = EntityTag.fromString("\"rev:3\"");

        assertThat(filterAny(MergeThingResponse.of(THING_ID,
                JsonPointer.of("features/" + FEATURE_ID + "/properties"),
                headers(FULL, b -> b.eTag(PROPERTIES_ETAG)))).getDittoHeaders().getETag())
                .contains(PROPERTIES_ETAG);
        assertThat(filterAny(MergeThingResponse.of(THING_ID, JsonPointer.empty(),
                headers(PARTIAL, b -> b.eTag(revision)))).getDittoHeaders().getETag())
                .contains(revision);
    }

    @Test
    public void mergeResponseWithoutEntityTagIsNotFiltered() {
        assertThat(enforcement().shouldFilterCommandResponse(MergeThingResponse.of(THING_ID,
                JsonPointer.of("features/" + FEATURE_ID + "/properties"), headers(PARTIAL, b -> b)))).isFalse();
    }

    private ThingCommandEnforcement enforcement() {
        return new ThingCommandEnforcement(system, ActorRef.noSender(),
                DefaultEnforcementConfig.of(DefaultScopedConfig.dittoScoped(system.settings().config())),
                false, true);
    }

    private ThingCommand<?> authorize(final ThingCommand<?> command) {
        return enforcement().authorizeSignal(command, policyEnforcer).toCompletableFuture().join();
    }

    private Throwable authorizationError(final ThingCommand<?> command) {
        final Throwable error = catchThrowable(() -> authorize(command));
        return error instanceof CompletionException ? error.getCause() : error;
    }

    private ThingCommandResponse<?> filterAny(final ThingCommandResponse<?> response) {
        return enforcement().filterResponse(response, policyEnforcer).toCompletableFuture().join();
    }

    private ThingQueryCommandResponse<?> filter(final ThingCommandResponse<?> response) {
        return (ThingQueryCommandResponse<?>) enforcement().filterResponse(response, policyEnforcer)
                .toCompletableFuture()
                .join();
    }

    private static ModifyFeatureProperty modifyHidden(final String subject,
            final UnaryOperator<DittoHeadersBuilder<?, ?>> headersCustomizer) {

        return ModifyFeatureProperty.of(THING_ID, FEATURE_ID, JsonPointer.of("hidden"), JsonValue.of("pin-0000"),
                headers(subject, headersCustomizer));
    }

    private static RetrieveFeatureProperties retrieveProperties(final String subject,
            final UnaryOperator<DittoHeadersBuilder<?, ?>> headersCustomizer) {

        return RetrieveFeatureProperties.of(THING_ID, FEATURE_ID, headers(subject, headersCustomizer));
    }

    private static DittoHeaders headers(final String subject,
            final UnaryOperator<DittoHeadersBuilder<?, ?>> headersCustomizer) {

        final DittoHeadersBuilder<?, ?> builder = DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationContext.newInstance(DittoAuthorizationContextType.UNSPECIFIED,
                        AuthorizationSubject.newInstance(SubjectIssuer.GOOGLE + ":" + subject)))
                .randomCorrelationId();
        return headersCustomizer.apply(builder).build();
    }

}
