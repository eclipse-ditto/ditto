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
package org.eclipse.ditto.gateway.service.streaming.actors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import javax.annotation.Nullable;

import org.apache.pekko.actor.ActorRef;
import org.eclipse.ditto.base.model.exceptions.InvalidRqlExpressionException;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.signals.Signal;
import org.eclipse.ditto.internal.utils.pekko.logging.ThreadSafeDittoLoggingAdapter;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.rql.query.criteria.Criteria;
import org.eclipse.ditto.rql.query.filter.QueryFilterCriteriaFactory;
import org.eclipse.ditto.things.model.Feature;
import org.eclipse.ditto.things.model.FeatureDefinition;
import org.eclipse.ditto.things.model.FeatureProperties;
import org.eclipse.ditto.things.model.Features;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingFieldSelector;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.things.model.signals.events.FeatureDefinitionCreated;
import org.eclipse.ditto.things.model.signals.events.FeaturePropertiesModified;
import org.eclipse.ditto.things.model.signals.events.FeaturePropertyModified;
import org.eclipse.ditto.things.model.signals.events.ThingDeleted;
import org.eclipse.ditto.things.model.signals.events.ThingMerged;
import org.junit.Test;
import org.mockito.Mockito;

/**
 * Unit tests for {@link StreamingSession}.
 */
public final class StreamingSessionTest {

    private static final ThingId THING_ID = ThingId.of("org.eclipse.ditto:my-thing");
    private static final ThingFieldSelector EXTRA_FIELDS = ThingFieldSelector.fromString("features/specificFeature");
    private static final JsonObject EXTRA = JsonObject.of(
            "{\"features\":{\"specificFeature\":{\"properties\":{\"unit\":\"Celsius\"}}}}");

    @Test
    public void withoutFilterEverySignalMatches() {
        final StreamingSession underTest = sessionWithFilter(null);

        assertThat(matches(underTest, thingDeleted(DittoHeaders.empty()))).isTrue();
    }

    @Test
    public void resolvesThingPlaceholder() {
        final Signal<?> signal = thingDeleted(DittoHeaders.empty());

        assertThat(matches(sessionWithFilter("eq(thing:name,'my-thing')"), signal)).isTrue();
        assertThat(matches(sessionWithFilter("eq(thing:namespace,'org.eclipse.ditto')"), signal)).isTrue();
        assertThat(matches(sessionWithFilter("eq(thing:id,'org.eclipse.ditto:my-thing')"), signal)).isTrue();
        assertThat(matches(sessionWithFilter("eq(thing:name,'other-thing')"), signal)).isFalse();
    }

    @Test
    public void resolvesEntityPlaceholder() {
        final Signal<?> signal = thingDeleted(DittoHeaders.empty());

        assertThat(matches(sessionWithFilter("eq(entity:id,'org.eclipse.ditto:my-thing')"), signal)).isTrue();
    }

    @Test
    public void resolvesFeaturePlaceholderOfFeatureEvent() {
        final Signal<?> signal = FeaturePropertiesModified.of(THING_ID, "lamp",
                FeatureProperties.newBuilder().set("on", true).build(), 1L, null, DittoHeaders.empty(), null);

        assertThat(matches(sessionWithFilter("eq(feature:id,'lamp')"), signal)).isTrue();
        assertThat(matches(sessionWithFilter("exists(feature:id)"), signal)).isTrue();
        assertThat(matches(sessionWithFilter("eq(feature:id,'other')"), signal)).isFalse();
    }

    @Test
    public void resolvesAllFeatureIdsOfMergeOnFeatures() {
        final Features features = Features.newBuilder()
                .set(Feature.newBuilder().withId("lamp").build())
                .set(Feature.newBuilder().withId("temperature").build())
                .build();
        final Signal<?> signal = ThingMerged.of(THING_ID, JsonPointer.of("/features"), features.toJson(), 1L, null,
                DittoHeaders.empty(), null);

        assertThat(matches(sessionWithFilter("eq(feature:id,'lamp')"), signal)).isTrue();
        assertThat(matches(sessionWithFilter("eq(feature:id,'temperature')"), signal)).isTrue();
        assertThat(matches(sessionWithFilter("ne(feature:id,'temperature')"), signal)).isFalse();
        assertThat(matches(sessionWithFilter("ne(feature:id,'other')"), signal)).isTrue();
    }

