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
package org.eclipse.ditto.things.service.persistence.actors.strategies.commands;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import javax.annotation.Nullable;

import org.apache.pekko.actor.ActorSystem;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.things.model.Feature;
import org.eclipse.ditto.things.model.FeatureDefinition;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingDefinition;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.things.model.ThingsModelFactory;
import org.eclipse.ditto.things.model.signals.commands.modify.CreateThing;
import org.eclipse.ditto.things.model.signals.commands.modify.DeleteFeatureDefinition;
import org.eclipse.ditto.things.model.signals.commands.modify.MergeThing;
import org.eclipse.ditto.things.model.signals.commands.modify.MigrateThingDefinition;
import org.eclipse.ditto.things.model.signals.commands.modify.ModifyFeature;
import org.eclipse.ditto.things.model.signals.commands.modify.ModifyFeatureDefinition;
import org.eclipse.ditto.things.model.signals.commands.modify.ModifyFeatures;
import org.eclipse.ditto.things.model.signals.commands.modify.ModifyThing;
import org.eclipse.ditto.things.model.signals.commands.modify.ModifyThingDefinition;
import org.eclipse.ditto.wot.api.validator.WotThingModelValidator;
import org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

import com.typesafe.config.ConfigFactory;

/**
 * Tests which WoT validations the modify strategies run when the definition of the Thing or of one of its Features is
 * kept, changed or removed.
 */
public final class ThingDefinitionChangeWotValidationTest {

    private static final ThingId THING_ID = ThingId.of("org.eclipse.ditto:definition-change");
    private static final ThingDefinition V1 =
            ThingsModelFactory.newDefinition("https://models.example.org/lamp-1.0.0.tm.jsonld");
    private static final String V2_URL = "https://models.example.org/lamp-2.0.0.tm.jsonld";
    private static final ThingDefinition V2 = ThingsModelFactory.newDefinition(V2_URL);
    private static final ThingDefinition NON_MODEL = ThingsModelFactory.newDefinition("org.example:lamp:1.0.0");
    private static final String FEATURE_ID = "switch";
    private static final FeatureDefinition FEATURE_MODEL =
            FeatureDefinition.fromIdentifier("https://models.example.org/switch-1.0.0.tm.jsonld");
    private static final FeatureDefinition FEATURE_NON_MODEL =
            FeatureDefinition.fromIdentifier("org.example:switch:1.0.0");
    private static final DittoHeaders HEADERS = DittoHeaders.empty();

    private ActorSystem actorSystem;
    private WotThingModelValidator validator;

    @Before
    public void setUp() {
        actorSystem = ActorSystem.create("ThingDefinitionChangeWotValidationTest", ConfigFactory.load("test"));
        validator = Mockito.mock(WotThingModelValidator.class);
        when(validator.validateThing(any(), any(), any(), any())).thenReturn(success());
        when(validator.validateThing(any(), any(), any())).thenReturn(success());
        when(validator.validateMergeThing(any(), any(), any(), any(), any())).thenReturn(success());
        when(validator.validateThingDefinitionModification(any(), any(), any())).thenReturn(success());
        when(validator.validateThingWithChangedDefinition(any(), any(), any())).thenReturn(success());
        when(validator.validateThingDefinitionDeletion(any(), any())).thenReturn(success());
        when(validator.validateThingDefinitionChange(any(), any(), any())).thenReturn(success());
        when(validator.validateFeatures(any(), any(), any(), any())).thenReturn(success());
        when(validator.validateFeatureDefinitionModification(any(), any(), any(), any(), any())).thenReturn(success());
        when(validator.validateFeatureDefinitionDeletion(any(), any(), any(), any())).thenReturn(success());
        when(validator.validateFeature(any(), any(), any(), any(), any())).thenReturn(success());
    }

    @After
    public void tearDown() {
        actorSystem.terminate();
    }

    @Test
    public void mergeChangingTheDefinitionValidatesTheWholeThingAgainstTheNewDefinition() throws Exception {
        final MergeThingStrategy underTest = withMockedValidator(new MergeThingStrategy(actorSystem));
        final Thing previous = thing(V1);
        final Thing merged = thing(V2);

        final MergeThing command = mergeDefinition(V2);

        await(underTest.performWotValidation(command, previous, merged));

        verify(validator).validateThingDefinitionChange(V1, V2, HEADERS);
        verify(validator).validateThingDefinitionModification(V2, merged, HEADERS);
        verify(validator).validateMergeThing(eq(V2), eq(command), eq(merged), any(), eq(HEADERS));
    }

