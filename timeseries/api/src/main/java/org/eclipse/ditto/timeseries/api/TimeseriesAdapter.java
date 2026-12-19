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
package org.eclipse.ditto.timeseries.api;

import static org.eclipse.ditto.base.model.common.ConditionChecker.checkNotNull;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.apache.pekko.actor.ActorSystem;
import org.eclipse.ditto.internal.utils.extension.DittoExtensionIds;
import org.eclipse.ditto.internal.utils.extension.DittoExtensionPoint;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.model.AggregatedTimeseriesResult;
import org.eclipse.ditto.timeseries.model.CrossThingTimeseriesQuery;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.eclipse.ditto.timeseries.model.TimeseriesDataValue;
import org.eclipse.ditto.timeseries.model.TimeseriesQuery;
import org.eclipse.ditto.timeseries.model.TimeseriesQueryResult;

import com.typesafe.config.Config;

/**
 * Service Provider Interface for timeseries database backends.
 * <p>
 * Implementations integrate the Timeseries service with a concrete backend (MongoDB Time Series,
 * IoTDB, TimescaleDB, InfluxDB, etc.). The default Ditto distribution ships a MongoDB Time Series
 * adapter; custom backends are integrated by implementing this interface with a public
 * {@code (ActorSystem, Config)} constructor and configuring the class at
 * {@code ditto.extensions.timeseries-adapter}.
 * <p>
 * The contract is intentionally narrow for the Phase 1 (MVP) surface: lifecycle, write,
 * single-Thing query, and health. Cross-Thing aggregation, retention, statistics, and schema
 * management are exposed via {@code default} methods that throw
 * {@link UnsupportedOperationException}; adapters opt in by overriding them in later phases.
 *
 * <h2>Concurrency</h2>
 * Implementations are expected to be thread-safe. All asynchronous methods return a
 * {@link CompletionStage} that completes on a thread the caller should not block. Per Ditto's
 * actor-concurrency rules, callers route the result back through {@code Patterns.pipe(...)}
 * before mutating actor state.
 *
 * @since 4.0.0
 */
public interface TimeseriesAdapter extends DittoExtensionPoint {

    // --- Capabilities ---

    /**
     * Declares what this adapter can compute natively (push down into its backend) versus what must
     * be computed in the shared compute kernel. A future query planner reads this to route each
     * operation to the fast (push-down) or portable (scan + kernel) path.
     * <p>
     * The default is {@link Capabilities#nativeQuery()} — the planner delegates whole queries to
     * this adapter's {@link #query(TimeseriesQuery)} (which is a required method, so every adapter
     * has it). A scan-only backend instead overrides this to return {@link Capabilities#minimal()}
     * and implements {@link #scan}, letting the planner compute everything in the kernel. Advertising
     * a capability must never change results, only where they are computed.
     *
     * @return the adapter's capabilities.
     */
    default Capabilities capabilities() {
        return Capabilities.nativeQuery();
    }

    // --- Lifecycle ---

    /**
     * Connects the adapter with the configuration it was created with. Called during service start-up
     * before any other method, again after a failed attempt, and again when the service's root actor restarts;
     * a new connection replaces the previous one.
     *
     * @return a {@code CompletionStage} that completes once the adapter is ready to serve writes
     * and queries.
     */
    CompletionStage<Void> initialize();

    /**
     * Releases all resources held by the adapter (connection pools, background tasks). Idempotent.
     *
     * @return a {@code CompletionStage} that completes once shutdown is finished.
     */
    CompletionStage<Void> shutdown();

    /**
     * Returns the current health of the adapter. Should be cheap; not necessarily issuing a
     * round-trip to the backend on every call.
     *
     * @return the current health status.
     */
    HealthStatus getHealth();

    /**
     * Checks the health of the adapter against its backend, so that it also reflects an outage after a successful
     * {@link #initialize}. Defaults to {@link #getHealth()}.
     *
     * @return a {@code CompletionStage} with the health status; never completes exceptionally.
     */
    default CompletionStage<HealthStatus> checkHealth() {
        return CompletableFuture.completedFuture(getHealth());
    }

    // --- Ingestion ---