    @Test
    public void featurePlaceholderIsAbsentForSignalWithoutFeature() {
        final Signal<?> signal = thingDeleted(DittoHeaders.empty());

        assertThat(matches(sessionWithFilter("exists(feature:id)"), signal)).isFalse();
    }

    @Test
    public void resolvesTopicAndResourcePlaceholders() {
        final Signal<?> signal = thingDeleted(DittoHeaders.empty());

        assertThat(matches(sessionWithFilter("eq(topic:action,'deleted')"), signal)).isTrue();
        assertThat(matches(sessionWithFilter("eq(resource:path,'/')"), signal)).isTrue();
    }

    @Test
    public void withoutThingIdsEverySignalMatches() {
        final StreamingSession underTest = sessionWithFilter(null);

        assertThat(underTest.matchesThingIds(thingDeleted(DittoHeaders.empty()))).isTrue();
    }

    @Test
    public void matchesOnlySignalsOfGivenThingIds() {
        final StreamingSession underTest = StreamingSession.of(List.of(), Set.of(THING_ID), null, null, null,
                ActorRef.noSender(), Mockito.mock(ThreadSafeDittoLoggingAdapter.class));
        final Signal<?> otherThingDeleted =
                ThingDeleted.of(ThingId.of("org.eclipse.ditto:other-thing"), 1L, null, DittoHeaders.empty(), null);

        assertThat(underTest.matchesThingIds(thingDeleted(DittoHeaders.empty()))).isTrue();
        assertThat(underTest.matchesThingIds(otherThingDeleted)).isFalse();
    }

    @Test
    public void rejectsPlaceholdersWhichAreNotResolved() {
        assertThatExceptionOfType(InvalidRqlExpressionException.class)
                .isThrownBy(() -> StreamingSession.getFilterCriteriaFactory()
                        .filterCriteria("eq(policy:id,'org.eclipse.ditto:policy')", DittoHeaders.empty()));
        assertThatExceptionOfType(InvalidRqlExpressionException.class)
                .isThrownBy(() -> StreamingSession.getFilterCriteriaFactory()
                        .filterCriteria("eq(header:my-header,'my-value')", DittoHeaders.empty()));
        assertThatExceptionOfType(InvalidRqlExpressionException.class)
                .isThrownBy(() -> StreamingSession.getFilterCriteriaFactory()
                        .filterCriteria("eq(thing:unknown,'my-thing')", DittoHeaders.empty()));
    }

    private static StreamingSession sessionWithFilter(final String filter) {
        return StreamingSession.of(List.of(), Set.of(),
                filter == null ? null :
                        StreamingSession.getFilterCriteriaFactory().filterCriteria(filter, DittoHeaders.empty()),
                null,
                null,
                ActorRef.noSender(),
                Mockito.mock(ThreadSafeDittoLoggingAdapter.class));
    }

    private static boolean matches(final StreamingSession session, final Signal<?> signal) {
        return session.matchesFilter(session.mergeThingWithExtra(signal, JsonObject.empty()), signal);
    }

    private static Signal<?> thingDeleted(final DittoHeaders dittoHeaders) {
        return ThingDeleted.of(THING_ID, 1L, null, dittoHeaders, null);
    }

    @Test
    public void filterSeesExtraFieldsButChangeFilterDoesNot() {
        final Criteria sameExpression = criteria("exists(features/specificFeature)");
        final StreamingSession underTest = session(sameExpression, sameExpression);
        final FeaturePropertyModified event = featurePropertyModified("otherFeature");

        assertThat(underTest.matchChangeFilter(event)).isEmpty();
        assertThat(underTest.matchesFilter(underTest.mergeThingWithExtra(event, EXTRA), event)).isTrue();
    }

    @Test
    public void changeFilterMatchesWhenTheChangeContainsThePath() {
        final StreamingSession underTest = session(null, criteria("exists(features/specificFeature)"));

        assertThat(underTest.matchChangeFilter(featurePropertyModified("specificFeature"))).isPresent();
        assertThat(underTest.matchChangeFilter(featurePropertyModified("otherFeature"))).isEmpty();
    }

    @Test
    public void changeFilterMatchesThingMergedAtRootByItsPayload() {
        final StreamingSession underTest = session(null, criteria("exists(features/specificFeature)"));

        assertThat(underTest.matchChangeFilter(thingMergedAtRoot("specificFeature"))).isPresent();
        assertThat(underTest.matchChangeFilter(thingMergedAtRoot("otherFeature"))).isEmpty();
    }