    @Test
    public void mergeKeepingTheDefinitionValidatesOnlyTheMergedParts() throws Exception {
        final MergeThingStrategy underTest = withMockedValidator(new MergeThingStrategy(actorSystem));
        final Thing previous = thing(V1);
        final Thing merged = thing(V1);
        final MergeThing command = MergeThing.of(THING_ID, JsonPointer.of("/attributes/on"),
                JsonFactory.newValue(true), HEADERS);

        await(underTest.performWotValidation(command, previous, merged));

        verify(validator).validateMergeThing(eq(V1), eq(command), eq(merged), any(), eq(HEADERS));
        verify(validator).validateThingDefinitionChange(V1, V1, HEADERS);
        verify(validator, never()).validateThingDefinitionModification(any(), any(), any());
    }

    @Test
    public void mergeRemovingTheDefinitionChecksTheDeletion() throws Exception {
        final MergeThingStrategy underTest = withMockedValidator(new MergeThingStrategy(actorSystem));
        final MergeThing command = MergeThing.of(THING_ID, JsonPointer.empty(),
                JsonFactory.newObject("{\"definition\":null}"), HEADERS);

        await(underTest.performWotValidation(command, thing(V1), thing(null)));

        verify(validator).validateThingDefinitionDeletion(V1, HEADERS);
        verify(validator, never()).validateThing(any(), any(), any(), any());
        verify(validator, never()).validateMergeThing(any(), any(), any(), any(), any());
    }

    @Test
    public void mergeReplacingTheModelDefinitionByANonModelOneChecksTheDeletion() throws Exception {
        final MergeThingStrategy underTest = withMockedValidator(new MergeThingStrategy(actorSystem));

        await(underTest.performWotValidation(mergeDefinition(NON_MODEL), thing(V1), thing(NON_MODEL)));

        verify(validator).validateThingDefinitionDeletion(V1, HEADERS);
        verify(validator, never()).validateThingDefinitionChange(any(), any(), any());
        verify(validator, never()).validateMergeThing(any(), any(), any(), any(), any());
    }

    @Test
    public void mergeChangingTheDefinitionIsRejectedWhenTheChangeIsForbidden() {
        final MergeThingStrategy underTest = withMockedValidator(new MergeThingStrategy(actorSystem));
        when(validator.validateThingDefinitionChange(V1, V2, HEADERS)).thenReturn(rejected());

        assertRejected(underTest.performWotValidation(mergeDefinition(V2), thing(V1), thing(V2)));
        verify(validator, never()).validateThingDefinitionModification(any(), any(), any());
        verify(validator, never()).validateMergeThing(any(), any(), any(), any(), any());
    }

    @Test
    public void putWithAnotherDefinitionValidatesAgainstTheNewDefinition() throws Exception {
        final ModifyThingStrategy underTest = withMockedValidator(new ModifyThingStrategy(actorSystem));
        final Thing newThing = thing(V2);

        await(underTest.performWotValidation(ModifyThing.of(THING_ID, newThing, null, HEADERS), thing(V1), null));

        verify(validator).validateThingDefinitionChange(V1, V2, HEADERS);
        verify(validator).validateThingWithChangedDefinition(V2, newThing, HEADERS);
        verify(validator, never()).validateThing(any(), any(), any(), any());
    }

    @Test
    public void putWithTheSameDefinitionValidatesAgainstIt() throws Exception {
        final ModifyThingStrategy underTest = withMockedValidator(new ModifyThingStrategy(actorSystem));
        final Thing newThing = thing(V1);

        await(underTest.performWotValidation(ModifyThing.of(THING_ID, newThing, null, HEADERS), thing(V1), null));

        verify(validator).validateThingDefinitionChange(V1, V1, HEADERS);
        verify(validator).validateThing(eq(V1), eq(newThing), any(), eq(HEADERS));
        verify(validator, never()).validateThingWithChangedDefinition(any(), any(), any());
    }

    @Test
    public void putWithoutDefinitionChecksTheDeletionInsteadOfValidatingAgainstTheOldDefinition() throws Exception {
        final ModifyThingStrategy underTest = withMockedValidator(new ModifyThingStrategy(actorSystem));

        await(underTest.performWotValidation(ModifyThing.of(THING_ID, thing(null), null, HEADERS), thing(V1),
                null));

        verify(validator).validateThingDefinitionDeletion(V1, HEADERS);
        verify(validator, never()).validateThing(any(), any(), any(), any());
    }