    /**
     * Writes a single data point to the backend.
     *
     * @param dataPoint the data point to write.
     * @return a {@code CompletionStage} that completes once the write is durable.
     * @throws NullPointerException if {@code dataPoint} is {@code null}.
     */
    CompletionStage<Void> write(TimeseriesDataPoint dataPoint);

    /**
     * Writes a batch of data points. Implementations should aim to perform a single round-trip per
     * batch where the backend supports it. The default implementation falls back to looping over
     * {@link #write(TimeseriesDataPoint)} and is therefore correct but unoptimised.
     *
     * @param dataPoints the data points to write. May be empty (no-op).
     * @return a {@code CompletionStage} that completes once all writes are durable.
     * @throws NullPointerException if {@code dataPoints} is {@code null} or contains a {@code null}
     * element.
     */
    default CompletionStage<Void> writeBatch(final List<TimeseriesDataPoint> dataPoints) {
        checkNotNull(dataPoints, "dataPoints");
        CompletionStage<Void> chain = CompletableFuture.completedFuture(null);
        for (final TimeseriesDataPoint dataPoint : dataPoints) {
            checkNotNull(dataPoint, "dataPoint in batch");
            chain = chain.thenCompose(ignored -> write(dataPoint));
        }
        return chain;
    }

    /**
     * Writes a batch of data points, some of which are kept for their own retention. An adapter that keeps data only
     * per namespace ignores {@code retentions}, which the default does; see {@link #supportsPropertyRetention()}.
     *
     * @param dataPoints the data points to write. May be empty (no-op).
     * @param retentions the retention per data point path, already resolved by {@link RetentionTiers#resolve}, so
     * each value is one of the configured tiers or their maximum; a path without an entry is kept as long as the
     * retention of its namespace. Empty when no tiers are configured.
     * @return a {@code CompletionStage} that completes once all writes are durable.
     * @throws NullPointerException if any argument is {@code null}.
     */
    default CompletionStage<Void> writeBatch(final List<TimeseriesDataPoint> dataPoints,
            final Map<JsonPointer, Duration> retentions) {
        checkNotNull(retentions, "retentions");
        return writeBatch(dataPoints);
    }

    /**
     * Whether this adapter keeps each data point for the retention passed to
     * {@link #writeBatch(List, Map)}, independent of its namespace, and returns points of every retention from its
     * reads. An adapter returning {@code true} should pass {@code AbstractPropertyRetentionAdapterIT} of this
     * module's test jar.
     *
     * @return {@code false} by default.
     */
    default boolean supportsPropertyRetention() {
        return false;
    }

    /**
     * How often {@link #deleteExpired()} has to run, for an adapter whose backend does not remove points once their
     * retention has run out. The service then calls it on one instance of the cluster at this interval.
     *
     * @return empty by default: the backend expires points itself.
     */
    default Optional<Duration> getExpiryInterval() {
        return Optional.empty();
    }

    /**
     * Deletes the points whose retention has run out. Must be safe to repeat, and to run on two nodes at once while
     * the calling singleton moves between them.
     *
     * @return a stage completing when the deletion is done, failed only if the whole deletion should be retried soon;
     * does nothing by default.
     */
    default CompletionStage<Void> deleteExpired() {
        return CompletableFuture.completedFuture(null);
    }

    /**
     * Called after {@link #deleteExpired()} or a call of this method failed, instead of repeating the whole
     * deletion: an adapter that remembers what failed may repeat only that. Same contract as
     * {@link #deleteExpired()}.
     *
     * @return a stage completing when done, failed if the retry should be retried; repeats
     * {@link #deleteExpired()} by default.
     */
    default CompletionStage<Void> retryFailedDeletions() {
        return deleteExpired();
    }

    // --- Query ---

    /**
     * Executes a single-Thing timeseries query and returns one result per requested path.
     *
     * @param query the query to execute.
     * @return a {@code CompletionStage} that completes with the per-path results.
     * @throws NullPointerException if {@code query} is {@code null}.
     */
    CompletionStage<List<TimeseriesQueryResult>> query(TimeseriesQuery query);

