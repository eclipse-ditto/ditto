/*
 * Copyright (c) 2024 Contributors to the Eclipse Foundation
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

import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

import javax.annotation.Nullable;

import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.things.model.Attributes;
import org.eclipse.ditto.things.model.Feature;
import org.eclipse.ditto.things.model.FeatureDefinition;
import org.eclipse.ditto.things.model.FeatureProperties;
import org.eclipse.ditto.things.model.Features;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingDefinition;
import org.eclipse.ditto.things.model.signals.commands.modify.MergeThing;
import org.eclipse.ditto.wot.api.config.WotConfig;
import org.eclipse.ditto.wot.api.resolver.WotThingModelResolver;
import org.eclipse.ditto.wot.model.ThingModel;
import org.eclipse.ditto.wot.validation.config.TmValidationConfig;

/**
 * Validates different aspects of Ditto a {@link Thing} against a WoT {@link ThingModel} linked in the Thing's
 * {@link ThingDefinition}:
 * <ul>
 * <li>Attributes</li>
 * <li>Features</li>
 * <li>Feature properties</li>
 * <li>Feature desired properties</li>
 * <li>Thing messages</li>
 * <li>Feature messages</li>
 * </ul>
 *
 * @since 3.6.0
 */
public interface WotThingModelValidator {