    @Test
    public void putWithANullDefinitionChecksTheDeletion() throws Exception {
        final ModifyThingStrategy underTest = withMockedValidator(new ModifyThingStrategy(actorSystem));
        final Thing newThing = thing(null).setDefinition(ThingsModelFactory.nullDefinition());

        await(underTest.performWotValidation(ModifyThing.of(THING_ID, newThing, null, HEADERS), thing(V1), null));

        verify(validator).validateThingDefinitionDeletion(V1, HEADERS);
        verify(validator, never()).validateThingDefinitionChange(any(), any(), any());
        verify(validator, never()).validateThing(any(), any(), any(), any());
    }

    @Test
    public void putWithANonModelDefinitionChecksTheDeletion() throws Exception {
        final ModifyThingStrategy underTest = withMockedValidator(new ModifyThingStrategy(actorSystem));

        await(underTest.performWotValidation(ModifyThing.of(THING_ID, thing(NON_MODEL), null, HEADERS), thing(V1),
                null));

        verify(validator).validateThingDefinitionDeletion(V1, HEADERS);
        verify(validator, never()).validateThing(any(), any(), any(), any());
    }

    @Test
    public void putWithAnotherDefinitionIsRejectedWhenTheChangeIsForbidden() {
        final ModifyThingStrategy underTest = withMockedValidator(new ModifyThingStrategy(actorSystem));
        when(validator.validateThingDefinitionChange(V1, V2, HEADERS)).thenReturn(rejected());

        assertRejected(underTest.performWotValidation(ModifyThing.of(THING_ID, thing(V2), null, HEADERS),
                thing(V1), null));
        verify(validator, never()).validateThing(any(), any(), any(), any());
        verify(validator, never()).validateThingWithChangedDefinition(any(), any(), any());
    }

    @Test
    public void putDefinitionChecksTheChangeBeforeValidatingTheThing() throws Exception {
        final ModifyThingDefinitionStrategy underTest =
                withMockedValidator(new ModifyThingDefinitionStrategy(actorSystem));
        final Thing previous = thing(V1);

        await(underTest.performWotValidation(ModifyThingDefinition.of(THING_ID, V2, HEADERS), previous, null));

        verify(validator).validateThingDefinitionChange(V1, V2, HEADERS);
        verify(validator).validateThingDefinitionModification(V2, previous.setDefinition(V2), HEADERS);
    }

    @Test
    public void putNullDefinitionChecksTheDeletion() throws Exception {
        final ModifyThingDefinitionStrategy underTest =
                withMockedValidator(new ModifyThingDefinitionStrategy(actorSystem));

        await(underTest.performWotValidation(
                ModifyThingDefinition.of(THING_ID, ThingsModelFactory.nullDefinition(), HEADERS), thing(V1), null));

        verify(validator).validateThingDefinitionDeletion(V1, HEADERS);
        verify(validator, never()).validateThingDefinitionModification(any(), any(), any());
    }

    @Test
    public void putDefinitionIsRejectedWhenTheChangeIsForbidden() {
        final ModifyThingDefinitionStrategy underTest =
                withMockedValidator(new ModifyThingDefinitionStrategy(actorSystem));
        when(validator.validateThingDefinitionChange(V1, V2, HEADERS)).thenReturn(rejected());

        assertRejected(underTest.performWotValidation(ModifyThingDefinition.of(THING_ID, V2, HEADERS), thing(V1),
                null));
        verify(validator, never()).validateThingDefinitionModification(any(), any(), any());
    }

    @Test
    public void putDefinitionOnAThingWithoutDefinitionChecksTheChange() throws Exception {
        final ModifyThingDefinitionStrategy underTest =
                withMockedValidator(new ModifyThingDefinitionStrategy(actorSystem));

        await(underTest.performWotValidation(ModifyThingDefinition.of(THING_ID, V2, HEADERS), thing(null), null));

        verify(validator).validateThingDefinitionChange(isNull(), eq(V2), eq(HEADERS));
        verify(validator).validateThingDefinitionModification(V2, thing(V2), HEADERS);
    }

