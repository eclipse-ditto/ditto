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
package org.eclipse.ditto.timeseries.service.handlers;

import static org.eclipse.ditto.base.model.common.ConditionChecker.checkNotNull;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import javax.annotation.Nullable;

import org.apache.pekko.actor.AbstractActorWithTimers;
import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.Props;
import org.apache.pekko.actor.ReceiveTimeout;
import org.apache.pekko.cluster.sharding.ShardRegion;
import org.apache.pekko.pattern.Patterns;
import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.exceptions.DittoInternalErrorException;
import org.eclipse.ditto.base.model.exceptions.DittoRuntimeException;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.signals.FeatureToggle;
import org.eclipse.ditto.internal.utils.cluster.StopShardedActor;
import org.eclipse.ditto.internal.utils.metrics.DittoMetrics;
import org.eclipse.ditto.internal.utils.metrics.instruments.counter.Counter;
import org.eclipse.ditto.internal.utils.pekko.logging.DittoDiagnosticLoggingAdapter;
import org.eclipse.ditto.internal.utils.pekko.logging.DittoLoggerFactory;
import org.eclipse.ditto.internal.utils.pekko.logging.ThreadSafeDittoLogger;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonFieldSelector;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonRuntimeException;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcerProvider;
import org.eclipse.ditto.policies.model.PoliciesResourceType;
import org.eclipse.ditto.policies.model.Permissions;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.ResourceKey;
import org.eclipse.ditto.policies.model.enforcers.Enforcer;
import org.eclipse.ditto.things.api.Permission;
import org.eclipse.ditto.things.api.commands.sudo.SudoRetrieveThing;
import org.eclipse.ditto.things.api.commands.sudo.SudoRetrieveThingResponse;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingNotModifiableException;
import org.eclipse.ditto.timeseries.api.RetentionTiers;
import org.eclipse.ditto.timeseries.api.SeriesRange;
import org.eclipse.ditto.timeseries.api.TimeseriesAdapter;
import org.eclipse.ditto.timeseries.api.TimeseriesQueryPlanner;
import org.eclipse.ditto.timeseries.api.commands.IngestDataPoints;
import org.eclipse.ditto.timeseries.api.commands.IngestDataPointsResponse;
import org.eclipse.ditto.timeseries.api.compute.TimeseriesComputeKernel;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.eclipse.ditto.timeseries.model.TimeseriesDataInvalidException;
import org.eclipse.ditto.timeseries.model.TimeseriesDataSeries;
import org.eclipse.ditto.timeseries.model.TimeseriesDataValue;
import org.eclipse.ditto.timeseries.model.TimeseriesQuery;
import org.eclipse.ditto.timeseries.model.TimeseriesQueryResult;
import org.eclipse.ditto.timeseries.model.TimeseriesResultMeta;
import org.eclipse.ditto.timeseries.model.signals.commands.RetrieveTimeseries;
import org.eclipse.ditto.timeseries.model.signals.commands.RetrieveTimeseriesResponse;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesData;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesDataResponse;

/**
 * Per-Thing sharded entity that forwards each {@link IngestDataPoints} batch to the
 * configured {@link TimeseriesAdapter}, serves {@link RetrieveTimeseries} reads and
 * {@link ModifyTimeseriesData} for the same Thing.
 *
 * <h2>No Pekko Persistence</h2>
 * Unlike {@code ThingPersistenceActor}, this actor has no entity state that evolves over
 * events: the durable truth is the MongoDB Time Series collection itself. The publisher
 * ({@code TimeseriesIngestPublisher}) already retries failed batches with bounded
 * {@code MAX_ATTEMPTS}, which covers the same crash window an event-sourced journal
 * would have protected. Pekko Persistence was therefore intentionally dropped to avoid
 * paying an extra MongoDB write per batch plus snapshot churn for redundant protection.
 *
 * <h2>Write path</h2>
 * <ol>
 *   <li>Receive {@link IngestDataPoints}. If empty, ack immediately without calling the
 *       adapter.</li>
 *   <li>If the {@code correlation-id} is in the {@link #recentlyApplied} ring, the batch
 *       was already written; ack idempotently (covers the race where the publisher's
 *       ask times out at 5s but our adapter write completed in the same tick).</li>
 *   <li>If the {@code correlation-id} is already in {@link #liveSenders}, a write is
 *       in flight for that batch; replace the sender reference so the eventual reply
 *       reaches the most recent retry, but do not start a second write.</li>
 *   <li>Otherwise register the sender and call {@code adapter.writeBatch}.</li>
 *   <li>On {@code writeBatch} success: ack the sender, record the correlation-id in
 *       {@link #recentlyApplied}, and clear the live-sender entry.</li>
 *   <li>On {@code writeBatch} failure: clear the live-sender entry and reply with a
 *       {@link DittoInternalErrorException}; the publisher's retry timer fires and re-asks with the
 *       same correlation-id. A batch the adapter rejects as invalid is acknowledged instead.</li>
 * </ol>
 *
 * <h2>Idempotency window — and its limit</h2>
 * The bounded {@link #recentlyApplied} LRU is the only dedup of retried batches, and it
 * covers the duplicate-on-success window only within the current actor lifetime. After passivation
 * or actor restart the ring is empty, so a duplicate retry that lands across a restart can produce
 * one duplicate row in the time-series collection.
 * <p>
 * There is deliberately no adapter-side fallback. A MongoDB Time Series collection does not accept
 * a unique index on measurement fields, so a {@code (thingId, path, timestamp)} uniqueness
 * constraint is not expressible there, and a read-before-write on the ingest hot path would cost
 * more than the duplicates it prevents. Delivery is therefore <b>at-least-once</b>, and a duplicate
 * point skews {@code avg}, {@code sum} and {@code count} for the bucket it lands in.
 * <p>
 * Sizing is the mitigation: {@link #APPLIED_RING_CAPACITY} entries per Thing must exceed the number
 * of distinct batches one Thing can produce inside the publisher's retry window
 * (with the default retry config about two and a half minutes: the backoff plus one ask-timeout per
 * attempt). At 1024 entries that is roughly 7 writes/second for a single Thing — well above any
 * expected device rate. Raise it before onboarding a device class that writes faster than that, or
 * when raising the things service's {@code ingest-retry} settings.
 *
 * <h2>Ingest interval</h2>
 * A batch may declare an ingest interval for some paths ({@link IngestDataPoints#getIngestIntervals()}): of the
 * points of such a path whose time falls into one window of that length, aligned like the buckets of a read with that
 * step ({@link TimeseriesComputeKernel#bucketStart}), only the first stored one is kept. The actor remembers the
 * windows it stored per path and asks the adapter with one {@link TimeseriesAdapter#occupiedRanges} call, for the
 * windows of all paths of a batch at once, whether any other window already holds a point, except for windows newer
 * than one it decided while it was current. Batches are decided in order: a batch waits while a lookup runs or while
 * a write of one of its windows is still in flight. A failed lookup, or an adapter without {@code scan}, keeps the
 * point. A failed write forgets its windows, so the next point of them is looked up again.
 *
 * <h2>Retention per property</h2>
 * The retentions a batch requests ({@link IngestDataPoints#getRetentions()}) are resolved with the configured
 * {@link RetentionTiers} and the namespace retention before they reach the adapter; without tiers none is passed.
 *
 * <h2>Read path</h2>
 * Co-located on the same per-Thing entity so the edge forwarder can route
 * {@link RetrieveTimeseries} via the timeseries shard region with
 * {@code AskWithRetryCommandForwarder} (same shape as {@code forwardToThings}). The
 * read path resolves the Thing's policy id via {@link SudoRetrieveThing}, loads the
 * cached enforcer, verifies the configured permission on every requested path, then
 * asks the adapter for results. Authorization failures surface as
 * {@link ThingNotAccessibleException} (404-not-403).
 *
 * <h2>Passivation and shard hand-off</h2>
 * The actor passivates after {@value #PASSIVATION_TIMEOUT_SECONDS}s of idle. On passivation and on a shard
 * hand-off it stops once its in-flight writes are acknowledged, at the latest after the configured shutdown
 * timeout. Cluster sharding re-creates it, with an empty idempotency window, on the next message for this Thing.
 */