    /**
     * Validates the provided {@code thing} against its contained {@code thingDefinition} (if this links to a WoT TM).
     *
     * @param thing the Thing to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateThing(Thing thing,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code thing} against the provided {@code thingDefinition} (if this links to a WoT TM).
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param thing the Thing to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateThing(@Nullable ThingDefinition thingDefinition,
            Thing thing,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code thing} against the provided {@code thingModel}.
     *
     * @param thingDefinition the ThingDefinition which was used to retrieve the passed {@code thingModel}
     * @param thingModel the ThingModel to validate against
     * @param thing the Thing to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateThing(ThingDefinition thingDefinition,
            ThingModel thingModel,
            Thing thing,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code thing} against the provided {@code thingDefinition} (if this links to a WoT TM)
     * specifically for a {@code MergeThing} command.
     * This is a separate implementation as only parts of the things might be patched which gives room to optimize which
     * parts to validate.
     * A change of the Thing's definition is not detected here, validate it via
     * {@link #validateThingDefinitionModification(ThingDefinition, Thing, DittoHeaders)}.
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param mergeThing the MergeThing command to validate
     * @param thing the Thing to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     * @since 3.8.0
     */
    CompletionStage<Void> validateMergeThing(@Nullable ThingDefinition thingDefinition,
            MergeThing mergeThing,
            Thing thing,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code thing} against the provided {@code thingModel} specifically for a
     * {@code MergeThing} command.
     * This is a separate implementation as only parts of the things might be patched which gives room to optimize which
     * parts to validate.
     *
     * @param thingDefinition the ThingDefinition which was used to retrieve the passed {@code thingModel}
     * @param thingModel the ThingModel to validate against
     * @param mergeThing the MergeThing command to validate
     * @param thing the Thing to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     * @since 3.8.0
     */
    CompletionStage<Void> validateMergeThing(ThingDefinition thingDefinition,
            ThingModel thingModel,
            MergeThing mergeThing,
            Thing thing,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code thing} in context of a modification of its {@code thingDefinition}
     * (e.g. in order to update it to a new version).
     *
     * @param thingDefinition the new, updated ThingDefinition to retrieve the WoT TM from to validate against
     * @param thing the Thing to validate
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateThingDefinitionModification(ThingDefinition thingDefinition,
            Thing thing,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code thing}, whose complete content is replaced together with its definition, against
     * its new {@code thingDefinition}.
     * In contrast to {@link #validateThingDefinitionModification(ThingDefinition, Thing, DittoHeaders)} this does not
     * depend on whether modifications of the definition are configured to be enforced. Alternative Thing definitions
     * are not considered.
     *
     * @param thingDefinition the new ThingDefinition to retrieve the WoT TM from to validate against
     * @param thing the Thing to validate
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     * @since 4.0.0
     */
    CompletionStage<Void> validateThingWithChangedDefinition(ThingDefinition thingDefinition,
            Thing thing,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates if the deletion of the Thing's {@code thingDefinition} is allowed to do.
     * Does so by just checking the configuration.
     *
     * @param thingDefinition the ThingDefinition to delete
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateThingDefinitionDeletion(ThingDefinition thingDefinition,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates if setting or changing the definition of an existing Thing from {@code previousDefinition} to
     * {@code newDefinition} is allowed outside a definition migration.
     * Does so by just checking the configuration; removing the definition is covered by
     * {@link #validateThingDefinitionDeletion(ThingDefinition, DittoHeaders)}.
     *
     * @param previousDefinition the Thing's current ThingDefinition, if any
     * @param newDefinition the ThingDefinition the Thing would have afterwards, if any
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     * @since 4.0.0
     */
    CompletionStage<Void> validateThingDefinitionChange(@Nullable ThingDefinition previousDefinition,
            @Nullable ThingDefinition newDefinition,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code attributes} against on the provided {@code thingDefinition}
     * (if this links to a WoT TM).
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param attributes the attributes to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateThingAttributes(@Nullable ThingDefinition thingDefinition,
            @Nullable Attributes attributes,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code attributes} against on the provided {@code thingModel}.
     *
     * @param thingDefinition the ThingDefinition which was used to retrieve the passed {@code thingModel}
     * @param thingModel the ThingModel to validate against
     * @param attributes the attributes to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateThingAttributes(ThingDefinition thingDefinition,
            ThingModel thingModel,
            @Nullable Attributes attributes,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code attribute} against on the provided {@code thingDefinition}
     * (if this links to a WoT TM).
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param attributePointer the pointer (path) of the attribute to validate
     * @param attributeValue the attribute value to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateThingAttribute(@Nullable ThingDefinition thingDefinition,
            JsonPointer attributePointer,
            JsonValue attributeValue,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates a deletion inside a thing on "thing" scope, e.g. all attributes, a single attribute or all features.
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateThingScopedDeletion(@Nullable ThingDefinition thingDefinition,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code inputPayload} of the inbox message (WoT action) with subject {@code messageSubject}
     * against the provided {@code thingDefinition}.
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param messageSubject the (Thing) message subject
     * @param inputPayloadSupplier the supplier of the input payload to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateThingActionInput(@Nullable ThingDefinition thingDefinition,
            String messageSubject,
            Supplier<JsonValue> inputPayloadSupplier,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code outputPayload} of the inbox message response (response to WoT action) with subject
     * {@code messageSubject} against the provided {@code thingDefinition}.
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param messageSubject the (Thing) message subject
     * @param outputPayloadSupplier the supplier of the output payload to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateThingActionOutput(@Nullable ThingDefinition thingDefinition,
            String messageSubject,
            Supplier<JsonValue> outputPayloadSupplier,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code dataPayload} of the outbox message (WoT event) with subject {@code messageSubject}
     * against the provided {@code thingDefinition}.
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param messageSubject the (Thing) message subject
     * @param dataPayloadSupplier the supplier of data payload to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateThingEventData(@Nullable ThingDefinition thingDefinition,
            String messageSubject,
            Supplier<JsonValue> dataPayloadSupplier,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code features} of a Thing against the provided {@code thingDefinition}
     * (if this links to a WoT TM).
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param features the features to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateFeatures(@Nullable ThingDefinition thingDefinition,
            Features features,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code features} of a Thing against the provided {@code thingModel}.
     *
     * @param thingDefinition the ThingDefinition which was used to retrieve the passed {@code thingModel}
     * @param thingModel the ThingModel to validate against
     * @param features the features to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateFeatures(ThingDefinition thingDefinition,
            ThingModel thingModel,
            Features features,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code feature} of a Thing against the provided {@code thingDefinition}
     * (if this links to a WoT TM).
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param featureDefinition the current FeatureDefinition of the feature, if any - removing a definition linking a
     * WoT TM is validated as its deletion
     * @param feature the feature to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateFeature(@Nullable ThingDefinition thingDefinition,
            @Nullable FeatureDefinition featureDefinition,
            Feature feature,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code feature} of a Thing against the provided {@code thingModel}.
     *
     * @param thingDefinition the ThingDefinition which was used to retrieve the passed {@code thingModel}
     * @param thingModel the ThingModel to validate against
     * @param featureDefinition the FeatureDefinition which was used to retrieve the passed {@code featureThingModel}
     * @param featureThingModel the feature ThingModel to validate against
     * @param feature the feature to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateFeature(@Nullable ThingDefinition thingDefinition,
            @Nullable ThingModel thingModel,
            @Nullable FeatureDefinition featureDefinition,
            @Nullable ThingModel featureThingModel,
            Feature feature,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code feature} in context of a modification of its {@code featureDefinition}
     * (e.g. in order to update it to a new version).
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param featureDefinition the new, updated FeatureDefinition to retrieve the WoT TM from to validate against
     * @param feature the Feature to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateFeatureDefinitionModification(@Nullable ThingDefinition thingDefinition,
            FeatureDefinition featureDefinition,
            Feature feature,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates if the deletion of a Feature's {@code featureDefinition} is allowed to do.
     * Does so by just checking the configuration.
     *
     * @param thingDefinition the ThingDefinition of the Thing in which the FeatureDefinition should be deleted
     * @param featureDefinition the FeatureDefinition to delete
     * @param featureId the ID of the feature to validate the deletion in
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateFeatureDefinitionDeletion(@Nullable ThingDefinition thingDefinition,
            FeatureDefinition featureDefinition,
            String featureId,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code featureProperties} against the provided {@code featureDefinition}
     * (if this links to a WoT TM).
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param featureDefinition the FeatureDefinition to retrieve the WoT TM from
     * @param featureId the ID of the feature to validate the properties for
     * @param featureProperties the properties to validate
     * @param desiredProperties whether the desired properties should be validated
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateFeatureProperties(@Nullable ThingDefinition thingDefinition,
            @Nullable FeatureDefinition featureDefinition,
            String featureId,
            @Nullable FeatureProperties featureProperties,
            boolean desiredProperties,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code featureProperties} against the provided {@code featureDefinition}
     * (if this links to a WoT TM).
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param featureDefinition the FeatureDefinition which was used to retrieve the passed {@code featureThingModel}
     * @param featureThingModel the feature's ThingModel to validate against
     * @param featureId the ID of the feature to validate the properties for
     * @param featureProperties the properties to validate
     * @param desiredProperties whether the desired properties should be validated
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateFeatureProperties(@Nullable ThingDefinition thingDefinition,
            FeatureDefinition featureDefinition,
            ThingModel featureThingModel,
            String featureId,
            @Nullable FeatureProperties featureProperties,
            boolean desiredProperties,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided feature property against the provided {@code featureDefinition}
     * (if this links to a WoT TM).
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param featureDefinition the FeatureDefinition to retrieve the WoT TM from
     * @param featureId the ID of the feature to validate the properties for
     * @param propertyPointer the pointer (path) of the property to validate
     * @param propertyValue the property value to validate
     * @param desiredProperty whether a desired property should be validated
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateFeatureProperty(@Nullable ThingDefinition thingDefinition,
            @Nullable FeatureDefinition featureDefinition,
            String featureId,
            JsonPointer propertyPointer,
            JsonValue propertyValue,
            boolean desiredProperty,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates a deletion inside a thing on "feature" scope, e.g. all feature properties or a single feature property.
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM for the thing from
     * @param featureDefinition the FeatureDefinition to retrieve the WoT TM for the feature from
     * @param featureId the ID of the feature to validate the deletion for
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateFeatureScopedDeletion(@Nullable ThingDefinition thingDefinition,
            @Nullable FeatureDefinition featureDefinition,
            String featureId,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code inputPayload} of the feature message (WoT action) with subject
     * {@code messageSubject} against the provided {@code featureDefinition}.
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param featureDefinition the FeatureDefinition to retrieve the WoT TM from
     * @param featureId the ID of the feature to validate the message input payload for
     * @param messageSubject the (Feature) message subject
     * @param inputPayloadSupplier the supplier of input payload to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateFeatureActionInput(@Nullable ThingDefinition thingDefinition,
            @Nullable FeatureDefinition featureDefinition,
            String featureId,
            String messageSubject,
            Supplier<JsonValue> inputPayloadSupplier,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code outputPayload} of the feature message (WoT action) with subject
     * {@code messageSubject} against the provided {@code featureDefinition}.
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param featureDefinition the FeatureDefinition to retrieve the WoT TM from
     * @param featureId the ID of the feature to validate the message output payload for
     * @param messageSubject the (Feature) message subject
     * @param outputPayloadSupplier the supplier of output payload to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateFeatureActionOutput(@Nullable ThingDefinition thingDefinition,
            @Nullable FeatureDefinition featureDefinition,
            String featureId,
            String messageSubject,
            Supplier<JsonValue> outputPayloadSupplier,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Validates the provided {@code dataPayload} of the feature outbox message (WoT event) with subject
     * {@code messageSubject} against the provided {@code featureDefinition}.
     *
     * @param thingDefinition the ThingDefinition to retrieve the WoT TM from
     * @param featureDefinition the FeatureDefinition to retrieve the WoT TM from
     * @param featureId the ID of the feature to validate the message payload for
     * @param messageSubject the (Feature) message subject
     * @param dataPayloadSupplier the supplier of data payload to validate
     * @param resourcePath the originating path of the command which caused validation
     * @param dittoHeaders the DittoHeaders to use in order to build a potential exception
     * @return a CompletionStage finished successfully with {@code null} or finished exceptionally in case of a
     * validation error - exceptionally finished with a {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException}
     */
    CompletionStage<Void> validateFeatureEventData(@Nullable ThingDefinition thingDefinition,
            @Nullable FeatureDefinition featureDefinition,
            String featureId,
            String messageSubject,
            Supplier<JsonValue> dataPayloadSupplier,
            JsonPointer resourcePath,
            DittoHeaders dittoHeaders
    );

    /**
     * Updates the validation configuration atomically.
     *
     * @param newConfig the new validation config
     */
    void updateConfig(TmValidationConfig newConfig);

    /**
     * Creates a new instance of WotThingModelValidator with the given {@code wotConfig} and {@code tmValidationConfig}.
     *
     * @param wotConfig the WoT config to use.
     * @param thingModelResolver the ThingModel resolver to fetch and resolve (extensions, refs) of ThingModels during the generation process.
     * @param executor the executor to use to run async tasks.
     * @param tmValidationConfig the merged TmValidationConfig to use.
     * @return the created WotThingModelValidator.
     */
    static WotThingModelValidator of(final WotConfig wotConfig,
            final WotThingModelResolver thingModelResolver,
            final Executor executor,
            final TmValidationConfig tmValidationConfig) {
        return DefaultWotThingModelValidator.getInstance(thingModelResolver, executor, tmValidationConfig);
    }

    /**
     * Creates a new instance of WotThingModelValidator with the given {@code tmValidationConfig}.
     *
     * @param thingModelResolver the ThingModel resolver to fetch and resolve (extensions, refs) of ThingModels during the generation process.
     * @param executor the executor to use to run async tasks.
     * @param tmValidationConfig the merged TmValidationConfig to use.
     * @return the created WotThingModelValidator.
     * @since 3.8.0
     */
    static WotThingModelValidator of(final WotThingModelResolver thingModelResolver,
            final Executor executor,
            final TmValidationConfig tmValidationConfig) {
        return DefaultWotThingModelValidator.getInstance(thingModelResolver, executor, tmValidationConfig);
    }
}
