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

import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.ActorSystem;
import org.apache.pekko.testkit.javadsl.TestKit;
import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.auth.AuthorizationSubject;
import org.eclipse.ditto.base.model.auth.DittoAuthorizationContextType;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.signals.commands.CommandResponse;
import org.eclipse.ditto.internal.utils.config.DefaultScopedConfig;
import org.eclipse.ditto.json.JsonArray;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.enforcement.config.DefaultEnforcementConfig;
import org.eclipse.ditto.policies.model.PoliciesModelFactory;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingsModelFactory;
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
import org.eclipse.ditto.things.model.signals.commands.exceptions.PolicyIdNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingDefinitionNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveAttributeResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveAttributesResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeatureDefinitionResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeatureDesiredPropertiesResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeatureDesiredPropertyResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeaturePropertiesResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeaturePropertyResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeatureResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeaturesResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrievePolicyIdResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveThingDefinitionResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveThingResponse;
import org.eclipse.ditto.things.model.signals.commands.query.ThingQueryCommandResponse;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.typesafe.config.ConfigFactory;

/**
 * Tests that responses to retrieve commands only contain what the requester may read, if the requester may read the
 * retrieved part of a thing only partially: values which are not JSON objects are only returned if they would be part
 * of the view of their parent, and fields of a part of a thing are not kept because they have the name of an
 * allowlisted field of the thing (e.g. {@code thingId}).
 */
public final class ThingCommandEnforcementPartialReadResponseTest {

    private static final String SUBJECT = "google:subject";
    private static final JsonPointer CONFIG = JsonPointer.of("config");
    private static final JsonValue SECRET = JsonValue.of("top-secret");
    private static final JsonPointer USERS = JsonPointer.of("users");
    private static final JsonArray USERS_VALUE = JsonArray.newBuilder()
            .add(JsonObject.newBuilder().set("name", "alice").set("password", "p1").build())
            .add(JsonObject.newBuilder().set("name", "bob").set("password", "p2").build())
            .build();
    private static final JsonArray USERS_NAMES_ONLY = JsonArray.newBuilder()
            .add(JsonObject.newBuilder().set("name", "alice").build())
            .add(JsonObject.newBuilder().set("name", "bob").build())
            .build();

    private ActorSystem system;

    @Before
    public void setUp() {
        system = ActorSystem.create("ThingCommandEnforcementPartialReadResponseTest", ConfigFactory.load("test"));
    }

    @After
    public void tearDown() {
        TestKit.shutdownActorSystem(system);
    }

