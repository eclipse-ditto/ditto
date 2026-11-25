/*
 * Copyright (c) 2019 Contributors to the Eclipse Foundation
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

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;

import javax.annotation.Nullable;

import org.eclipse.ditto.base.model.entity.id.EntityId;
import org.eclipse.ditto.base.model.entity.id.WithEntityId;
import org.eclipse.ditto.base.model.signals.Signal;
import org.eclipse.ditto.edge.service.placeholders.EntityIdPlaceholder;
import org.eclipse.ditto.edge.service.placeholders.FeaturePlaceholder;
import org.eclipse.ditto.edge.service.placeholders.ThingPlaceholder;
import org.eclipse.ditto.internal.utils.pekko.logging.ThreadSafeDittoLoggingAdapter;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.placeholders.PlaceholderFactory;
import org.eclipse.ditto.placeholders.TimePlaceholder;
import org.eclipse.ditto.protocol.adapter.DittoProtocolAdapter;
import org.eclipse.ditto.protocol.placeholders.ResourcePlaceholder;
import org.eclipse.ditto.protocol.placeholders.TopicPathPlaceholder;
import org.eclipse.ditto.rql.parser.RqlPredicateParser;
import org.eclipse.ditto.rql.query.criteria.Criteria;
import org.eclipse.ditto.rql.query.filter.QueryFilterCriteriaFactory;
import org.eclipse.ditto.rql.query.things.ThingPredicateVisitor;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingFieldSelector;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.things.model.signals.events.ThingEvent;
import org.eclipse.ditto.things.model.signals.events.ThingEventToThingConverter;

import org.apache.pekko.actor.ActorRef;

/**
 * Store of the needed information about a streaming session of a single streaming type.
 */
public final class StreamingSession {

    private static final EntityIdPlaceholder ENTITY_ID_PLACEHOLDER = EntityIdPlaceholder.getInstance();
    private static final ThingPlaceholder THING_PLACEHOLDER = ThingPlaceholder.getInstance();
    private static final FeaturePlaceholder FEATURE_PLACEHOLDER = FeaturePlaceholder.getInstance();
    private static final TopicPathPlaceholder TOPIC_PATH_PLACEHOLDER = TopicPathPlaceholder.getInstance();
    private static final ResourcePlaceholder RESOURCE_PLACEHOLDER = ResourcePlaceholder.getInstance();
    private static final TimePlaceholder TIME_PLACEHOLDER = TimePlaceholder.getInstance();

    /*
     * The placeholders accepted in the RQL filter of a streaming session - each of them must be resolved in
     * toThingPredicate, otherwise a term on it silently evaluates as if the field was absent.
     */
    private static final QueryFilterCriteriaFactory FILTER_CRITERIA_FACTORY = QueryFilterCriteriaFactory.modelBased(
            RqlPredicateParser.getInstance(),
            TOPIC_PATH_PLACEHOLDER,
            ENTITY_ID_PLACEHOLDER,
            THING_PLACEHOLDER,
            FEATURE_PLACEHOLDER,
            RESOURCE_PLACEHOLDER,
            TIME_PLACEHOLDER
    );

    private static final DittoProtocolAdapter PROTOCOL_ADAPTER = DittoProtocolAdapter.newInstance();

    private final List<String> namespaces;
    private final Set<ThingId> thingIds;
    private final BiPredicate<Thing, Signal<?>> thingPredicate;
    @Nullable private final BiPredicate<Thing, Signal<?>> changePredicate;
    @Nullable private final ThingFieldSelector extraFields;
    private final ActorRef streamingSessionActor;
    private final ThreadSafeDittoLoggingAdapter logger;

    private StreamingSession(final List<String> namespaces, final Set<ThingId> thingIds,
            @Nullable final Criteria filterCriteria, @Nullable final Criteria changeFilterCriteria,
            @Nullable final ThingFieldSelector extraFields,
            final ActorRef streamingSessionActor, final ThreadSafeDittoLoggingAdapter logger) {
        this.namespaces = namespaces;
        this.thingIds = thingIds;
        thingPredicate = toThingPredicate(filterCriteria);
        changePredicate = changeFilterCriteria == null ? null : toThingPredicate(changeFilterCriteria);
        this.extraFields = extraFields;
        this.streamingSessionActor = streamingSessionActor;
        this.logger = logger;
    }

    static StreamingSession of(final List<String> namespaces, final Set<ThingId> thingIds,
            @Nullable final Criteria filterCriteria, @Nullable final Criteria changeFilterCriteria,
            @Nullable final ThingFieldSelector extraFields, final ActorRef streamingSessionActor,
            final ThreadSafeDittoLoggingAdapter logger) {

        return new StreamingSession(namespaces, thingIds, filterCriteria, changeFilterCriteria, extraFields,
                streamingSessionActor, logger);
    }

    /**
     * Returns the factory for parsing the RQL filter of a streaming session, which accepts exactly the placeholders
     * the session resolves when matching a signal against the filter.
     *
     * @return the factory.
     */
    public static QueryFilterCriteriaFactory getFilterCriteriaFactory() {
        return FILTER_CRITERIA_FACTORY;
    }