public final class TimeseriesIngestActor extends AbstractActorWithTimers {

    /**
     * Thread-safe logger for the read path: the enforcement chain
     * ({@code Patterns.ask(thingsShardRegion, ...)}, {@code policyEnforcerProvider.getPolicyEnforcer(...)},
     * {@code adapter.query(...)}) executes on stages off the actor's mailbox thread, so any log
     * statement reached from one of those callbacks must use a thread-safe logger rather than
     * the inherited single-threaded {@code log} ({@code DittoDiagnosticLoggingAdapter}). The
     * inherited {@code log} is still used for on-actor-thread call sites (receive handlers)
     * where its MDC integration is helpful.
     */
    private static final ThreadSafeDittoLogger LOGGER =
            DittoLoggerFactory.getThreadSafeLogger(TimeseriesIngestActor.class);

    /**
     * Idle period before the entity passivates. Cluster sharding re-creates it on the
     * next inbound message, so passivation is a memory hint, not a correctness
     * concern.
     */
    static final long PASSIVATION_TIMEOUT_SECONDS = 300;

    public static final Duration DEFAULT_SHUTDOWN_TIMEOUT = Duration.ofSeconds(12);

    /**
     * Counter incremented every time {@code adapter.writeBatch} fails for a batch. Visible
     * in the Kamon dashboard as {@code timeseries_ingest_write_failed} so a struggling
     * MongoDB backend (write concern timeouts, replica unavailability) produces a
     * monitorable signal rather than just a WARN log per failure.
     */
    private static final Counter WRITE_FAILURES =
            DittoMetrics.counter("timeseries_ingest_write_failed");

    /**
     * Kamon {@code timeseries_ingest_rejected} — batches the adapter refused as invalid (an
     * {@link IllegalArgumentException}, e.g. a non-finite number). They are acknowledged rather
     * than failed, because retrying them cannot succeed.
     */
    private static final Counter REJECTED_BATCHES =
            DittoMetrics.counter("timeseries_ingest_rejected");

    /** Kamon {@code timeseries_ingest_sampled_out} — points not stored because their window already holds one. */
    private static final Counter SAMPLED_OUT = DittoMetrics.counter("timeseries_ingest_sampled_out");

    /** Kamon {@code timeseries_ingest_window_lookup_failures} — lookups that failed, so their point was kept. */
    private static final Counter LOOKUP_FAILURES = DittoMetrics.counter("timeseries_ingest_window_lookup_failures");

    /** Kamon {@code timeseries_ingest_retention_capped} — requested retentions longer than the maximum. */
    private static final Counter RETENTIONS_CAPPED = DittoMetrics.counter("timeseries_ingest_retention_capped");

    /** Below the publisher's ask timeout, so a slow lookup does not make it retry the batch. */
    private static final Duration WINDOW_LOOKUP_TIMEOUT = Duration.ofSeconds(4);

    /** Windows looked up with one {@link TimeseriesAdapter#occupiedRanges} call. */
    private static final int WINDOWS_PER_LOOKUP = 256;

    /**
     * Bound on the in-memory ring of recently-applied correlation-ids. Sized for the
     * publisher's default retry window: it can re-ask up to ~150 s after the original send. At 1024
     * entries the ring covers ~7 sustained events/sec for that whole window, which exceeds
     * realistic IoT workloads. The memory cost is bounded: ~1024 × (UUID-string + Boolean)
     * ≈ ~100 KB per entity.
     * <p>
     * If an entity sustains a higher rate than that, retries arriving after the entry has
     * been evicted fall through to a fresh {@code triggerWrite}, producing one duplicate
     * row in MongoDB for the affected batch. Cross-passivation duplicates have the same
     * effect. Both are accepted: see the class javadoc for why no adapter-side dedup backs
     * this up, and raise this bound before onboarding a faster-writing device class.
     */
    private static final int APPLIED_RING_CAPACITY = 1024;

    /**
     * Stored windows remembered per path with an ingest interval, so a late point for one of them needs no lookup.
     * Older windows are looked up again.
     */
    private static final int STORED_WINDOWS_PER_PATH = 64;

    /**
     * Timeout for the {@link SudoRetrieveThing} ask. Kept conservative: this is an in-cluster
     * request to a sharded actor that should respond promptly; longer timeouts only mask issues.
     */
    private static final Duration THING_LOOKUP_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration MAX_FUTURE_SKEW = Duration.ofMinutes(1);

    private static final JsonFieldSelector POLICY_ID_SELECTOR =
            JsonFactory.newFieldSelector(Thing.JsonFields.POLICY_ID);

    private final DittoDiagnosticLoggingAdapter log =
            DittoLoggerFactory.getDiagnosticLoggingAdapter(this);

    private final TimeseriesAdapter adapter;
    private final TimeseriesQueryPlanner queryPlanner;
    private final ThingId thingId;

    /** Things-shard proxy used by the read path to resolve the thing's policyId via SudoRetrieveThing. */
    @Nullable private final ActorRef thingsShardRegion;
    /** Provider of the (cached) policy enforcer used to check the configured read-permission. */
    @Nullable private final PolicyEnforcerProvider policyEnforcerProvider;
    /**
     * When {@code false} (default, strict): the per-path enforcement check requires
     * {@link Permission#READ_TS}. When {@code true} (simplified mode): the check requires
     * {@link Permission#READ} on the resource instead. Two-mode contract — see
     * {@code TimeseriesRootActor.SIMPLIFIED_READ_PERMISSION_CONFIG_PATH}.
     */
    private final boolean simplifiedReadPermission;

    /**
     * Senders awaiting acks for in-flight adapter writes, keyed by correlation-id. A
     * publisher retry that arrives while a write is still in flight replaces the entry
     * (most recent sender wins) rather than triggering a second write.
     */
    private final Map<String, ActorRef> liveSenders = new HashMap<>();
    private int apiWritesInFlight;

    private final Map<JsonPointer, PathWindows> windowsByPath = new HashMap<>();
    private final Map<String, Set<Window>> windowsOfWrites = new HashMap<>();
    private final Deque<WaitingIngest> waitingIngests = new ArrayDeque<>();
    private boolean windowLookupInFlight;
    private boolean scanUnsupported;
    private final RetentionTiers retentionTiers;

