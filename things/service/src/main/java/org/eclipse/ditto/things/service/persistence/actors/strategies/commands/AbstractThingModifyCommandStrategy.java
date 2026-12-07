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
package org.eclipse.ditto.things.service.persistence.actors.strategies.commands;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.Function;

import javax.annotation.Nullable;
import javax.annotation.concurrent.Immutable;

import org.apache.pekko.actor.ActorSystem;
import org.eclipse.ditto.base.model.exceptions.DittoRuntimeException;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.internal.utils.metrics.DittoMetrics;
import org.eclipse.ditto.internal.utils.metrics.instruments.tag.Tag;
import org.eclipse.ditto.internal.utils.tracing.DittoTracing;
import org.eclipse.ditto.internal.utils.tracing.span.SpanTagKey;
import org.eclipse.ditto.things.model.DefinitionIdentifier;
import org.eclipse.ditto.things.model.Feature;
import org.eclipse.ditto.things.model.FeatureDefinition;
import org.eclipse.ditto.things.model.Features;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingDefinition;
import org.eclipse.ditto.things.model.signals.commands.modify.ThingModifyCommand;
import org.eclipse.ditto.wot.integration.DittoWotIntegration;

/**
 * Abstract base class for {@link ThingModifyCommand} strategies.
 *
 * @param <C> the type of the handled command - of type {@code ThingModifyCommand}
 */