    @Test
    public void stringValueWithReadGrantedOnlyBelowItIsRejected() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/thingId": {"grant": ["READ"], "revoke": []},
                "thing:/attributes/config/pin": {"grant": ["READ"], "revoke": []}""");

        final Throwable error = filterError(policyEnforcer,
                RetrieveAttributeResponse.of(THING_ID, CONFIG, SECRET, headers()));

        assertThat(error).isInstanceOf(AttributeNotAccessibleException.class);
        assertThat(error.getMessage()).contains("/config").doesNotContain("top-secret");
    }

    @Test
    public void arrayValueWithReadGrantedOnlyOnAnElementIsRejected() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/thingId": {"grant": ["READ"], "revoke": []},
                "thing:/attributes/tags/0": {"grant": ["READ"], "revoke": []}""");

        final Throwable error = filterError(policyEnforcer, RetrieveAttributeResponse.of(THING_ID,
                JsonPointer.of("tags"), JsonArray.newBuilder().add("vip", "payment-overdue").build(), headers()));

        assertThat(error).isInstanceOf(AttributeNotAccessibleException.class);
    }

    @Test
    public void nullValueIsHandledAsInTheViewOfTheThing() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/attributes/config/pin": {"grant": ["READ"], "revoke": []}""");
        final Thing thing = ThingsModelFactory.newThingBuilder()
                .setId(THING_ID)
                .setAttribute(CONFIG, JsonValue.nullLiteral())
                .build();

        final JsonObject thingView = filter(policyEnforcer, RetrieveThingResponse.of(THING_ID, thing, null, null,
                headers())).getEntity().asObject();
        final Throwable error = filterError(policyEnforcer,
                RetrieveAttributeResponse.of(THING_ID, CONFIG, JsonValue.nullLiteral(), headers()));

        assertThat(thingView.getValue("attributes/config")).isEmpty();
        assertThat(error).isInstanceOf(AttributeNotAccessibleException.class);
    }

    @Test
    public void featurePropertyAndDesiredPropertyWithReadGrantedOnlyBelowThemAreRejected() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/features/meter/properties/reading/unit": {"grant": ["READ"], "revoke": []},
                "thing:/features/meter/desiredProperties/reading/unit": {"grant": ["READ"], "revoke": []}""");
        final JsonPointer reading = JsonPointer.of("reading");

        assertThat(filterError(policyEnforcer, RetrieveFeaturePropertyResponse.of(THING_ID, "meter", reading,
                JsonValue.of(4711), headers()))).isInstanceOf(FeaturePropertyNotAccessibleException.class);
        assertThat(filterError(policyEnforcer, RetrieveFeatureDesiredPropertyResponse.of(THING_ID, "meter", reading,
                JsonValue.of(4711), headers()))).isInstanceOf(FeatureDesiredPropertyNotAccessibleException.class);
    }

    @Test
    public void definitionsAndPolicyIdWithReadGrantedOnlyBelowThemAreRejected() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/definition/x": {"grant": ["READ"], "revoke": []},
                "thing:/policyId/x": {"grant": ["READ"], "revoke": []},
                "thing:/features/meter/definition/0": {"grant": ["READ"], "revoke": []}""");

        assertThat(filterError(policyEnforcer, RetrieveThingDefinitionResponse.of(THING_ID,
                ThingsModelFactory.newDefinition("org.eclipse.ditto:secret:1.0.0"), headers())))
                .isInstanceOf(ThingDefinitionNotAccessibleException.class);
        assertThat(filterError(policyEnforcer, RetrievePolicyIdResponse.of(THING_ID,
                PolicyId.of("secret:policy"), headers())))
                .isInstanceOf(PolicyIdNotAccessibleException.class);
        assertThat(filterError(policyEnforcer, RetrieveFeatureDefinitionResponse.of(THING_ID, "meter",
                JsonArray.newBuilder().add("org.eclipse.ditto:secret:1.0.0").build(), headers())))
                .isInstanceOf(FeatureDefinitionNotAccessibleException.class);
    }

    @Test
    public void arrayOfObjectsWithReadRevokedOnAFieldOfItsElementsIsFilteredAsInTheViewOfTheThing() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/": {"grant": ["READ"], "revoke": []},
                "thing:/attributes/users/password": {"grant": [], "revoke": ["READ"]}""");
        final Thing thing = ThingsModelFactory.newThingBuilder().setId(THING_ID).setAttribute(USERS, USERS_VALUE)
                .build();

        final JsonValue attributeView = filter(policyEnforcer,
                RetrieveAttributeResponse.of(THING_ID, USERS, USERS_VALUE, headers())).getEntity();
        final JsonObject thingView = filter(policyEnforcer, RetrieveThingResponse.of(THING_ID, thing, null, null,
                headers())).getEntity().asObject();

        assertThat(attributeView).isEqualTo(USERS_NAMES_ONLY);
        assertThat(thingView.getValue(JsonPointer.of("attributes").append(USERS))).contains(attributeView);
    }

    @Test
    public void arrayOfObjectsWithReadGrantedOnlyOnAFieldOfItsElementsIsFiltered() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/attributes/users/name": {"grant": ["READ"], "revoke": []}""");

        assertThat(filter(policyEnforcer, RetrieveAttributeResponse.of(THING_ID, USERS, USERS_VALUE, headers()))
                .getEntity()).isEqualTo(USERS_NAMES_ONLY);
    }

    @Test
    public void featurePropertyArrayOfObjectsWithReadRevokedOnAFieldOfItsElementsIsFiltered() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/features/f": {"grant": ["READ"], "revoke": []},
                "thing:/features/f/properties/users/password": {"grant": [], "revoke": ["READ"]},
                "thing:/features/f/desiredProperties/users/password": {"grant": [], "revoke": ["READ"]}""");

        assertThat(filter(policyEnforcer, RetrieveFeaturePropertyResponse.of(THING_ID, "f", USERS, USERS_VALUE,
                headers())).getEntity()).isEqualTo(USERS_NAMES_ONLY);
        assertThat(filter(policyEnforcer, RetrieveFeatureDesiredPropertyResponse.of(THING_ID, "f", USERS,
                USERS_VALUE, headers())).getEntity()).isEqualTo(USERS_NAMES_ONLY);
    }

    @Test
    public void arrayOfObjectsWithoutAnyReadableFieldIsRejected() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/attributes/users/other": {"grant": ["READ"], "revoke": []}""");

        assertThat(filterError(policyEnforcer, RetrieveAttributeResponse.of(THING_ID, USERS, USERS_VALUE,
                headers()))).isInstanceOf(AttributeNotAccessibleException.class);
    }

    @Test
    public void nullObjectsWithReadGrantedOnlyBelowThemAreRejectedWithTheirSpecificError() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/attributes/x": {"grant": ["READ"], "revoke": []},
                "thing:/features/f/properties/x": {"grant": ["READ"], "revoke": []},
                "thing:/features/f/desiredProperties/x": {"grant": ["READ"], "revoke": []}""");
        final JsonObject nullObject = JsonFactory.nullObject();

        assertThat(filterError(policyEnforcer, RetrieveAttributesResponse.of(THING_ID, nullObject, headers())))
                .isInstanceOf(AttributesNotAccessibleException.class);
        assertThat(filterError(policyEnforcer, RetrieveFeaturesResponse.of(THING_ID, nullObject, headers())))
                .isInstanceOf(FeaturesNotAccessibleException.class);
        assertThat(filterError(policyEnforcer, RetrieveFeatureResponse.of(THING_ID, "f", nullObject, headers())))
                .isInstanceOf(FeatureNotAccessibleException.class);
        assertThat(filterError(policyEnforcer, RetrieveFeaturePropertiesResponse.of(THING_ID, "f", nullObject,
                headers()))).isInstanceOf(FeaturePropertiesNotAccessibleException.class);
        assertThat(filterError(policyEnforcer, RetrieveFeatureDesiredPropertiesResponse.of(THING_ID, "f",
                nullObject, headers()))).isInstanceOf(FeatureDesiredPropertiesNotAccessibleException.class);
    }

    @Test
    public void objectAtPathWithoutOwnPolicyEntryIsFilteredAsInTheViewOfTheThing() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/": {"grant": ["READ"], "revoke": []},
                "thing:/features/f/properties/secret": {"grant": [], "revoke": ["READ"]}""");
        final JsonObject config = JsonObject.newBuilder().set("secret", 1).set("mode", "a").build();
        final Thing thing = ThingsModelFactory.newThingBuilder()
                .setId(THING_ID)
                .setFeatureProperty("f", CONFIG, config)
                .setFeatureProperty("f", JsonPointer.of("secret"), JsonValue.of(2))
                .build();

        final JsonValue propertyView = filter(policyEnforcer, RetrieveFeaturePropertyResponse.of(THING_ID, "f",
                CONFIG, config, headers())).getEntity();
        final JsonObject thingView = filter(policyEnforcer, RetrieveThingResponse.of(THING_ID, thing, null, null,
                headers())).getEntity().asObject();

        assertThat(propertyView).isEqualTo(config);
        assertThat(thingView.getValue("features/f/properties/config")).contains(config);
        assertThat(thingView.getValue("features/f/properties/secret")).isEmpty();
    }

    @Test
    public void valueWithReadGrantedOnItIsReturned() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/attributes/config": {"grant": ["READ"], "revoke": []}""");

        assertThat(filter(policyEnforcer, RetrieveAttributeResponse.of(THING_ID, CONFIG, SECRET, headers()))
                .getEntity()).isEqualTo(SECRET);
    }

    @Test
    public void readableNullValueIsReturned() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/attributes/config": {"grant": ["READ"], "revoke": []}""");

        assertThat(filter(policyEnforcer, RetrieveAttributeResponse.of(THING_ID, CONFIG, JsonValue.nullLiteral(),
                headers())).getEntity()).isEqualTo(JsonValue.nullLiteral());
    }

    @Test
    public void valueWithReadGrantedOnAncestorAndRevokedBelowItIsReturnedAsInTheViewOfTheThing() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/": {"grant": ["READ"], "revoke": []},
                "thing:/attributes/config/pin": {"grant": [], "revoke": ["READ"]}""");
        final Thing thing = ThingsModelFactory.newThingBuilder().setId(THING_ID).setAttribute(CONFIG, SECRET).build();

        assertThat(filter(policyEnforcer, RetrieveAttributeResponse.of(THING_ID, CONFIG, SECRET, headers()))
                .getEntity()).isEqualTo(SECRET);
        assertThat(filter(policyEnforcer, RetrieveThingResponse.of(THING_ID, thing, null, null, headers()))
                .getEntity().asObject().getValue("attributes/config")).contains(SECRET);
    }

    @Test
    public void valueWithReadRevokedOnItIsRejected() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/": {"grant": ["READ"], "revoke": []},
                "thing:/attributes/config": {"grant": [], "revoke": ["READ"]}""");

        assertThat(filterError(policyEnforcer, RetrieveAttributeResponse.of(THING_ID, CONFIG, SECRET, headers())))
                .isInstanceOf(AttributeNotAccessibleException.class);
    }

    @Test
    public void liveResponseWithValueReadGrantedOnlyBelowItIsRejected() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/attributes/config/pin": {"grant": ["READ"], "revoke": []}""");
        final RetrieveAttributeResponse liveResponse = RetrieveAttributeResponse.of(THING_ID, CONFIG, SECRET,
                headers().toBuilder().channel("live").build());

        final Throwable error = catchThrowable(() -> new LiveSignalEnforcement(false)
                .filterResponse(liveResponse, policyEnforcer).toCompletableFuture().join());

        assertThat(unwrap(error)).isInstanceOf(AttributeNotAccessibleException.class);
    }

    @Test
    public void liveResponseWithReadableValueIsReturned() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/attributes/config": {"grant": ["READ"], "revoke": []}""");
        final RetrieveAttributeResponse liveResponse = RetrieveAttributeResponse.of(THING_ID, CONFIG, SECRET,
                headers().toBuilder().channel("live").build());

        final CommandResponse<?> filtered = new LiveSignalEnforcement(false)
                .filterResponse(liveResponse, policyEnforcer).toCompletableFuture().join();

        assertThat(((RetrieveAttributeResponse) filtered).getAttributeValue()).isEqualTo(SECRET);
    }

    @Test
    public void liveResponseWithArrayOfObjectsIsFiltered() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/": {"grant": ["READ"], "revoke": []},
                "thing:/attributes/users/password": {"grant": [], "revoke": ["READ"]}""");
        final RetrieveAttributeResponse liveResponse = RetrieveAttributeResponse.of(THING_ID, USERS, USERS_VALUE,
                headers().toBuilder().channel("live").build());

        final CommandResponse<?> filtered = new LiveSignalEnforcement(false)
                .filterResponse(liveResponse, policyEnforcer).toCompletableFuture().join();

        assertThat(((RetrieveAttributeResponse) filtered).getAttributeValue()).isEqualTo(USERS_NAMES_ONLY);
    }

    @Test
    public void fieldsNamedLikeAllowlistedThingFieldsArePartOfThePartialViewOnlyIfReadable() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/features/f/properties/public": {"grant": ["READ"], "revoke": []}""");
        final JsonObject properties = JsonObject.newBuilder()
                .set("public", 1)
                .set("thingId", "secret-1")
                .set("_revision", "secret-2")
                .set("_modified", "secret-3")
                .set("_created", "secret-4")
                .set("_namespace", "secret-5")
                .build();
        final JsonObject attributes = JsonObject.newBuilder().set("thingId", "secret-6").build();

        assertThat(filter(policyEnforcer, RetrieveFeaturePropertiesResponse.of(THING_ID, "f", properties,
                headers())).getEntity()).isEqualTo(JsonObject.newBuilder().set("public", 1).build());
        assertThat(filter(policyEnforcer, RetrieveAttributesResponse.of(THING_ID, attributes, headers()))
                .getEntity()).isEqualTo(JsonObject.empty());
    }

    @Test
    public void allowlistedFieldsOfTheThingAreKeptForPartialReader() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/features/f/properties/public": {"grant": ["READ"], "revoke": []}""");
        final Thing thing = ThingsModelFactory.newThingBuilder()
                .setId(THING_ID)
                .setRevision(3L)
                .setAttribute(CONFIG, SECRET)
                .setFeatureProperty("f", JsonPointer.of("public"), JsonValue.of(1))
                .build();

        final JsonObject view = filter(policyEnforcer, RetrieveThingResponse.of(THING_ID,
                thing.toJson(org.eclipse.ditto.base.model.json.FieldType.all()), headers())).getEntity().asObject();

        assertThat(view.getValue("thingId")).contains(JsonValue.of(THING_ID.toString()));
        assertThat(view.getValue("_revision")).contains(JsonValue.of(3L));
        assertThat(view.getValue("features/f/properties/public")).contains(JsonValue.of(1));
        assertThat(view.contains("attributes")).isFalse();
    }

    private ThingCommandEnforcement enforcement() {
        return new ThingCommandEnforcement(system, ActorRef.noSender(),
                DefaultEnforcementConfig.of(DefaultScopedConfig.dittoScoped(system.settings().config())),
                false, true);
    }

    @Test
    public void nullFeatureDefinitionIsReturnedAsNullToReader() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/": {"grant": ["READ"], "revoke": []}""");

        final ThingQueryCommandResponse<?> filtered = filter(policyEnforcer, RetrieveFeatureDefinitionResponse.of(
                THING_ID, "f", ThingsModelFactory.nullFeatureDefinition(), headers()));

        final JsonValue entity = filtered.getEntity(filtered.getImplementedSchemaVersion());
        assertThat(entity.isNull()).isTrue();
        assertThat(entity.isArray()).isTrue();
        assertThat(entity.toString()).isEqualTo("null");
    }

    @Test
    public void nullValuesAreReturnedUnchangedToReader() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/attributes": {"grant": ["READ"], "revoke": []}""");

        for (final JsonValue nullValue : new JsonValue[]{JsonFactory.nullArray(), JsonFactory.nullObject(),
                JsonFactory.nullLiteral()}) {
            final RetrieveAttributeResponse filtered = (RetrieveAttributeResponse) filter(policyEnforcer,
                    RetrieveAttributeResponse.of(THING_ID, CONFIG, nullValue, headers()));

            assertThat(filtered.getAttributeValue()).as(nullValue.getClass().getSimpleName()).isSameAs(nullValue);
        }
    }

    @Test
    public void nullValuesAreNotAccessibleIfRevoked() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/": {"grant": ["READ"], "revoke": []},
                "thing:/attributes/config": {"grant": [], "revoke": ["READ"]}""");

        for (final JsonValue nullValue : new JsonValue[]{JsonFactory.nullArray(), JsonFactory.nullObject(),
                JsonFactory.nullLiteral()}) {
            assertThat(filterError(policyEnforcer, RetrieveAttributeResponse.of(THING_ID, CONFIG, nullValue, headers())))
                    .as(nullValue.getClass().getSimpleName())
                    .isInstanceOf(AttributeNotAccessibleException.class);
        }
    }

    @Test
    public void nullValuesAreNotAccessibleWithReadOnlyBelowThem() {
        final PolicyEnforcer policyEnforcer = policy("""
                "thing:/attributes/config/x": {"grant": ["READ"], "revoke": []}""");

        for (final JsonValue nullValue : new JsonValue[]{JsonFactory.nullArray(), JsonFactory.nullObject(),
                JsonFactory.nullLiteral()}) {
            assertThat(filterError(policyEnforcer, RetrieveAttributeResponse.of(THING_ID, CONFIG, nullValue, headers())))
                    .as(nullValue.getClass().getSimpleName())
                    .isInstanceOf(AttributeNotAccessibleException.class);
        }
    }

    private ThingQueryCommandResponse<?> filter(final PolicyEnforcer policyEnforcer,
            final ThingCommandResponse<?> response) {

        return (ThingQueryCommandResponse<?>) enforcement().filterResponse(response, policyEnforcer)
                .toCompletableFuture()
                .join();
    }

    private Throwable filterError(final PolicyEnforcer policyEnforcer, final ThingCommandResponse<?> response) {
        return unwrap(catchThrowable(() -> filter(policyEnforcer, response)));
    }

    private static Throwable unwrap(final Throwable error) {
        return error instanceof CompletionException ? error.getCause() : error;
    }

    private static PolicyEnforcer policy(final String resources) {
        return PolicyEnforcer.of(PoliciesModelFactory.newPolicy("""
                {"policyId": "policy:id", "revision": 1, "entries": {"E": {
                  "subjects": {"%s": {"type": "test"}},
                  "resources": {%s}}}}""".formatted(SUBJECT, resources)));
    }

    private static DittoHeaders headers() {
        return DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationContext.newInstance(DittoAuthorizationContextType.UNSPECIFIED,
                        AuthorizationSubject.newInstance(SUBJECT)))
                .randomCorrelationId()
                .build();
    }

}