    private final Duration shutdownTimeout;
    private boolean inCoordinatedShutdown;

    /**
     * Bounded LRU of correlation-ids whose batches have been successfully written during
     * the current actor lifetime. Covers the duplicate-on-success race where the
     * publisher's {@code Patterns.ask} times out before our reply arrives, the publisher
     * retries with the same id, and we'd otherwise issue a second {@code writeBatch}. The
     * ring is in-memory only — across passivation / restart this protection is lost, and
     * nothing downstream closes that window (see the class javadoc).
     */
    private final LinkedHashMap<String, Boolean> recentlyApplied =
            new LinkedHashMap<>(APPLIED_RING_CAPACITY + 1, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(final Map.Entry<String, Boolean> eldest) {
                    return size() > APPLIED_RING_CAPACITY;
                }
            };

    @SuppressWarnings("unused")
    private TimeseriesIngestActor(final TimeseriesAdapter adapter,
            @Nullable final ActorRef thingsShardRegion,
            @Nullable final PolicyEnforcerProvider policyEnforcerProvider,
            final boolean simplifiedReadPermission,
            final Duration shutdownTimeout,
            final RetentionTiers retentionTiers) {
        this.adapter = checkNotNull(adapter, "adapter");
        this.retentionTiers = retentionTiers;
        this.queryPlanner = new TimeseriesQueryPlanner(adapter);
        this.thingsShardRegion = thingsShardRegion;
        this.policyEnforcerProvider = policyEnforcerProvider;
        this.simplifiedReadPermission = simplifiedReadPermission;
        this.shutdownTimeout = shutdownTimeout;
        // The shard-region extractor names entity actors after their entityId (the
        // ThingId). URL-decode because cluster sharding URL-encodes entity names that
        // contain reserved characters.
        this.thingId = ThingId.of(URLDecoder.decode(getSelf().path().name(), StandardCharsets.UTF_8));
    }

    /**
     * Test-only {@code Props} variant that skips authorization (read path returns adapter results
     * directly). Package-private so production wiring cannot reach it; production must use
     * {@link #props(TimeseriesAdapter, ActorRef, PolicyEnforcerProvider, boolean, Duration, RetentionTiers)}, which
     * requires
     * a shard region + enforcer provider and enforces the configured read permission per resource
     * path.
     *
     * @param adapter the timeseries adapter shared by all entities on this node.
     * @return the props.
     */
    static Props propsForTest(final TimeseriesAdapter adapter) {
        return propsForTest(adapter, DEFAULT_SHUTDOWN_TIMEOUT);
    }

    static Props propsForTest(final TimeseriesAdapter adapter, final Duration shutdownTimeout) {
        return propsForTest(adapter, shutdownTimeout, RetentionTiers.disabled());
    }

    static Props propsForTest(final TimeseriesAdapter adapter, final Duration shutdownTimeout,
            final RetentionTiers retentionTiers) {
        return Props.create(TimeseriesIngestActor.class, adapter, null, null, false, shutdownTimeout,
                retentionTiers);
    }

    /**
     * Returns Pekko {@code Props} for the full wiring used in production. The same
     * {@link TimeseriesAdapter} instance is shared across all entities on a node — the SPI
     * contract requires thread-safety, so sharing avoids paying for one MongoDB connection
     * pool per entity.
     *
     * @param adapter the timeseries adapter shared by all entities on this node.
     * @param thingsShardRegion proxy actor for the {@code thing} shard region — used to
     * resolve the requested Thing's policy id via {@link SudoRetrieveThing} during read-path
     * authorization.
     * @param policyEnforcerProvider provider that loads the (cached)
     * {@link PolicyEnforcer} for the Thing's policy id.
     * @param simplifiedReadPermission when {@code false} the per-path enforcement check requires
     * {@link Permission#READ_TS}; when {@code true} the check requires {@link Permission#READ}.
     * @param shutdownTimeout how long a shard hand-off waits for in-flight writes before the actor stops anyway.
     * @param retentionTiers the tiers the retentions WoT models request are resolved with.
     * @return the props.
     */
    public static Props props(final TimeseriesAdapter adapter,
            final ActorRef thingsShardRegion,
            final PolicyEnforcerProvider policyEnforcerProvider,
            final boolean simplifiedReadPermission,
            final Duration shutdownTimeout,
            final RetentionTiers retentionTiers) {
        return Props.create(TimeseriesIngestActor.class,
                adapter,
                checkNotNull(thingsShardRegion, "thingsShardRegion"),
                checkNotNull(policyEnforcerProvider, "policyEnforcerProvider"),
                simplifiedReadPermission,
                checkNotNull(shutdownTimeout, "shutdownTimeout"),
                checkNotNull(retentionTiers, "retentionTiers"));
    }

    @Override
    public void preStart() throws Exception {
        super.preStart();
        getContext().setReceiveTimeout(Duration.ofSeconds(PASSIVATION_TIMEOUT_SECONDS));
    }

    @Override
    public Receive createReceive() {
        return receiveBuilder()
                .match(IngestDataPoints.class, this::handleIngest)
                .match(WindowsLookedUp.class, this::handleWindowsLookedUp)
                .match(RetrieveTimeseries.class, this::handleRetrieveTimeseries)
                .match(ModifyTimeseriesData.class, this::handleModifyTimeseriesData)
                .match(ApiWriteCompleted.class, this::handleApiWriteCompleted)
                .match(WriteCompleted.class, msg -> {
                    handleWriteCompleted(msg);
                    requeueStopIfWritesDone();
                })
                .match(ReceiveTimeout.class, t -> maybePassivate())
                .match(StopShardedActor.class, this::stopShardedActor)
                .matchEquals(Control.SHUTDOWN_TIMEOUT, this::shutdownTimeoutReached)
                .build();
    }

    private void handleIngest(final IngestDataPoints command) {
        if (command.getDataPoints().isEmpty()) {
            // Empty batch is a no-op — ack without touching the adapter (can happen if
            // the publisher's WoT logic produces an empty result list).
            getSender().tell(IngestDataPointsResponse.of(thingId, command.getDittoHeaders()), getSelf());
            return;
        }

        final String corrId = correlationIdOf(command);
        if (recentlyApplied.containsKey(corrId)) {
            // Duplicate retry landing after we already wrote + acked this batch — the
            // publisher's ask must have raced with the response. Ack idempotently
            // without re-writing.
            getSender().tell(IngestDataPointsResponse.of(thingId, command.getDittoHeaders()), getSelf());
            return;
        }

        if (liveSenders.containsKey(corrId)) {
            // Retry while the original write is still in flight — keep one writeBatch
            // call open and ack the most recent retry when it completes.
            liveSenders.put(corrId, getSender());
            return;
        }

        liveSenders.put(corrId, getSender());
        waitingIngests.add(new WaitingIngest(corrId, command));
        startWaitingIngests();
    }

    private void startWaitingIngests() {
        while (!windowLookupInFlight && !waitingIngests.isEmpty() &&
                !waitsForWrite(waitingIngests.peek().command())) {
            final WaitingIngest next = waitingIngests.poll();
            startIngest(next.correlationId(), next.command());
        }
    }