    @Test
    public void createDoesNotCheckForADefinitionChange() throws Exception {
        final CreateThingStrategy underTest = withMockedValidator(new CreateThingStrategy(actorSystem));
        final Thing created = thing(V2);

        await(underTest.performWotValidation(CreateThing.of(created, null, HEADERS), null, created));

        verify(validator).validateThing(eq(created), any(), eq(HEADERS));
        verify(validator, never()).validateThingDefinitionChange(any(), any(), any());
    }

    @Test
    public void migrateDefinitionDoesNotCheckForADefinitionChange() throws Exception {
        final MigrateThingDefinitionStrategy underTest =
                withMockedValidator(new MigrateThingDefinitionStrategy(actorSystem));
        final Thing migrated = thing(V2);
        final MigrateThingDefinition command = MigrateThingDefinition.of(THING_ID, V2_URL,
                JsonObject.empty(), Collections.emptyMap(), true, HEADERS);

        await(underTest.performWotValidation(command, thing(V1), migrated));

        verify(validator).validateThingWithChangedDefinition(V2, migrated, HEADERS);
        verify(validator, never()).validateThing(any(), any(), any());
        verify(validator, never()).validateThingDefinitionChange(any(), any(), any());
    }

    @Test
    public void mergeRemovingAFeatureModelDefinitionChecksTheFeatureDefinitionDeletion() throws Exception {
        final MergeThingStrategy underTest = withMockedValidator(new MergeThingStrategy(actorSystem));
        final MergeThing command = MergeThing.of(THING_ID, JsonPointer.of("/features/switch/definition"),
                JsonFactory.nullLiteral(), HEADERS);

        await(underTest.performWotValidation(command, withSwitch(thing(V1), FEATURE_MODEL),
                withSwitch(thing(V1), null)));

        verify(validator).validateFeatureDefinitionDeletion(V1, FEATURE_MODEL, FEATURE_ID, HEADERS);
    }

    @Test
    public void mergeRemovingTheWholeFeatureDoesNotCheckAFeatureDefinitionDeletion() throws Exception {
        final MergeThingStrategy underTest = withMockedValidator(new MergeThingStrategy(actorSystem));
        final MergeThing command = MergeThing.of(THING_ID, JsonPointer.of("/features/switch"),
                JsonFactory.nullLiteral(), HEADERS);

        await(underTest.performWotValidation(command, withSwitch(thing(V1), FEATURE_MODEL), thing(V1)));

        verify(validator, never()).validateFeatureDefinitionDeletion(any(), any(), any(), any());
    }

    @Test
    public void putWithAFeatureWithoutItsModelDefinitionIsRejectedWhenTheDeletionIsForbidden() {
        final ModifyThingStrategy underTest = withMockedValidator(new ModifyThingStrategy(actorSystem));
        when(validator.validateFeatureDefinitionDeletion(V1, FEATURE_MODEL, FEATURE_ID, HEADERS))
                .thenReturn(rejected());
        final ModifyThing command = ModifyThing.of(THING_ID, withSwitch(thing(V1), null), null, HEADERS);

        assertRejected(underTest.performWotValidation(command, withSwitch(thing(V1), FEATURE_MODEL), null));
    }

    @Test
    public void putKeepingOrDroppingAFeatureDoesNotCheckAFeatureDefinitionDeletion() throws Exception {
        final ModifyThingStrategy underTest = withMockedValidator(new ModifyThingStrategy(actorSystem));
        final Thing previous = withSwitch(thing(V1), FEATURE_MODEL);

        await(underTest.performWotValidation(ModifyThing.of(THING_ID, previous, null, HEADERS), previous, null));
        await(underTest.performWotValidation(ModifyThing.of(THING_ID, thing(V1), null, HEADERS), previous, null));
        await(underTest.performWotValidation(ModifyThing.of(THING_ID, withSwitch(thing(V1), null), null, HEADERS),
                withSwitch(thing(V1), FEATURE_NON_MODEL), null));

        verify(validator, never()).validateFeatureDefinitionDeletion(any(), any(), any(), any());
    }