    @Test
    public void filterAndChangeFilterAreEvaluatedIndependently() {
        final StreamingSession underTest = session(criteria("exists(features/specificFeature/properties/unit)"),
                criteria("exists(features/otherFeature)"));
        final FeaturePropertyModified event = featurePropertyModified("otherFeature");

        final Thing changedThing = underTest.matchChangeFilter(event).orElseThrow();
        assertThat(underTest.matchesFilter(underTest.mergeThingWithExtra(event, changedThing, EXTRA), event))
                .isTrue();
    }

    @Test
    public void mergingTheChangedThingEqualsMergingTheSignal() {
        final StreamingSession underTest = session(null, criteria("exists(features/otherFeature)"));
        final FeaturePropertyModified event = featurePropertyModified("otherFeature");

        final Thing changedThing = underTest.matchChangeFilter(event).orElseThrow();

        assertThat(underTest.mergeThingWithExtra(event, changedThing, EXTRA))
                .isEqualTo(underTest.mergeThingWithExtra(event, EXTRA));
        assertThat(underTest.mergeThingWithExtra(event, null, EXTRA))
                .isEqualTo(underTest.mergeThingWithExtra(event, EXTRA));
    }

    @Test
    public void failingChangeFilterEvaluationIsTreatedAsNonMatch() {
        final Criteria failingCriteria = Mockito.mock(Criteria.class);
        Mockito.when(failingCriteria.accept(Mockito.any())).thenThrow(new IllegalStateException("boom"));
        final StreamingSession underTest = StreamingSession.of(List.of(), Set.of(), null, failingCriteria,
                EXTRA_FIELDS, ActorRef.noSender(),
                Mockito.mock(ThreadSafeDittoLoggingAdapter.class, Mockito.RETURNS_SELF));

        assertThat(underTest.matchChangeFilter(featurePropertyModified("otherFeature"))).isEmpty();
    }

    @Test
    public void absentChangeFilterMatchesEverything() {
        assertThat(session(null, null).matchChangeFilter(featurePropertyModified("otherFeature"))).isPresent();
    }

    @Test
    public void changeFilterSeesTheRevisionOfEventsWithoutThingData() {
        final StreamingSession underTest = session(null, criteria("gt(_revision,0)"));
        final Instant timestamp = Instant.now();

        assertThat(underTest.matchChangeFilter(FeatureDefinitionCreated.of(THING_ID, "specificFeature",
                FeatureDefinition.fromIdentifier("org.acme:temp:1.0.0"), 3L, timestamp, DittoHeaders.empty(),
                null))).contains(Thing.newBuilder().setId(THING_ID).setRevision(3L).setModified(timestamp).build());
    }

    @Test
    public void changeFilterSeesTheThingIdOfEventsWithoutThingData() {
        final StreamingSession underTest = session(null, criteria("eq(thingId,'org.eclipse.ditto:my-thing')"));

        assertThat(underTest.matchChangeFilter(FeatureDefinitionCreated.of(THING_ID, "specificFeature",
                FeatureDefinition.fromIdentifier("org.acme:temp:1.0.0"), 3L, Instant.now(), DittoHeaders.empty(),
                null))).isPresent();
    }

    private static StreamingSession session(@Nullable final Criteria filter,
            @Nullable final Criteria changeFilter) {
        return StreamingSession.of(List.of(), Set.of(), filter, changeFilter, EXTRA_FIELDS, ActorRef.noSender(),
                Mockito.mock(ThreadSafeDittoLoggingAdapter.class));
    }

    private static Criteria criteria(final String filter) {
        return StreamingSession.getFilterCriteriaFactory().filterCriteria(filter, DittoHeaders.empty());
    }

    private static FeaturePropertyModified featurePropertyModified(final String featureId) {
        return FeaturePropertyModified.of(THING_ID, featureId, JsonPointer.of("value"), JsonValue.of(42), 3L,
                Instant.now(), DittoHeaders.empty(), null);
    }

    private static ThingMerged thingMergedAtRoot(final String featureId) {
        final JsonObject patch = JsonObject.newBuilder()
                .set(JsonPointer.of("features/" + featureId + "/properties/value"), JsonValue.of(42))
                .build();
        return ThingMerged.of(THING_ID, JsonPointer.empty(), patch, 3L, Instant.now(), DittoHeaders.empty(), null);
    }

}