@Immutable
abstract class AbstractThingModifyCommandStrategy<C extends ThingModifyCommand<C>>
        extends AbstractThingCommandStrategy<C> {

    private static final String TAG_DITTO_WOT_VALIDATION_SUCCESS = "ditto.wot.validation.success";
    private static final String TAG_DITTO_NAMESPACE = "ditto.namespace";

    protected final Executor wotValidationExecutor;

    protected AbstractThingModifyCommandStrategy(final Class<C> theMatchingClass, final ActorSystem actorSystem) {
        super(theMatchingClass, actorSystem);
        wotValidationExecutor = actorSystem.dispatchers().lookup(DittoWotIntegration.WOT_DISPATCHER);
    }

    /**
     * Builds a CompletionStage which asynchronously validates the passed in {@code command} and the {@code thing},
     * using the {@link #performWotValidation(ThingModifyCommand, Thing, Thing)} abstract method of this class.
     *
     * @param command the command to validate
     * @param thing the (previous) thing state to use for obtaining validation information
     * @return a CompletionStage which asynchronously validates the passed in {@code command} and fails with a
     * {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException} if the command could not be
     * validated successfully
     */
    protected CompletionStage<C> buildValidatedStage(final C command, @Nullable final Thing thing) {
        return buildValidatedStage(command, thing, null);
    }

    /**
     * Builds a CompletionStage which asynchronously validates the passed in {@code command} and the {@code previousThing},
     * using the {@link #performWotValidation(ThingModifyCommand, Thing, Thing)} abstract method of this class.
     *
     * @param command the command to validate
     * @param previousThing the (previous) thing state to use for obtaining validation information
     * @param previewThing the thing state as preview how it would look like having applied the command (e.g. after merge)
     * @return a CompletionStage which asynchronously validates the passed in {@code command} and fails with a
     * {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException} if the command could not be
     * validated successfully
     */
    protected CompletionStage<C> buildValidatedStage(final C command,
            @Nullable final Thing previousThing,
            @Nullable final Thing previewThing
    ) {
        final var startedTimer = DittoMetrics.timer("enforce_wot_model")
                .tag(SpanTagKey.SIGNAL_TYPE.getTagForValue(command.getType()))
                .tag(TAG_DITTO_NAMESPACE, command.getEntityId().getNamespace())
                .start();
        final var startedSpan = DittoTracing.newStartedSpanByTimer(command.getDittoHeaders(), startedTimer)
                .tag(SpanTagKey.SIGNAL_TYPE.getTagForValue(command.getType()));
        final var tracedCommand =
                command.setDittoHeaders(startedSpan.propagateContext(command.getDittoHeaders()));
        return performWotValidation(tracedCommand, previousThing, previewThing)
                .whenCompleteAsync((result, throwable) -> {
                    if (throwable instanceof CompletionException completionException) {
                        if (completionException.getCause() instanceof DittoRuntimeException dre) {
                            startedSpan.tagAsFailed(dre.toString())
                                    .finish();
                            startedTimer.tag(Tag.of(TAG_DITTO_WOT_VALIDATION_SUCCESS, false)).stop();
                        } else {
                            startedSpan.tagAsFailed(
                                    completionException.getCause().getClass().getSimpleName() + ": " +
                                            throwable.getCause().getMessage()
                                    ).finish();
                            startedTimer.tag(Tag.of(TAG_DITTO_WOT_VALIDATION_SUCCESS, false)).stop();
                        }
                        return;
                    }

                    if (throwable != null) {
                        startedSpan.tagAsFailed(throwable.getClass().getSimpleName() + ": " + throwable.getMessage())
                                .finish();
                        startedTimer.tag(Tag.of(TAG_DITTO_WOT_VALIDATION_SUCCESS, false)).stop();
                    } else {
                        startedSpan.finish();
                        startedTimer.tag(Tag.of(TAG_DITTO_WOT_VALIDATION_SUCCESS, true)).stop();
                    }
                }, wotValidationExecutor);

    }

    /**
     * Validates that the Thing's definition may go from the one of {@code previousThing} to {@code newDefinition}.
     * Ending up without a definition linking a ThingModel is validated as a deletion of the definition, otherwise
     * {@code validationAgainstNewModel} is applied with the new definition.
     *
     * @param previousThing the (previous) thing state
     * @param newDefinition the definition the Thing would have afterwards
     * @param dittoHeaders the DittoHeaders of the command
     * @param validationAgainstNewModel the validation to apply with a new definition linking a ThingModel
     * @return a CompletionStage which fails with a
     * {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException} if the validation failed
     */
    protected CompletionStage<Void> validateDefinitionTransition(@Nullable final Thing previousThing,
            @Nullable final ThingDefinition newDefinition,
            final DittoHeaders dittoHeaders,
            final Function<ThingDefinition, CompletionStage<Void>> validationAgainstNewModel
    ) {
        final ThingDefinition previousDefinition =
                Optional.ofNullable(previousThing).flatMap(Thing::getDefinition).orElse(null);
        final Optional<ThingDefinition> newModelDefinition =
                Optional.ofNullable(newDefinition).filter(definition -> definition.getUrl().isPresent());
        if (newModelDefinition.isEmpty()) {
            return Optional.ofNullable(previousDefinition)
                    .filter(definition -> definition.getUrl().isPresent())
                    .map(definition -> wotThingModelValidator.validateThingDefinitionDeletion(definition,
                            dittoHeaders))
                    .orElseGet(() -> CompletableFuture.completedStage(null));
        }
        return wotThingModelValidator.validateThingDefinitionChange(previousDefinition, newModelDefinition.get(),
                        dittoHeaders)
                .thenCompose(aVoid -> validationAgainstNewModel.apply(newModelDefinition.get()));
    }

    /**
     * Validates a deletion of the definition for each Feature of {@code previousThing} whose definition links a
     * ThingModel and which is still contained in {@code newFeatures} without such a definition.
     *
     * @param previousThing the (previous) thing state
     * @param newFeatures the Features the Thing would have afterwards
     * @param dittoHeaders the DittoHeaders of the command
     * @return a CompletionStage which fails with a
     * {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException} if the validation failed
     */
    protected CompletionStage<Void> validateFeatureDefinitionDeletions(@Nullable final Thing previousThing,
            @Nullable final Features newFeatures,
            final DittoHeaders dittoHeaders
    ) {
        final Optional<Thing> previous = Optional.ofNullable(previousThing);
        final ThingDefinition thingDefinition = previous.flatMap(Thing::getDefinition).orElse(null);
        return CompletableFuture.allOf(previous.flatMap(Thing::getFeatures).stream()
                .flatMap(Features::stream)
                .filter(previousFeature -> hasModelDefinition(previousFeature) &&
                        Optional.ofNullable(newFeatures)
                                .flatMap(features -> features.getFeature(previousFeature.getId()))
                                .filter(newFeature -> !hasModelDefinition(newFeature))
                                .isPresent())
                .map(previousFeature -> wotThingModelValidator.validateFeatureDefinitionDeletion(thingDefinition,
                        previousFeature.getDefinition().orElseThrow(), previousFeature.getId(), dittoHeaders))
                .map(CompletionStage::toCompletableFuture)
                .toArray(CompletableFuture[]::new));
    }

    private static boolean hasModelDefinition(final Feature feature) {
        return feature.getDefinition()
                .map(FeatureDefinition::getFirstIdentifier)
                .flatMap(DefinitionIdentifier::getUrl)
                .isPresent();
    }

    /**
     * Performs WoT based validation of the passed {@code command} and {@code thing}, depending on the concrete command
     * strategy.
     *
     * @param command the command to validate
     * @param previousThing the (previous) thing state to use for obtaining validation information
     * @param previewThing the thing state as preview how it would look like having applied the command (e.g. after merge)
     * @return a CompletionStage which asynchronously validates the passed in {@code command} and fails with a
     * {@link org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException} if the command could not be
     * validated successfully
     */
    protected abstract CompletionStage<C> performWotValidation(C command,
            @Nullable Thing previousThing,
            @Nullable Thing previewThing
    );
}