    @Test
    public void putFeaturesWithANonModelFeatureDefinitionChecksTheFeatureDefinitionDeletion() throws Exception {
        final ModifyFeaturesStrategy underTest = withMockedValidator(new ModifyFeaturesStrategy(actorSystem));
        final Thing newThing = withSwitch(thing(V1), FEATURE_NON_MODEL);
        final ModifyFeatures command = ModifyFeatures.of(THING_ID, newThing.getFeatures().orElseThrow(), HEADERS);

        await(underTest.performWotValidation(command, withSwitch(thing(V1), FEATURE_MODEL), null));

        verify(validator).validateFeatureDefinitionDeletion(V1, FEATURE_MODEL, FEATURE_ID, HEADERS);
    }

    @Test
    public void putFeatureDefinitionWithANonModelDefinitionChecksTheFeatureDefinitionDeletion() throws Exception {
        final ModifyFeatureDefinitionStrategy underTest =
                withMockedValidator(new ModifyFeatureDefinitionStrategy(actorSystem));
        final ModifyFeatureDefinition command =
                ModifyFeatureDefinition.of(THING_ID, FEATURE_ID, FEATURE_NON_MODEL, HEADERS);

        await(underTest.performWotValidation(command, withSwitch(thing(V1), FEATURE_MODEL), null));

        verify(validator).validateFeatureDefinitionDeletion(V1, FEATURE_MODEL, FEATURE_ID, HEADERS);
    }

    @Test
    public void putFeatureValidatesItAgainstThePreviousFeatureDefinition() throws Exception {
        final ModifyFeatureStrategy underTest = withMockedValidator(new ModifyFeatureStrategy(actorSystem));
        final Feature withoutDefinition = Feature.newBuilder().withId(FEATURE_ID).build();

        await(underTest.performWotValidation(ModifyFeature.of(THING_ID, withoutDefinition, HEADERS),
                withSwitch(thing(V1), FEATURE_MODEL), null));

        verify(validator).validateFeature(eq(V1), eq(FEATURE_MODEL), eq(withoutDefinition), any(), eq(HEADERS));
    }

    @Test
    public void deleteFeatureDefinitionChecksTheFeatureDefinitionDeletion() throws Exception {
        final DeleteFeatureDefinitionStrategy underTest =
                withMockedValidator(new DeleteFeatureDefinitionStrategy(actorSystem));

        await(underTest.performWotValidation(DeleteFeatureDefinition.of(THING_ID, FEATURE_ID, HEADERS),
                withSwitch(thing(V1), FEATURE_MODEL), null));

        verify(validator).validateFeatureDefinitionDeletion(V1, FEATURE_MODEL, FEATURE_ID, HEADERS);
    }

    private <S> S withMockedValidator(final S strategy) {
        Class<?> clazz = strategy.getClass();
        while (clazz != null) {
            try {
                final Field field = clazz.getDeclaredField("wotThingModelValidator");
                field.setAccessible(true);
                field.set(strategy, validator);
                return strategy;
            } catch (final NoSuchFieldException e) {
                clazz = clazz.getSuperclass();
            } catch (final IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new IllegalArgumentException("No wotThingModelValidator field in " + strategy.getClass());
    }

    private static Thing withSwitch(final Thing thing, @Nullable final FeatureDefinition definition) {
        return thing.setFeature(Feature.newBuilder().definition(definition).withId(FEATURE_ID).build());
    }

    private static Thing thing(@Nullable final ThingDefinition definition) {
        final var builder = ThingsModelFactory.newThingBuilder()
                .setId(THING_ID)
                .setAttribute(JsonPointer.of("on"), JsonFactory.newValue(false));
        if (definition != null) {
            builder.setDefinition(definition);
        }
        return builder.build();
    }

    private static MergeThing mergeDefinition(final ThingDefinition definition) {
        return MergeThing.of(THING_ID, JsonPointer.empty(),
                JsonFactory.newObjectBuilder().set("definition", definition.toJson()).build(), HEADERS);
    }

    private static CompletionStage<Void> success() {
        return CompletableFuture.completedStage(null);
    }

    private static CompletionStage<Void> rejected() {
        return CompletableFuture.failedStage(WotThingModelPayloadValidationException
                .newBuilder("Changing the <definition> of an existing Thing is only allowed via 'migrateDefinition'")
                .build());
    }

    private static void await(final CompletionStage<?> stage) throws Exception {
        stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static void assertRejected(final CompletionStage<?> stage) {
        assertThat(stage.toCompletableFuture())
                .failsWithin(5, TimeUnit.SECONDS)
                .withThrowableOfType(ExecutionException.class)
                .withCauseInstanceOf(WotThingModelPayloadValidationException.class);
    }

}