    /**
     * The universal read primitive: returns the raw, non-gap data points for one series
     * ({@code thingId} + {@code path}) in the half-open time range {@code [from, to)}, ordered
     * ascending by timestamp, up to {@code limit} points.
     * <p>
     * This is the lowest common denominator every timeseries backend can satisfy, and it is what a
     * query planner builds on to compute any operation portably in the shared compute kernel (bucket
     * / aggregate / fill) when the backend cannot push that operation down. An adapter that
     * implements {@code scan} can be driven entirely by the planner; the default throws
     * {@link UnsupportedOperationException} so a backend that only implements the monolithic
     * {@link #query(TimeseriesQuery)} still compiles.
     *
     * @param thingId the Thing whose series to scan.
     * @param path the feature-property pointer identifying the series.
     * @param from the inclusive start of the time range.
     * @param to the exclusive end of the time range.
     * @param limit the maximum number of points to return; a non-positive value means "the adapter's
     * configured ceiling".
     * @return a {@code CompletionStage} completing with the ascending points (never {@code null}).
     * @throws NullPointerException if {@code thingId}, {@code path}, {@code from} or {@code to} is
     * {@code null}.
     * @throws UnsupportedOperationException if this adapter does not implement {@code scan}.
     */
    default CompletionStage<List<TimeseriesDataValue>> scan(final ThingId thingId,
            final JsonPointer path, final Instant from, final Instant to, final int limit) {
        throw new UnsupportedOperationException(
                getClass().getName() + " does not implement scan(...).");
    }

    /**
     * Returns which of the given ranges of one Thing hold at least one data point. The ingest interval asks this for
     * the windows of all properties of a batch at once; ranges of one path do not overlap.
     * <p>
     * The default answers with one {@link #scan} per run of adjacent ranges of a path. An adapter that can answer
     * all ranges with one read should override it.
     *
     * @param thingId the Thing whose series to look at.
     * @param ranges the ranges to look at.
     * @return a {@code CompletionStage} completing with the ranges holding a point, a subset of {@code ranges}.
     * @throws NullPointerException if {@code thingId} or {@code ranges} is {@code null}.
     * @throws UnsupportedOperationException if this adapter implements neither this method nor {@code scan}.
     */
    default CompletionStage<Set<SeriesRange>> occupiedRanges(final ThingId thingId,
            final Collection<SeriesRange> ranges) {
        checkNotNull(thingId, "thingId");
        checkNotNull(ranges, "ranges");
        return SeriesRangeScans.occupiedRanges(this, thingId, ranges);
    }

    /**
     * Executes a cross-Thing aggregation over one namespace, returning one series per
     * {@code (group, path)} combination.
     * <p>
     * Callers must have decided authorization <em>before</em> invoking this: the adapter has no
     * notion of who is asking and stores no authorization state alongside the data points. Access is
     * a statement about the present, whereas data points are historical, so any snapshot of grants
     * taken at ingest time would be wrong in at least one direction (a later grant would hide
     * history; a revoke would keep leaking it). Keeping enforcement out of the adapter also means a
     * new backend never re-implements it.
     * <p>
     * The default throws {@link UnsupportedOperationException} so a backend that predates cross-Thing
     * support still compiles; adapters advertise support via
     * {@link Capabilities#supportsNativeCrossThingQuery()}.
     *
     * @param query the cross-Thing query.
     * @param permittedThingsPerPath the Things the caller may read, <b>per path</b>. Permission is
     * path-granular — a subject may hold {@code READ_TS} on one requested property and not another,
     * so a Thing can legitimately contribute to one path's series and be withheld from another's.
     * <p>
     * Contract, and it is fail-closed by design:
     * <ul>
     *   <li>The map is <b>required</b>. There is deliberately no "unrestricted" sentinel: a value
     *   meaning "skip filtering" is an authorization bypass one {@code null} away, and the caller
     *   that used to pass it has been removed for exactly that reason. An adapter that wants to
     *   serve a namespace-wide grant receives every Thing explicitly enumerated per path.</li>
     *   <li>A path maps to the Things permitted for <em>that</em> path. A path that is
     *   <b>absent</b> from the map, or maps to an <b>empty</b> collection, contributes
     *   <b>nothing</b> — implementations must never read an absent entry as "unrestricted".</li>
     *   <li>If no path has any permitted Thing, the result must be empty rather than an
     *   unfiltered scan.</li>
     * </ul>
     * @return a {@code CompletionStage} completing with one result per {@code (group, path)}.
     * @throws NullPointerException if {@code query} or {@code permittedThingsPerPath} is {@code null}.
     * @throws UnsupportedOperationException if this adapter does not implement cross-Thing queries.
     */
    default CompletionStage<List<AggregatedTimeseriesResult>> queryCrossThing(
            final CrossThingTimeseriesQuery query,
            final Map<JsonPointer, Collection<ThingId>> permittedThingsPerPath) {

        throw new UnsupportedOperationException(
                getClass().getName() + " does not implement queryCrossThing(...).");
    }

