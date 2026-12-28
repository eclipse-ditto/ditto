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
package org.eclipse.ditto.wot.api.validator;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URL;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;

import javax.annotation.Nullable;

import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.things.model.Feature;
import org.eclipse.ditto.things.model.FeatureDefinition;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingDefinition;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.things.model.ThingsModelFactory;
import org.eclipse.ditto.wot.api.config.DefaultTmValidationConfig;
import org.eclipse.ditto.wot.api.resolver.WotThingModelResolver;
import org.eclipse.ditto.wot.model.ThingModel;
import org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException;
import org.junit.Test;
import org.mockito.Mockito;

import com.typesafe.config.ConfigFactory;

/**
 * Tests the configuration based checks of {@link DefaultWotThingModelValidator} for deleting and changing the
 * definition of a Thing or a Feature.
 */
public final class DefaultWotThingModelValidatorDefinitionTest {

    private static final ThingDefinition V1 =
            ThingsModelFactory.newDefinition("https://models.example.org/lamp-1.0.0.tm.jsonld");
    private static final ThingDefinition V2 =
            ThingsModelFactory.newDefinition("https://models.example.org/lamp-2.0.0.tm.jsonld");
    private static final ThingDefinition NON_URL_V1 = ThingsModelFactory.newDefinition("org.example:lamp:1.0.0");
    private static final ThingDefinition NON_URL_V2 = ThingsModelFactory.newDefinition("org.example:lamp:2.0.0");
    private static final FeatureDefinition FEATURE_V1 =
            FeatureDefinition.fromIdentifier("https://models.example.org/switch-1.0.0.tm.jsonld");
    private static final FeatureDefinition NON_URL_FEATURE_V1 =
            FeatureDefinition.fromIdentifier("org.example:switch:1.0.0");
    private static final DittoHeaders HEADERS = DittoHeaders.empty();
    private static final ThingModel MODEL_REQUIRING_ON = ThingModel.fromJson(JsonFactory.newObject(
            "{\"@context\":\"https://www.w3.org/2022/wot/td/v1.1\",\"@type\":\"tm:ThingModel\"," +
                    "\"title\":\"lamp\",\"properties\":{\"on\":{\"type\":\"boolean\"}}}"));
    private static final WotThingModelResolver RESOLVER = Mockito.mock(WotThingModelResolver.class);

    static {
        Mockito.when(RESOLVER.resolveThingModel(Mockito.any(URL.class), Mockito.any()))
                .thenReturn(CompletableFuture.completedFuture(MODEL_REQUIRING_ON));
        Mockito.when(RESOLVER.resolveThingModelSubmodels(Mockito.any(), Mockito.any()))
                .thenReturn(CompletableFuture.completedFuture(Collections.emptyMap()));
    }

    @Test
    public void deletingAModelDefinitionIsRejectedWhenForbidden() {
        final WotThingModelValidator underTest = validator("thing.forbid.thing-description-deletion = true");

        assertRejected(underTest.validateThingDefinitionDeletion(V1, HEADERS));
    }

    @Test
    public void deletingAModelDefinitionIsAllowedWhenNotForbidden() {
        final WotThingModelValidator underTest = validator("thing.forbid.thing-description-deletion = false");

        assertAccepted(underTest.validateThingDefinitionDeletion(V1, HEADERS));
    }

    @Test
    public void deletingANonModelDefinitionIsAllowed() {
        final WotThingModelValidator underTest = validator("thing.forbid.thing-description-deletion = true");

        assertAccepted(underTest.validateThingDefinitionDeletion(NON_URL_V1, HEADERS));
    }

    @Test
    public void forbiddenDeletionOnlyLogsInLogWarningMode() {
        final WotThingModelValidator underTest = validator("thing.forbid.thing-description-deletion = true\n" +
                "log-warning-instead-of-failing-api-calls = true");

        assertAccepted(underTest.validateThingDefinitionDeletion(V1, HEADERS));
    }

    @Test
    public void changingTheDefinitionIsAllowedByDefault() {
        final WotThingModelValidator underTest = validator("");

        assertAccepted(underTest.validateThingDefinitionChange(V1, V2, HEADERS));
    }

    @Test
    public void changingTheDefinitionIsRejectedWhenForbidden() {
        final WotThingModelValidator underTest = validator(forbidChange(true));

        assertRejected(underTest.validateThingDefinitionChange(V1, V2, HEADERS));
    }

    @Test
    public void settingADefinitionOnAThingWithoutOneIsRejectedWhenForbidden() {
        final WotThingModelValidator underTest = validator(forbidChange(true));

        assertRejected(underTest.validateThingDefinitionChange(null, V2, HEADERS));
    }

    @Test
    public void keepingTheDefinitionIsAllowedWhenChangesAreForbidden() {
        final WotThingModelValidator underTest = validator(forbidChange(true));

        assertAccepted(underTest.validateThingDefinitionChange(V1, V1, HEADERS));
    }