    private static BiPredicate<Thing, Signal<?>> toThingPredicate(@Nullable final Criteria criteria) {
        return criteria == null
                ? (thing, signal) -> true
                : (thing, signal) -> {
                    @Nullable final EntityId entityId = WithEntityId.getEntityId(signal).orElse(null);
                    return ThingPredicateVisitor.apply(criteria,
                                    PlaceholderFactory.newPlaceholderResolver(TOPIC_PATH_PLACEHOLDER,
                                            PROTOCOL_ADAPTER.toTopicPath(signal)),
                                    PlaceholderFactory.newPlaceholderResolver(ENTITY_ID_PLACEHOLDER, entityId),
                                    PlaceholderFactory.newPlaceholderResolver(THING_PLACEHOLDER, entityId),
                                    PlaceholderFactory.newPlaceholderResolver(FEATURE_PLACEHOLDER, signal),
                                    PlaceholderFactory.newPlaceholderResolver(RESOURCE_PLACEHOLDER, signal),
                                    PlaceholderFactory.newPlaceholderResolver(TIME_PLACEHOLDER, new Object())
                            )
                            .test(thing);
                };
    }

    /**
     * @return namespaces of the session.
     */
    public List<String> getNamespaces() {
        return namespaces;
    }

    /**
     * Test whether a signal concerns one of the thing IDs this session is restricted to.
     *
     * @param signal the signal.
     * @return {@code true} if the session is not restricted to thing IDs or the signal's entity ID is one of them.
     * @since 3.9.11
     */
    public boolean matchesThingIds(final Signal<?> signal) {
        return thingIds.isEmpty() || WithEntityId.getEntityId(signal).filter(thingIds::contains).isPresent();
    }

    /**
     * @return extra fields of the session if any is given.
     */
    public Optional<ThingFieldSelector> getExtraFields() {
        return Optional.ofNullable(extraFields);
    }

    /**
     * Merge any thing information in a signal event together with extra fields from signal enrichment.
     * Thing events contain thing information. All other signals do not contain thing information.
     *
     * @param signal the signal.
     * @param extra extra fields from signal enrichment.
     * @return the merged thing if thing information exists in any of the 2 sources, or an empty thing otherwise.
     */
    public Thing mergeThingWithExtra(final Signal<?> signal, final JsonObject extra) {
        return ThingEventToThingConverter.mergeThingWithExtraFields(signal, extraFields, extra)
                .orElseGet(() -> Thing.newBuilder().build());
    }

    /**
     * Test whether a thing matches the filter defined in this session.
     *
     * @param thing the thing.
     * @param signal the signal to include for checking whether the filter matches, extracting {@code topic} and
     * {@code resource} information from.
     * @return whether the thing passes the filter.
     */
    public boolean matchesFilter(final Thing thing, final Signal<?> signal) {
        return thingPredicate.test(thing, signal);
    }

    /**
     * @return whether this session defines a change filter.
     */
    public boolean hasChangeFilter() {
        return changePredicate != null;
    }

    /**
     * Test whether the thing data carried by the signal itself, without extra fields, matches the change filter
     * defined in this session. Evaluated before signal enrichment, so non-matching signals are not enriched.
     * A failure to evaluate it is logged and treated as non-match.
     *
     * @param signal the signal.
     * @return the thing data carried by the signal if it passes the change filter, to be passed to
     * {@link #mergeThingWithExtra(Signal, Thing, JsonObject)}, or an empty optional if it does not pass.
     */
    public Optional<Thing> matchChangeFilter(final Signal<?> signal) {
        try {
            final Thing changedThing = signal instanceof ThingEvent<?> thingEvent
                    ? ThingEventToThingConverter.thingEventToThingOrEmpty(thingEvent)
                    : Thing.newBuilder().build();
            return Optional.of(changedThing)
                    .filter(thing -> changePredicate == null || changePredicate.test(thing, signal));
        } catch (final RuntimeException e) {
            logger.withCorrelationId(signal)
                    .debug("Evaluating the change-filter failed with <{}>: <{}> - dropping the signal.",
                            e.getClass().getSimpleName(), e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Merge the thing data of a signal which passed the change filter together with extra fields from signal
     * enrichment, without converting the signal again.
     *
     * @param signal the signal.
     * @param changedThing the thing data carried by the signal as returned by {@link #matchChangeFilter(Signal)}, or
     * {@code null} if the session has no change filter.
     * @param extra extra fields from signal enrichment.
     * @return the merged thing.
     */
    public Thing mergeThingWithExtra(final Signal<?> signal, @Nullable final Thing changedThing,
            final JsonObject extra) {
        if (changedThing == null) {
            return mergeThingWithExtra(signal, extra);
        }
        return ThingEventToThingConverter.mergeThingWithExtraFields(changedThing, signal, extraFields, extra);
    }

    public ActorRef getStreamingSessionActor() {
        return streamingSessionActor;
    }

    /**
     * @return the underlying logger of this session.
     */
    public ThreadSafeDittoLoggingAdapter getLogger() {
        return logger;
    }

}