    private boolean waitsForWrite(final IngestDataPoints command) {
        if (command.getIngestIntervals().isEmpty() || windowsOfWrites.isEmpty()) {
            return false;
        }
        return command.getDataPoints().stream()
                .map(dataPoint -> windowOf(dataPoint, command))
                .anyMatch(window -> window != null &&
                        windowsOfWrites.values().stream().anyMatch(windows -> windows.contains(window)));
    }

    private void startIngest(final String correlationId, final IngestDataPoints command) {
        if (command.getIngestIntervals().isEmpty()) {
            triggerWrite(correlationId, command.getDataPoints(), command);
            return;
        }
        final Set<Window> unknown = new LinkedHashSet<>();
        for (final TimeseriesDataPoint dataPoint : command.getDataPoints()) {
            final Window window = windowOf(dataPoint, command);
            if (window != null && !pathWindows(window).isKnown(window.start())) {
                unknown.add(window);
            }
        }
        if (unknown.isEmpty() || scanUnsupported) {
            sampleAndWrite(correlationId, command, Set.of());
            return;
        }
        final List<Window> windows = List.copyOf(unknown);
        final List<CompletableFuture<Set<Window>>> lookups = new ArrayList<>();
        final AtomicInteger failures = new AtomicInteger();
        for (int i = 0; i < windows.size(); i += WINDOWS_PER_LOOKUP) {
            final List<Window> chunk = windows.subList(i, Math.min(windows.size(), i + WINDOWS_PER_LOOKUP));
            try {
                lookups.add(occupiedWindows(adapter, thingId, chunk, failures));
            } catch (final UnsupportedOperationException e) {
                scanUnsupported = true;
                LOGGER.info("The timeseries adapter does not implement scan, so points of an ingest interval are " +
                        "stored without looking up their window: {}", e.getMessage());
                sampleAndWrite(correlationId, command, Set.of());
                return;
            }
        }
        windowLookupInFlight = true;
        final ActorRef self = getSelf();
        final ThingId id = thingId;
        CompletableFuture.allOf(lookups.toArray(CompletableFuture[]::new)).whenComplete((ignored, error) -> {
            final Set<Window> occupied = new HashSet<>();
            lookups.forEach(lookup -> occupied.addAll(lookup.getNow(Set.of())));
            if (failures.get() > 0) {
                LOGGER.warn("Could not look up <{}> of <{}> window lookups of thing <{}>, keeping their points.",
                        failures.get(), lookups.size(), id);
            }
            self.tell(new WindowsLookedUp(correlationId, command, occupied), self);
        });
    }