    @Test
    public void removingTheDefinitionIsLeftToTheDeletionCheck() {
        final WotThingModelValidator underTest = validator(forbidChange(true) + "\n" +
                "thing.forbid.thing-description-deletion = false");

        assertAccepted(underTest.validateThingDefinitionChange(V1, null, HEADERS));
        assertAccepted(underTest.validateThingDefinitionChange(V1, ThingsModelFactory.nullDefinition(), HEADERS));
        assertAccepted(underTest.validateThingDefinitionChange(V1, NON_URL_V1, HEADERS));
    }

    @Test
    public void changingBetweenNonModelDefinitionsIsAllowedWhenChangesAreForbidden() {
        final WotThingModelValidator underTest = validator(forbidChange(true));

        assertAccepted(underTest.validateThingDefinitionChange(NON_URL_V1, NON_URL_V2, HEADERS));
    }

    @Test
    public void forbiddenChangeOnlyLogsInLogWarningMode() {
        final WotThingModelValidator underTest = validator(forbidChange(true) + "\n" +
                "log-warning-instead-of-failing-api-calls = true");

        assertAccepted(underTest.validateThingDefinitionChange(V1, V2, HEADERS));
    }

    @Test
    public void changesCanBeForbiddenForMatchingDefinitionsViaDynamicConfiguration() {
        final WotThingModelValidator underTest = validator(forbidChange(false) + "\n" +
                "dynamic-configuration = [{\n" +
                "  validation-context.thing-definition-patterns =\n" +
                "    [\"^https://models\\\\.example\\\\.org/lamp-.*$\"]\n" +
                "  config-overrides." + forbidChange(true) + "\n" +
                "}]");

        assertRejected(underTest.validateThingDefinitionChange(V1, V2, HEADERS));
        assertAccepted(underTest.validateThingDefinitionChange(NON_URL_V1, V2, HEADERS));
    }

    @Test
    public void dynamicConfigurationIsMatchedAgainstTheNewDefinitionForAThingWithoutOne() {
        final WotThingModelValidator underTest = validator(forbidChange(false) + "\n" +
                "dynamic-configuration = [{\n" +
                "  validation-context.thing-definition-patterns =\n" +
                "    [\"^https://models\\\\.example\\\\.org/lamp-.*$\"]\n" +
                "  config-overrides." + forbidChange(true) + "\n" +
                "}]");

        assertRejected(underTest.validateThingDefinitionChange(null, V2, HEADERS));
        assertRejected(underTest.validateThingDefinitionChange(ThingsModelFactory.nullDefinition(), V2, HEADERS));
    }

    @Test
    public void dynamicConfigurationCanSwitchAForbiddenChangeToLogOnly() {
        final WotThingModelValidator underTest = validator(forbidChange(true) + "\n" +
                "dynamic-configuration = [{\n" +
                "  validation-context.ditto-headers-patterns = [{ ditto-originator = \"^pre:admin$\" }]\n" +
                "  config-overrides.log-warning-instead-of-failing-api-calls = true\n" +
                "}]");

        assertRejected(underTest.validateThingDefinitionChange(V1, V2, HEADERS));
        assertAccepted(underTest.validateThingDefinitionChange(V1, V2,
                DittoHeaders.newBuilder().putHeader("ditto-originator", "pre:admin").build()));
    }

    @Test
    public void definitionModificationValidatesTheWholeThingAgainstTheNewModel() {
        final WotThingModelValidator underTest = validator("");

        assertAccepted(underTest.validateThingDefinitionModification(V2, lamp(true).setDefinition(V2), HEADERS));
        assertRejected(underTest.validateThingDefinitionModification(V2, lamp(null).setDefinition(V2), HEADERS));
    }

    @Test
    public void definitionModificationIsNotValidatedWhenNotEnforced() {
        final WotThingModelValidator underTest =
                validator("thing.enforce.thing-description-modification = false");

        assertAccepted(underTest.validateThingDefinitionModification(V2, lamp(null).setDefinition(V2), HEADERS));
    }

    @Test
    public void thingWithChangedDefinitionIsValidatedEvenWhenDefinitionModificationIsNotEnforced() {
        final WotThingModelValidator underTest =
                validator("thing.enforce.thing-description-modification = false");

        assertAccepted(underTest.validateThingWithChangedDefinition(V2, lamp(true).setDefinition(V2), HEADERS));
        assertRejected(underTest.validateThingWithChangedDefinition(V2, lamp(null).setDefinition(V2), HEADERS));
    }

    @Test
    public void invalidThingWithChangedDefinitionOnlyLogsInLogWarningMode() {
        final WotThingModelValidator underTest = validator("log-warning-instead-of-failing-api-calls = true");

        assertAccepted(underTest.validateThingWithChangedDefinition(V2, lamp(null).setDefinition(V2), HEADERS));
    }