    /**
     * Returns, <b>per requested path</b>, the distinct Things that have at least one data point
     * matching the given cross-Thing query's namespace, time range and tag filters.
     * <p>
     * Grouped per path rather than flattened because permission is path-granular: knowing which
     * {@code (Thing, path)} combinations actually carry data is what lets the caller report exactly
     * which of them were withheld, instead of counting a Thing as "excluded" from a path it would
     * have contributed nothing to anyway.
     * <p>
     * This exists so authorization can be decided per contributing Thing <em>before</em> any values
     * are aggregated. A namespace-wide grant does not imply every Thing grants: policy entries
     * injected from a namespace root are merged <em>additively</em>, so a Thing's own policy may still
     * revoke the permission, and a revoke wins. Aggregating first and filtering afterwards is not an
     * option — once values are folded into a bucket average, one Thing's contribution cannot be
     * subtracted back out.
     * <p>
     * The result set is bounded by the <em>query's</em> selectivity rather than by the namespace's
     * size: a one-hour window over a single property returns only the Things active in that hour.
     *
     * @param query the cross-Thing query whose filters scope the lookup.
     * @param limit the maximum number of <em>distinct</em> Thing IDs across all paths. Implementations
     * must allow at most {@code limit + 1} distinct Things through so the caller can distinguish
     * "exactly at the ceiling" from "more than the ceiling" and fail loudly instead of silently
     * verifying a truncated set.
     * @return a {@code CompletionStage} completing with path &rarr; contributing Thing IDs. Paths with
     * no matching data may be omitted.
     * @throws NullPointerException if {@code query} is {@code null}.
     * @throws UnsupportedOperationException if this adapter does not implement the lookup.
     */
    default CompletionStage<Map<JsonPointer, List<ThingId>>> discoverContributors(
            final CrossThingTimeseriesQuery query, final int limit) {

        throw new UnsupportedOperationException(
                getClass().getName() + " does not implement discoverContributors(...).");
    }

    /**
     * Returns how long the data points of a namespace are kept. A point older than that is removed shortly after it
     * is written, so the write API refuses it instead of acknowledging data that is about to disappear. An adapter that
     * supports per-property retention must report it: empty counts as unlimited when a requested retention is capped.
     *
     * @param namespace the Thing namespace.
     * @return the retention, or empty when points of the namespace do not expire or the adapter does not report it.
     */
    default Optional<Duration> getRetention(final String namespace) {
        return Optional.empty();
    }

    /**
     * Loads the adapter configured at {@code ditto.extensions.timeseries-adapter}.
     *
     * @param actorSystem the actor system the adapter belongs to.
     * @param config the {@code ditto.extensions} config.
     * @return the adapter.
     */
    static TimeseriesAdapter get(final ActorSystem actorSystem, final Config config) {
        checkNotNull(actorSystem, "actorSystem");
        checkNotNull(config, "config");
        final var extensionIdConfig = ExtensionId.computeConfig(config);
        return DittoExtensionIds.get(actorSystem)
                .computeIfAbsent(extensionIdConfig, ExtensionId::new)
                .get(actorSystem);
    }

    /**
     * ID of the {@code timeseries-adapter} extension.
     */
    final class ExtensionId extends DittoExtensionPoint.ExtensionId<TimeseriesAdapter> {

        private static final String CONFIG_KEY = "timeseries-adapter";

        private ExtensionId(final ExtensionIdConfig<TimeseriesAdapter> extensionIdConfig) {
            super(extensionIdConfig);
        }

        static ExtensionIdConfig<TimeseriesAdapter> computeConfig(final Config config) {
            return ExtensionIdConfig.of(TimeseriesAdapter.class, config, CONFIG_KEY);
        }

        @Override
        protected String getConfigKey() {
            return CONFIG_KEY;
        }

    }

}