    /**
     * Looks up which of the {@code windows}, of any paths, already hold a point, with one
     * {@link TimeseriesAdapter#occupiedRanges} call. A failed lookup counts in {@code failures} and is treated as
     * empty.
     *
     * @throws UnsupportedOperationException if the adapter implements neither {@code occupiedRanges} nor {@code scan}.
     */
    private static CompletableFuture<Set<Window>> occupiedWindows(final TimeseriesAdapter adapter,
            final ThingId thingId, final List<Window> windows, final AtomicInteger failures) {

        final Map<SeriesRange, Window> byRange = new LinkedHashMap<>();
        windows.forEach(window -> byRange.put(new SeriesRange(window.path(), window.start(), window.end()), window));
        CompletableFuture<Set<SeriesRange>> lookup;
        try {
            lookup = adapter.occupiedRanges(thingId, List.copyOf(byRange.keySet()))
                    .toCompletableFuture()
                    .orTimeout(WINDOW_LOOKUP_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (final UnsupportedOperationException e) {
            throw e;
        } catch (final RuntimeException e) {
            lookup = CompletableFuture.failedFuture(e);
        }
        return lookup.thenApply(ranges -> {
            final Set<Window> occupied = new HashSet<>();
            for (final SeriesRange range : ranges) {
                final Window window = byRange.get(range);
                if (window != null) {
                    occupied.add(window);
                }
            }
            return occupied;
        }).exceptionally(error -> {
            LOOKUP_FAILURES.increment();
            failures.incrementAndGet();
            return Set.of();
        });
    }

    private void handleWindowsLookedUp(final WindowsLookedUp msg) {
        windowLookupInFlight = false;
        sampleAndWrite(msg.correlationId(), msg.command(), msg.occupied());
        startWaitingIngests();
    }

    private void sampleAndWrite(final String correlationId, final IngestDataPoints command,
            final Set<Window> occupied) {

        final Instant now = Instant.now();
        final List<TimeseriesDataPoint> byTime = command.getDataPoints().stream()
                .sorted(Comparator.comparing(TimeseriesDataPoint::getTimestamp))
                .toList();
        occupied.forEach(window -> pathWindows(window).remember(window.start()));
        final Set<Window> filled = new HashSet<>(occupied);
        final Set<Window> stored = new HashSet<>();
        final List<TimeseriesDataPoint> toWrite = new ArrayList<>();
        for (final TimeseriesDataPoint dataPoint : byTime) {
            final Window window = windowOf(dataPoint, command);
            if (window == null) {
                toWrite.add(dataPoint);
            } else {
                final PathWindows pathWindows = pathWindows(window);
                pathWindows.decided(window, now);
                if (!pathWindows.isStored(window.start()) && filled.add(window)) {
                    toWrite.add(dataPoint);
                    stored.add(window);
                    pathWindows.remember(window.start());
                }
            }
        }
        SAMPLED_OUT.increment(byTime.size() - toWrite.size());
        if (toWrite.isEmpty()) {
            recentlyApplied.put(correlationId, Boolean.TRUE);
            final ActorRef sender = liveSenders.remove(correlationId);
            if (sender != null) {
                sender.tell(IngestDataPointsResponse.of(thingId, command.getDittoHeaders()), getSelf());
            }
            requeueStopIfWritesDone();
            return;
        }
        if (!stored.isEmpty()) {
            windowsOfWrites.put(correlationId, stored);
        }
        triggerWrite(correlationId, toWrite, command);
    }

    private PathWindows pathWindows(final Window window) {
        final PathWindows existing = windowsByPath.get(window.path());
        if (existing != null && existing.interval.equals(window.interval())) {
            return existing;
        }
        final PathWindows created = new PathWindows(window.interval());
        windowsByPath.put(window.path(), created);
        return created;
    }

    @Nullable
    private static Window windowOf(final TimeseriesDataPoint dataPoint, final IngestDataPoints command) {
        final Duration interval = command.getIngestIntervals().get(dataPoint.getPath());
        if (interval == null) {
            return null;
        }
        final Instant start = TimeseriesComputeKernel.bucketStart(dataPoint.getTimestamp(), interval, null);
        return new Window(dataPoint.getPath(), interval, start, start.plus(interval));
    }

    private void forgetWindowsOf(final String correlationId) {
        final Set<Window> windows = windowsOfWrites.remove(correlationId);
        if (windows != null) {
            windows.forEach(window -> {
                final PathWindows pathWindows = windowsByPath.get(window.path());
                if (pathWindows != null && pathWindows.interval.equals(window.interval())) {
                    pathWindows.forget(window.start());
                }
            });
        }
    }

    private Map<JsonPointer, Duration> resolveRetentions(final IngestDataPoints command,
            final List<TimeseriesDataPoint> dataPoints) {

        if (!retentionTiers.isEnabled() || command.getRetentions().isEmpty()) {
            return Map.of();
        }
        @Nullable final Duration namespaceRetention = adapter.getRetention(thingId.getNamespace()).orElse(null);
        final Map<JsonPointer, Duration> resolved = new HashMap<>();
        command.getRetentions().forEach((path, requested) -> {
            final long written = dataPoints.stream().filter(point -> point.getPath().equals(path)).count();
            if (written > 0 && retentionTiers.isCapped(requested)) {
                RETENTIONS_CAPPED.increment(written);
                log.withCorrelationId(command)
                        .debug("The retention <{}> requested for <{}> is longer than max-property-retention <{}>.",
                                requested, path, retentionTiers.getMaxPropertyRetention());
            }
            retentionTiers.resolve(requested, namespaceRetention).ifPresent(retention -> resolved.put(path, retention));
        });
        return resolved;
    }

    private void triggerWrite(final String correlationId, final List<TimeseriesDataPoint> dataPoints,
            final IngestDataPoints command) {
        // Capture everything locally so the CompletionStage callback doesn't
        // close over actor state (which is forbidden by Ditto's actor-concurrency rules).
        final DittoHeaders headers = command.getDittoHeaders();
        final ActorRef self = getSelf();
        CompletionStage<Void> write;
        try {
            write = adapter.writeBatch(dataPoints, resolveRetentions(command, dataPoints));
        } catch (final RuntimeException e) {
            write = CompletableFuture.failedFuture(e);
        }
        write.whenComplete((ignored, throwable) ->
                self.tell(new WriteCompleted(correlationId, headers, throwable), self));
    }

    private void handleWriteCompleted(final WriteCompleted msg) {
        final ActorRef sender = liveSenders.remove(msg.correlationId());
        if (msg.failure() == null) {
            windowsOfWrites.remove(msg.correlationId());
        } else {
            forgetWindowsOf(msg.correlationId());
        }
        startWaitingIngests();
        if (msg.failure() != null) {
            final Throwable cause = unwrap(msg.failure());
            if (cause instanceof IllegalArgumentException) {
                REJECTED_BATCHES.increment();
                log.withCorrelationId(msg.headers())
                        .warning("Rejected data points for thing <{}>: {}", thingId, cause.getMessage());
                recentlyApplied.put(msg.correlationId(), Boolean.TRUE);
                if (sender != null) {
                    sender.tell(IngestDataPointsResponse.of(thingId, msg.headers()), getSelf());
                }
                return;
            }
            WRITE_FAILURES.increment();
            log.withCorrelationId(msg.headers())
                    .warning("Failed to persist data points for thing <{}>: {}", thingId, cause.getMessage());
            if (sender != null) {
                // The adapter's exception (e.g. the IoTDB client's) is not meant to cross the cluster.
                sender.tell(DittoInternalErrorException.newBuilder().dittoHeaders(msg.headers()).build(), getSelf());
            }
            return;
        }
        recentlyApplied.put(msg.correlationId(), Boolean.TRUE);
        if (sender != null) {
            sender.tell(IngestDataPointsResponse.of(thingId, msg.headers()), getSelf());
        }
    }

    private boolean writesInFlight() {
        return !liveSenders.isEmpty() || apiWritesInFlight > 0;
    }

    private void stopShardedActor(final StopShardedActor trigger) {
        if (!writesInFlight()) {
            log.debug("Stopping: no writes in flight.");
            getContext().stop(getSelf());
        } else {
            if (!inCoordinatedShutdown) {
                // start the timer only once, so that further stop messages cannot push the deadline out
                inCoordinatedShutdown = true;
                getTimers().startSingleTimer(Control.SHUTDOWN_TIMEOUT, Control.SHUTDOWN_TIMEOUT, shutdownTimeout);
            }
            log.debug("Waiting for <{}> writes before stopping", liveSenders.size() + apiWritesInFlight);
        }
    }

    private void requeueStopIfWritesDone() {
        if (inCoordinatedShutdown && !writesInFlight()) {
            // messages queued behind the completed write are processed before the stop
            getSelf().tell(new StopShardedActor(), ActorRef.noSender());
        }
    }

    private void shutdownTimeoutReached(final Control trigger) {
        log.warning("Shutdown timeout <{}> reached; aborting <{}> writes for thing <{}>, stopping myself",
                shutdownTimeout, liveSenders.size() + apiWritesInFlight, thingId);
        getContext().stop(getSelf());
    }

    private void maybePassivate() {
        if (inCoordinatedShutdown) {
            return;
        }
        getContext().cancelReceiveTimeout();
        // Not PoisonPill: a batch ahead of the stop message in the mailbox still starts a write, which
        // stopShardedActor() lets finish.
        getContext().getParent().tell(new ShardRegion.Passivate(new StopShardedActor()), getSelf());
    }

    private static String correlationIdOf(final IngestDataPoints command) {
        // Synthetic correlation-id when the publisher (or a test) didn't set one.
        // Unique-per-message so two batches without an id don't collide in the
        // in-flight map.
        return command.getDittoHeaders().getCorrelationId().orElseGet(() -> UUID.randomUUID().toString());
    }

    @Nullable
    private static Throwable unwrap(@Nullable final Throwable throwable) {
        if (throwable instanceof CompletionException ce && ce.getCause() != null) {
            return ce.getCause();
        }
        return throwable;
    }

    // ---------------------------------------------------------------------------------------------
    // Read path: RetrieveTimeseries — resolve the policyId, verify the configured permission on each
    // requested path, then ask the adapter.
    // ---------------------------------------------------------------------------------------------

    private void handleRetrieveTimeseries(final RetrieveTimeseries command) {
        // Capture sender BEFORE any asynchronous call — getSender() inside an async callback
        // returns the wrong reference (or none) once the call completes.
        final ActorRef sender = getSender();
        final CompletionStage<Object> future = authorizeAndQuery(command);
        Patterns.pipe(future, getContext().getDispatcher()).to(sender);
    }

    private CompletionStage<Object> authorizeAndQuery(final RetrieveTimeseries command) {
        // Single error-handling boundary: enforcement or adapter errors both surface through
        // toFailure() as a DittoRuntimeException, so the gateway maps them to the right HTTP envelope.
        final CompletionStage<Object> stage =
                (thingsShardRegion == null || policyEnforcerProvider == null)
                        // Test-only path: no enforcement wired, run the adapter directly.
                        ? runAdapterQuery(command, command.getQuery().getPaths(), null)
                        : enforce(command).thenCompose(access ->
                                runAdapterQuery(command, access.paths(), access.enforcerWithContext()));
        return stage.exceptionally(throwable -> toFailure(command, throwable));
    }

    private CompletionStage<Object> runAdapterQuery(final RetrieveTimeseries command,
            final List<JsonPointer> permittedPaths, @Nullable final EnforcerWithContext tagReader) {
        // The planner delegates to the adapter or drives scan + kernel, identically either way.
        // Narrowed to the readable subset so no unreadable path is ever scanned.
        final TimeseriesQuery query = permittedPaths.size() == command.getQuery().getPaths().size()
                ? command.getQuery()
                : command.getQuery().withPaths(permittedPaths);
        return queryPlanner.execute(query)
                .thenApply(results -> RetrieveTimeseriesResponse.of(command.getEntityId(),
                        tagReader == null ? results : withReadableTags(results, tagReader),
                        command.getDittoHeaders()));
    }

    /**
     * Drops each returned tag whose field the caller may not READ: a tag records a Thing field, and its value is that
     * field's value at ingest.
     */
    private static List<TimeseriesQueryResult> withReadableTags(final List<TimeseriesQueryResult> results,
            final EnforcerWithContext enforcerWithContext) {

        final Permissions read = Permissions.newInstance(Permission.READ);
        final List<TimeseriesQueryResult> filtered = new ArrayList<>(results.size());
        for (final TimeseriesQueryResult result : results) {
            final TimeseriesResultMeta meta = result.getMeta();
            final Map<String, JsonValue> readable = new LinkedHashMap<>();
            meta.getTags().forEach((key, value) -> {
                if (isReadableTag(key, enforcerWithContext, read)) {
                    readable.put(key, value);
                }
            });
            filtered.add(readable.size() == meta.getTags().size()
                    ? result
                    : TimeseriesQueryResult.of(result.getThingId(), result.getPath(), result.getQuery(),
                            TimeseriesResultMeta.of(meta.getCount(), meta.getUnit().orElse(null), meta.getDataType(),
                                    readable, meta.getHasMore().orElse(null), meta.getNextCursor().orElse(null)),
                            result.getData()));
        }
        return filtered;
    }

    private static boolean isReadableTag(final String key, final EnforcerWithContext enforcerWithContext,
            final Permissions read) {

        final JsonPointer field;
        try {
            field = tagField(key);
        } catch (final JsonRuntimeException e) {
            return false;
        }
        return enforcerWithContext.enforcer.hasUnrestrictedPermissions(PoliciesResourceType.thingResource(field),
                enforcerWithContext.authorizationContext, read);
    }

    private static JsonPointer tagField(final String tagKey) {
        return JsonPointer.of(tagKey.startsWith("/") ? tagKey : "/" + tagKey);
    }

    /**
     * Resolves the Thing's policy id, loads the enforcer, and returns the subset of requested paths the
     * caller may read.
     * <p>
     * Partial by design: {@code READ_TS} is grantable per property, so a request for two properties
     * where only one is granted returns that one rather than failing the whole read. Dropping a denied
     * path is safe to do silently here — unlike an aggregate, a missing series is visibly missing, which
     * is the same reasoning behind Ditto's {@code buildJsonView} for Thing queries.
     * <p>
     * {@link ThingNotAccessibleException} (404-not-403) is raised only when <em>no</em> requested path is
     * readable, so nothing is disclosed about a Thing the caller cannot read at all.
     */
    private CompletionStage<ReadAccess> enforce(final RetrieveTimeseries command) {
        return resolveEnforcer(command.getEntityId(), command.getDittoHeaders())
                .thenApply(enforcerWithContext ->
                        new ReadAccess(permittedPaths(enforcerWithContext, command), enforcerWithContext));
    }

    private CompletionStage<EnforcerWithContext> resolveEnforcer(final ThingId queryThingId,
            final DittoHeaders headers) {
        final SudoRetrieveThing sudo = SudoRetrieveThing.of(queryThingId, POLICY_ID_SELECTOR, headers);
        return Patterns.ask(thingsShardRegion, sudo, THING_LOOKUP_TIMEOUT)
                .thenCompose(reply -> resolveSudoReply(reply, queryThingId, headers))
                .thenCompose(thing -> loadEnforcer(thing, queryThingId, headers));
    }

    private CompletionStage<Thing> resolveSudoReply(final Object reply, final ThingId queryThingId,
            final DittoHeaders headers) {
        if (reply instanceof SudoRetrieveThingResponse response) {
            return CompletableFuture.completedFuture(response.getThing());
        }
        if (reply instanceof DittoRuntimeException dre) {
            return CompletableFuture.failedFuture(dre);
        }
        if (reply instanceof Throwable t) {
            return CompletableFuture.failedFuture(t);
        }
        LOGGER.withCorrelationId(headers)
                .warn("Unexpected reply <{}> for SudoRetrieveThing of <{}>; treating as not-found.",
                        reply, queryThingId);
        return CompletableFuture.failedFuture(
                ThingNotAccessibleException.newBuilder(queryThingId).dittoHeaders(headers).build());
    }

    private CompletionStage<EnforcerWithContext> loadEnforcer(final Thing thing,
            final ThingId queryThingId,
            final DittoHeaders headers) {
        final Optional<PolicyId> policyIdOpt = thing.getPolicyId();
        if (policyIdOpt.isEmpty()) {
            // A Thing without a policy is a configuration anomaly; deny access in line with the
            // 404-not-403 discipline rather than leaking an internal error.
            LOGGER.withCorrelationId(headers)
                    .warn("Thing <{}> has no policyId; denying timeseries access.", queryThingId);
            return CompletableFuture.failedFuture(
                    ThingNotAccessibleException.newBuilder(queryThingId).dittoHeaders(headers).build());
        }
        final PolicyId policyId = policyIdOpt.get();
        return policyEnforcerProvider.getPolicyEnforcer(policyId)
                .thenCompose(opt -> opt
                        .<CompletionStage<EnforcerWithContext>>map(pe -> {
                            // Narrow to the Thing's namespace first, as ThingEnforcerActor does:
                            // entries can be namespace-scoped, so an unfiltered enforcer would honour
                            // a grant meant for elsewhere. Fail closed when the Policy is absent.
                            if (pe.getPolicy().isEmpty()) {
                                LOGGER.withCorrelationId(headers)
                                        .warn("PolicyEnforcer for policy <{}> on thing <{}> carries no " +
                                                "Policy, so per-entry namespace scoping cannot be " +
                                                "applied; denying timeseries access.",
                                                policyId, queryThingId);
                                return CompletableFuture.<EnforcerWithContext>failedFuture(
                                        ThingNotAccessibleException.newBuilder(queryThingId)
                                                .dittoHeaders(headers).build());
                            }
                            return CompletableFuture.completedFuture(new EnforcerWithContext(
                                    pe.forNamespace(queryThingId.getNamespace()).getEnforcer(),
                                    headers.getAuthorizationContext()));
                        })
                        .orElseGet(() -> {
                            LOGGER.withCorrelationId(headers)
                                    .warn("PolicyEnforcer for policy <{}> on thing <{}> could not " +
                                            "be loaded; denying timeseries access.", policyId, queryThingId);
                            return CompletableFuture.failedFuture(
                                    ThingNotAccessibleException.newBuilder(queryThingId)
                                            .dittoHeaders(headers).build());
                        }));
    }

    private List<JsonPointer> permittedPaths(final EnforcerWithContext enforcerWithContext,
            final RetrieveTimeseries command) {
        // Two-mode contract per `simplifiedReadPermission`: strict (default) checks READ_TS;
        // simplified checks READ. The selection is fixed for the lifetime of this entity (it's
        // a constructor-injected boolean) so there's no per-request branching surprise.
        final String requiredPermission =
                simplifiedReadPermission ? Permission.READ : Permission.READ_TS;
        final Permissions required = Permissions.newInstance(requiredPermission);
        final List<JsonPointer> requested = command.getQuery().getPaths();
        // Filtering by a tag discloses its value through empty vs. non-empty results, so it needs READ on the
        // field the tag is keyed by, as for the filter of a cross-Thing aggregation.
        final Permissions read = Permissions.newInstance(Permission.READ);
        for (final String tagKey : command.getQuery().getTagFilters().keySet()) {
            final JsonPointer field = tagField(tagKey);
            if (!enforcerWithContext.enforcer.hasUnrestrictedPermissions(PoliciesResourceType.thingResource(field),
                    enforcerWithContext.authorizationContext, read)) {
                LOGGER.withCorrelationId(command.getDittoHeaders())
                        .info("Subject <{}> denied 'READ' on tag filter field <{}> for thing <{}>.",
                                enforcerWithContext.authorizationContext.getAuthorizationSubjectIds(), field,
                                command.getEntityId());
                throw ThingNotAccessibleException.newBuilder(command.getEntityId())
                        .dittoHeaders(command.getDittoHeaders())
                        .build();
            }
        }
        final List<JsonPointer> permitted = new ArrayList<>(requested.size());
        final List<JsonPointer> denied = new ArrayList<>();
        for (final JsonPointer path : requested) {
            final ResourceKey resourceKey = PoliciesResourceType.thingResource(path);
            if (enforcerWithContext.enforcer.hasUnrestrictedPermissions(
                    resourceKey, enforcerWithContext.authorizationContext, required)) {
                permitted.add(path);
            } else {
                denied.add(path);
            }
        }
        if (permitted.isEmpty()) {
            LOGGER.withCorrelationId(command.getDittoHeaders())
                    .info("Subject <{}> denied <{}> on every requested path {} for thing <{}>.",
                            enforcerWithContext.authorizationContext.getAuthorizationSubjectIds(),
                            requiredPermission, requested, command.getEntityId());
            throw ThingNotAccessibleException.newBuilder(command.getEntityId())
                    .dittoHeaders(command.getDittoHeaders())
                    .build();
        }
        if (!denied.isEmpty()) {
            LOGGER.withCorrelationId(command.getDittoHeaders())
                    .info("Subject <{}> denied <{}> on {} of {} requested path(s) for thing <{}>; " +
                                    "returning the permitted ones {}. Denied: {}.",
                            enforcerWithContext.authorizationContext.getAuthorizationSubjectIds(),
                            requiredPermission, denied.size(), requested.size(),
                            command.getEntityId(), permitted, denied);
        }
        return permitted;
    }

    private Object toFailure(final RetrieveTimeseries command, final Throwable throwable) {
        final Throwable cause = unwrap(throwable);
        LOGGER.withCorrelationId(command.getDittoHeaders())
                .warn("RetrieveTimeseries for thing <{}> failed: {}",
                        command.getEntityId(), cause.getMessage());
        // A Status.Failure would reach the requester as an ask timeout; backend details stay in the log.
        return DittoRuntimeException.asDittoRuntimeException(cause, t -> DittoInternalErrorException.newBuilder()
                        .cause(t)
                        .build())
                .setDittoHeaders(command.getDittoHeaders());
    }

    // ---------------------------------------------------------------------------------------------
    // Modify path: ModifyTimeseriesData — data points recorded through the API, e.g. late readouts.
    // ---------------------------------------------------------------------------------------------

    private void handleModifyTimeseriesData(final ModifyTimeseriesData command) {
        final ActorRef sender = getSender();
        apiWritesInFlight++;
        final CompletionStage<ApiWriteCompleted> future =
                authorizeAndWrite(command).thenApply(result -> new ApiWriteCompleted(sender, command, result));
        Patterns.pipe(future, getContext().getDispatcher()).to(getSelf());
    }

    private void handleApiWriteCompleted(final ApiWriteCompleted completed) {
        apiWritesInFlight--;
        // Also after a failure of the storage, which may have stored some points; a rejected request stored none.
        final boolean rejected = completed.result() instanceof DittoRuntimeException dre &&
                dre.getHttpStatus().isClientError();
        for (final TimeseriesDataSeries series : rejected ? List.<TimeseriesDataSeries>of() :
                completed.command().getSeries()) {
            final PathWindows pathWindows = windowsByPath.get(series.getPath());
            if (pathWindows != null) {
                series.getValues().forEach(value -> pathWindows.forget(
                        TimeseriesComputeKernel.bucketStart(value.getTimestamp(), pathWindows.interval, null)));
            }
        }
        completed.sender().tell(completed.result(), getSelf());
        requeueStopIfWritesDone();
    }

    private CompletionStage<Object> authorizeAndWrite(final ModifyTimeseriesData command) {
        final CompletionStage<Object> stage;
        try {
            // The range check follows authorization: its error names the namespace retention.
            stage = (thingsShardRegion == null || policyEnforcerProvider == null)
                    // Test-only path: no enforcement wired, run the adapter directly.
                    ? checkRangeAndWrite(command)
                    : resolveEnforcer(command.getEntityId(), command.getDittoHeaders())
                            .thenAccept(enforcerWithContext -> checkWritable(enforcerWithContext, command))
                            .thenCompose(ignored -> checkRangeAndWrite(command));
        } catch (final DittoRuntimeException e) {
            return CompletableFuture.completedFuture(e);
        }
        return stage.exceptionally(throwable -> toWriteFailure(command, throwable));
    }

    private CompletionStage<Object> checkRangeAndWrite(final ModifyTimeseriesData command) {
        rejectTimestampsOutsideRange(command);
        return runAdapterWrite(command);
    }

    private void rejectTimestampsOutsideRange(final ModifyTimeseriesData command) {
        final Instant now = Instant.now();
        final Instant latestAllowed = now.plus(MAX_FUTURE_SKEW);
        final String namespace = command.getEntityId().getNamespace();
        final Optional<Duration> retention = adapter.getRetention(namespace);
        for (final TimeseriesDataSeries series : command.getSeries()) {
            for (final TimeseriesDataValue value : series.getValues()) {
                if (value.getTimestamp().isAfter(latestAllowed)) {
                    throw TimeseriesDataInvalidException.newBuilder("The timestamp <" + value.getTimestamp() +
                                    "> of series <" + series.getPath() + "> lies in the future.")
                            .dittoHeaders(command.getDittoHeaders())
                            .build();
                }
                if (retention.isPresent() && value.getTimestamp().isBefore(now.minus(retention.get()))) {
                    throw TimeseriesDataInvalidException.newBuilder("The timestamp <" + value.getTimestamp() +
                                    "> of series <" + series.getPath() + "> is older than the retention of <" +
                                    formatRetention(retention.get()) + "> for namespace <" + namespace +
                                    ">, so the data point would be removed right after being recorded.")
                            .dittoHeaders(command.getDittoHeaders())
                            .build();
                }
            }
        }
    }

    private static String formatRetention(final Duration retention) {
        return retention.toSeconds() % Duration.ofDays(1).toSeconds() == 0
                ? retention.toDays() + "d"
                : retention.toString();
    }

    private CompletionStage<Object> runAdapterWrite(final ModifyTimeseriesData command) {
        return adapter.writeBatch(toDataPoints(command))
                .thenApply(ignored -> ModifyTimeseriesDataResponse.of(command.getEntityId(),
                        command.getDittoHeaders()));
    }

    private static List<TimeseriesDataPoint> toDataPoints(final ModifyTimeseriesData command) {
        final List<TimeseriesDataPoint> dataPoints = new ArrayList<>();
        for (final TimeseriesDataSeries series : command.getSeries()) {
            for (final TimeseriesDataValue value : series.getValues()) {
                dataPoints.add(TimeseriesDataPoint.of(command.getEntityId(), series.getPath(),
                        value.getTimestamp(), value.getValue().orElseThrow(), series.getRevision(),
                        series.getTags(), series.getUnit().orElse(null)));
            }
        }
        return dataPoints;
    }

    /**
     * Denies the whole request when any path or tag field is not writable, unlike the read, which drops
     * unreadable paths. A tag records a Thing field, so recording one needs WRITE on that field.
     * The Thing's existence is hidden exactly as for Thing modify commands.
     */
    private void checkWritable(final EnforcerWithContext enforcerWithContext, final ModifyTimeseriesData command) {
        final Set<JsonPointer> paths = new LinkedHashSet<>();
        for (final TimeseriesDataSeries series : command.getSeries()) {
            paths.add(series.getPath());
            series.getTags().keySet().forEach(tagKey -> paths.add(JsonPointer.of("/" + tagKey)));
        }
        final Enforcer enforcer = enforcerWithContext.enforcer;
        final AuthorizationContext authorizationContext = enforcerWithContext.authorizationContext;
        final Permissions write = Permissions.newInstance(Permission.WRITE);
        for (final JsonPointer path : paths) {
            if (!enforcer.hasUnrestrictedPermissions(PoliciesResourceType.thingResource(path), authorizationContext,
                    write)) {
                LOGGER.withCorrelationId(command.getDittoHeaders())
                        .info("Denied 'WRITE' on <{}> for timeseries data of thing <{}>.", path,
                                command.getEntityId());
                if (isThingExistenceToBeHidden(enforcer, authorizationContext)) {
                    throw ThingNotAccessibleException.newBuilder(command.getEntityId())
                            .dittoHeaders(command.getDittoHeaders())
                            .build();
                }
                throw ThingNotModifiableException.newBuilder(command.getEntityId())
                        .dittoHeaders(command.getDittoHeaders())
                        .build();
            }
        }
    }

    /**
     * Same rule as {@code ThingCommandEnforcement#isThingExistenceToBeHidden} in the things service.
     */
    private static boolean isThingExistenceToBeHidden(final Enforcer enforcer,
            final AuthorizationContext authorizationContext) {

        if (!FeatureToggle.isHideInaccessibleEntityExistenceEnabled()) {
            return false;
        }
        return Stream.of(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        PoliciesResourceType.messageResource(JsonPointer.empty()))
                .noneMatch(resourceKey ->
                        enforcer.hasPartialPermissions(resourceKey, authorizationContext, Permission.READ) ||
                                enforcer.hasPartialPermissions(resourceKey, authorizationContext, Permission.WRITE));
    }

    private Object toWriteFailure(final ModifyTimeseriesData command, final Throwable throwable) {
        final Throwable cause = unwrap(throwable);
        if (cause instanceof DittoRuntimeException dre) {
            return dre.setDittoHeaders(command.getDittoHeaders());
        }
        if (cause instanceof IllegalArgumentException) {
            // As on ingest: the backend refused a value, which a retry cannot fix.
            return TimeseriesDataInvalidException.newBuilder(cause.getMessage())
                    .dittoHeaders(command.getDittoHeaders())
                    .build();
        }
        LOGGER.withCorrelationId(command.getDittoHeaders())
                .warn("ModifyTimeseriesData for thing <{}> failed: {}", command.getEntityId(), cause.getMessage());
        return DittoInternalErrorException.newBuilder()
                .cause(cause)
                .dittoHeaders(command.getDittoHeaders())
                .build();
    }

    /**
     * Pair of loaded {@link Enforcer} with the originating {@link AuthorizationContext}, carried
     * through the enforcement pipeline so the per-path permission check has both pieces in scope
     * without re-fetching headers.
     */
    private static final class EnforcerWithContext {

        private final Enforcer enforcer;
        private final AuthorizationContext authorizationContext;

        EnforcerWithContext(final Enforcer enforcer, final AuthorizationContext authorizationContext) {
            this.enforcer = enforcer;
            this.authorizationContext = authorizationContext;
        }
    }

    private record ReadAccess(List<JsonPointer> paths, EnforcerWithContext enforcerWithContext) {}

    /**
     * Internal callback message piped from the {@link TimeseriesAdapter}'s
     * {@link java.util.concurrent.CompletionStage} back to the actor thread.
     */
    private record WriteCompleted(String correlationId, DittoHeaders headers,
                                  @Nullable Throwable failure) {}

    private record ApiWriteCompleted(ActorRef sender, ModifyTimeseriesData command, Object result) {}

    record Window(JsonPointer path, Duration interval, Instant start, Instant end) {}

    /**
     * The windows of one path with one interval: those known to hold a point, and a boundary set while a window was
     * current, after which no window can hold a point yet.
     */
    static final class PathWindows {

        private final Duration interval;
        private final TreeSet<Instant> stored = new TreeSet<>();
        @Nullable private Instant newestDecidedCurrent;

        PathWindows(final Duration interval) {
            this.interval = interval;
        }

        boolean isKnown(final Instant windowStart) {
            return stored.contains(windowStart) ||
                    newestDecidedCurrent != null && windowStart.isAfter(newestDecidedCurrent);
        }

        boolean isStored(final Instant windowStart) {
            return stored.contains(windowStart);
        }

        void decided(final Window window, final Instant now) {
            if (window.end().isAfter(now)) {
                // A direct write may already hold a point up to MAX_FUTURE_SKEW ahead, so only later windows are empty.
                final Instant latestWritable =
                        TimeseriesComputeKernel.bucketStart(now.plus(MAX_FUTURE_SKEW), interval, null);
                final Instant boundary = latestWritable.isAfter(window.start()) ? latestWritable : window.start();
                if (newestDecidedCurrent == null || boundary.isAfter(newestDecidedCurrent)) {
                    newestDecidedCurrent = boundary;
                }
            }
        }

        void remember(final Instant windowStart) {
            stored.add(windowStart);
            if (stored.size() > STORED_WINDOWS_PER_PATH) {
                final Instant dropped = stored.pollFirst();
                if (newestDecidedCurrent != null && dropped.isAfter(newestDecidedCurrent)) {
                    newestDecidedCurrent = dropped;
                }
            }
        }

        /**
         * Makes the window unknown, so its next value looks up the storage again.
         */
        void forget(final Instant windowStart) {
            stored.remove(windowStart);
            if (newestDecidedCurrent != null && windowStart.isAfter(newestDecidedCurrent)) {
                newestDecidedCurrent = windowStart;
            }
        }
    }

    private record WindowsLookedUp(String correlationId, IngestDataPoints command, Set<Window> occupied) {}

    private record WaitingIngest(String correlationId, IngestDataPoints command) {}

    private enum Control {
        SHUTDOWN_TIMEOUT
    }

}