    @Test
    public void thingWithChangedDefinitionIsNotValidatedWhenDisabledViaDynamicConfiguration() {
        final WotThingModelValidator underTest = validator("dynamic-configuration = [{\n" +
                "  validation-context.ditto-headers-patterns = [{ ditto-originator = \"^pre:admin$\" }]\n" +
                "  config-overrides.enabled = false\n" +
                "}]");
        final Thing invalid = lamp(null).setDefinition(V2);

        assertRejected(underTest.validateThingWithChangedDefinition(V2, invalid, HEADERS));
        assertAccepted(underTest.validateThingWithChangedDefinition(V2, invalid,
                DittoHeaders.newBuilder().putHeader("ditto-originator", "pre:admin").build()));
    }

    @Test
    public void deletingAFeatureModelDefinitionIsRejectedWhenForbidden() {
        final WotThingModelValidator underTest = validator("feature.forbid.feature-description-deletion = true");

        assertRejected(underTest.validateFeatureDefinitionDeletion(null, FEATURE_V1, "switch", HEADERS));
    }

    @Test
    public void forbiddenFeatureDefinitionDeletionOnlyLogsInLogWarningMode() {
        final WotThingModelValidator underTest = validator("feature.forbid.feature-description-deletion = true\n" +
                "log-warning-instead-of-failing-api-calls = true");

        assertAccepted(underTest.validateFeatureDefinitionDeletion(null, FEATURE_V1, "switch", HEADERS));
    }

    @Test
    public void modifyingAFeatureWithoutItsModelDefinitionIsRejectedWhenForbidden() {
        final WotThingModelValidator underTest = validator("feature.forbid.feature-description-deletion = true");

        assertRejected(underTest.validateFeature(null, FEATURE_V1, Feature.newBuilder().withId("switch").build(),
                JsonPointer.empty(), HEADERS));
        assertRejected(underTest.validateFeature(null, FEATURE_V1, Feature.newBuilder()
                .definition(NON_URL_FEATURE_V1).withId("switch").build(), JsonPointer.empty(), HEADERS));
        assertRejected(underTest.validateFeature(null, FEATURE_V1, Feature.newBuilder()
                .definition(ThingsModelFactory.nullFeatureDefinition()).withId("switch").build(),
                JsonPointer.empty(), HEADERS));
    }

    @Test
    public void modifyingAFeatureWithoutItsModelDefinitionOnAThingWithAModelIsRejectedWhenForbidden() {
        final Feature withoutDefinition = Feature.newBuilder().withId("switch").build();

        assertThat(validator("feature.forbid.feature-description-deletion = true")
                .validateFeature(V1, FEATURE_V1, withoutDefinition, JsonPointer.empty(), HEADERS)
                .toCompletableFuture())
                .failsWithin(5, TimeUnit.SECONDS)
                .withThrowableOfType(ExecutionException.class)
                .havingCause()
                .isInstanceOf(WotThingModelPayloadValidationException.class)
                .satisfies(e -> assertThat(((WotThingModelPayloadValidationException) e).getDescription())
                        .contains("Deleting the Feature <switch>'s <definition> is not allowed"));
    }

    @Test
    public void modifyingAFeatureKeepingItsModelDefinitionIsAllowedWhenDeletionIsForbidden() {
        final WotThingModelValidator underTest = validator("feature.forbid.feature-description-deletion = true");

        assertAccepted(underTest.validateFeature(null, FEATURE_V1, Feature.newBuilder()
                .properties(JsonFactory.newObjectBuilder().set("on", true).build())
                .definition(FEATURE_V1).withId("switch").build(), JsonPointer.empty(), HEADERS));
        assertAccepted(underTest.validateFeature(null, NON_URL_FEATURE_V1,
                Feature.newBuilder().withId("switch").build(), JsonPointer.empty(), HEADERS));
    }

    private static Thing lamp(@Nullable final Boolean on) {
        final Thing thing = Thing.newBuilder().setId(ThingId.of("org.example:lamp")).build();
        return on == null ? thing.setAttribute(JsonPointer.of("brightness"), JsonFactory.newValue(1)) :
                thing.setAttribute(JsonPointer.of("on"), JsonFactory.newValue(on));
    }

    private static String forbidChange(final boolean forbid) {
        return "thing.forbid.thing-definition-change-outside-migration = " + forbid;
    }

    private static WotThingModelValidator validator(final String tmValidationConfig) {
        final DefaultTmValidationConfig config = DefaultTmValidationConfig.of(ConfigFactory.parseString(
                "tm-model-validation {\n" +
                        "enabled = true\n" +
                        "json-schema-cache-enabled = false\n" +
                        "dynamic-configuration = []\n" +
                        tmValidationConfig + "\n" +
                        "}"));
        return new DefaultWotThingModelValidator(RESOLVER, ForkJoinPool.commonPool(), config);
    }

    private static void assertAccepted(final CompletionStage<Void> stage) {
        assertThat(stage.toCompletableFuture()).succeedsWithin(5, TimeUnit.SECONDS);
    }

    private static void assertRejected(final CompletionStage<Void> stage) {
        assertThat(stage.toCompletableFuture())
                .failsWithin(5, TimeUnit.SECONDS)
                .withThrowableOfType(ExecutionException.class)
                .withCauseInstanceOf(WotThingModelPayloadValidationException.class);
    }

}
