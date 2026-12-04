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

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.ActorSystem;
import org.apache.pekko.actor.ReceiveTimeout;
import org.apache.pekko.cluster.sharding.ShardRegion;
import org.apache.pekko.testkit.javadsl.TestKit;
import org.eclipse.ditto.base.model.common.HttpStatus;
import org.eclipse.ditto.base.model.exceptions.DittoInternalErrorException;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.internal.utils.cluster.StopShardedActor;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.api.HealthStatus;
import org.eclipse.ditto.timeseries.api.TimeseriesAdapter;
import org.eclipse.ditto.timeseries.api.commands.IngestDataPoints;
import org.eclipse.ditto.timeseries.api.commands.IngestDataPointsResponse;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.eclipse.ditto.timeseries.model.TimeseriesQuery;
import org.eclipse.ditto.timeseries.model.TimeseriesQueryResult;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import com.typesafe.config.ConfigFactory;

/**
 * Unit tests for the sharded {@link TimeseriesIngestActor}. The actor is intentionally
 * non-persistent — writes go directly to the configured adapter; the publisher's
 * retry loop covers crash windows. Each test exercises one slice of the contract:
 * happy-path ack, empty-batch no-op, write failure surfaces as an internal error,
 * idempotent ack for duplicate retries, and the read path.
 */
public final class TimeseriesIngestActorTest {

    private static final ThingId THING_ID = ThingId.of("org.eclipse.ditto", "sensor-1");
    private static final JsonPointer PATH = JsonPointer.of("/features/env/properties/temperature");

    private static ActorSystem actorSystem;

    @BeforeClass
    public static void beforeClass() {
        actorSystem = ActorSystem.create("TimeseriesIngestActorTest",
                ConfigFactory.load("test.conf"));
    }

    @AfterClass
    public static void afterClass() {
        if (actorSystem != null) {
            TestKit.shutdownActorSystem(actorSystem);
            actorSystem = null;
        }
    }

    @Test
    public void successfulBatchProducesAck() {
        new TestKit(actorSystem) {{
            final RecordingAdapter adapter = new RecordingAdapter();
            final ActorRef ingest = startEntity(adapter, THING_ID);

            final IngestDataPoints command = IngestDataPoints.of(THING_ID, sampleBatch(THING_ID),
                    DittoHeaders.newBuilder().correlationId("ack-1").build());
            ingest.tell(command, getRef());

            final IngestDataPointsResponse ack = expectMsgClass(IngestDataPointsResponse.class);
            assertThat((Object) ack.getEntityId()).isEqualTo(THING_ID);
            assertThat(ack.getDittoHeaders().getCorrelationId()).contains("ack-1");
            assertThat(adapter.writtenBatches).hasSize(1);
            assertThat(adapter.writtenBatches.get(0)).hasSize(2);
        }};
    }

    @Test
    public void emptyBatchAcksWithoutWriting() {
        // Empty batches ack without calling the adapter (can happen if the publisher's
        // WoT logic produces an empty result list).
        new TestKit(actorSystem) {{
            final RecordingAdapter adapter = new RecordingAdapter();
            final ActorRef ingest = startEntity(adapter, ThingId.of("org.eclipse.ditto", "empty-1"));

            ingest.tell(IngestDataPoints.of(ThingId.of("org.eclipse.ditto", "empty-1"),
                    Collections.emptyList(),
                    DittoHeaders.newBuilder().correlationId("empty").build()), getRef());

            final IngestDataPointsResponse ack = expectMsgClass(IngestDataPointsResponse.class);
            assertThat(ack.getDittoHeaders().getCorrelationId()).contains("empty");
            assertThat(adapter.writtenBatches).isEmpty();
        }};
    }

    @Test
    public void adapterFailureSurfacesAsInternalError() {
        // On adapter failure the actor replies with a DittoInternalErrorException — the publisher's
        // retry signal, without the adapter's exception crossing the cluster. A follow-up retry with
        // the same correlation-id triggers another adapter call (the failed write cleared the
        // in-flight slot, so we don't dedupe).
        new TestKit(actorSystem) {{
            final RuntimeException backendError = new RuntimeException("mongo unavailable");
            final RecordingAdapter adapter = new RecordingAdapter().failingWith(backendError);
            final ThingId tid = ThingId.of("org.eclipse.ditto", "failing-1");
            final ActorRef ingest = startEntity(adapter, tid);

            final String corrId = UUID.randomUUID().toString();
            ingest.tell(IngestDataPoints.of(tid, sampleBatch(tid),
                    DittoHeaders.newBuilder().correlationId(corrId).build()), getRef());
            final DittoInternalErrorException failure = expectMsgClass(DittoInternalErrorException.class);
            assertThat(failure.getDittoHeaders().getCorrelationId()).contains(corrId);
            assertThat(failure.getMessage()).doesNotContain("mongo unavailable");
            assertThat(failure.getCause()).isNull();
            assertThat(adapter.writtenBatches).hasSize(1);

            // Publisher's retry with same correlation-id triggers a fresh adapter call.
            adapter.clearFailure();
            ingest.tell(IngestDataPoints.of(tid, sampleBatch(tid),
                    DittoHeaders.newBuilder().correlationId(corrId).build()), getRef());
            expectMsgClass(IngestDataPointsResponse.class);
            assertThat(adapter.writtenBatches).hasSize(2);
        }};
    }

    @Test
    public void batchRejectedAsInvalidIsAcknowledgedAndNotWrittenAgain() {
        new TestKit(actorSystem) {{
            final RecordingAdapter adapter =
                    new RecordingAdapter().failingWith(new IllegalArgumentException("Not a finite number: NaN"));
            final ThingId tid = ThingId.of("org.eclipse.ditto", "rejected-1");
            final ActorRef ingest = startEntity(adapter, tid);
            final DittoHeaders headers = DittoHeaders.newBuilder().correlationId(UUID.randomUUID().toString()).build();

            ingest.tell(IngestDataPoints.of(tid, sampleBatch(tid), headers), getRef());
            expectMsgClass(IngestDataPointsResponse.class);

            ingest.tell(IngestDataPoints.of(tid, sampleBatch(tid), headers), getRef());
            expectMsgClass(IngestDataPointsResponse.class);
            assertThat(adapter.writtenBatches).hasSize(1);
        }};
    }

    @Test
    public void retryAfterApplyIsAckedIdempotentlyWithoutRewriting() {
        // The ack-lost-in-transit dedup window: first batch is applied (we get the ack),
        // then the publisher re-sends with the same correlation-id (its Patterns.ask raced
        // with a GC pause / network reorder). The bounded in-memory recently-applied ring
        // recognises the replay and acks without a second adapter call.
        new TestKit(actorSystem) {{
            final RecordingAdapter adapter = new RecordingAdapter();
            final ThingId tid = ThingId.of("org.eclipse.ditto", "applied-retry-1");
            final ActorRef ingest = startEntity(adapter, tid);

            final String corrId = "applied-retry-" + UUID.randomUUID();
            final IngestDataPoints command = IngestDataPoints.of(tid, sampleBatch(tid),
                    DittoHeaders.newBuilder().correlationId(corrId).build());

            ingest.tell(command, getRef());
            expectMsgClass(IngestDataPointsResponse.class);
            assertThat(adapter.writtenBatches).hasSize(1);

            // Same correlation-id, same batch — the in-memory ring should ack without
            // a second adapter call.
            ingest.tell(command, getRef());
            expectMsgClass(IngestDataPointsResponse.class);
            assertThat(adapter.writtenBatches).hasSize(1);
        }};
    }

    @Test
    public void retrieveTimeseriesReturnsAdapterResults() {
        // The merged actor handles RetrieveTimeseries directly (no separate query-handler).
        // The test-only Props variant skips enforcement, so the response is whatever the
        // adapter's query() returns. RecordingAdapter returns an empty list — we assert the
        // response is shaped correctly and reaches the sender.
        new TestKit(actorSystem) {{
            final RecordingAdapter adapter = new RecordingAdapter();
            final ThingId tid = ThingId.of("org.eclipse.ditto", "query-1");
            final ActorRef ingest = startEntity(adapter, tid);

            final org.eclipse.ditto.timeseries.model.TimeseriesQuery query =
                    org.eclipse.ditto.timeseries.model.TimeseriesQuery.of(tid,
                            Collections.singletonList(PATH),
                            Instant.parse("2026-01-01T00:00:00Z"),
                            Instant.parse("2026-01-02T00:00:00Z"));
            final org.eclipse.ditto.timeseries.model.signals.commands.RetrieveTimeseries cmd =
                    org.eclipse.ditto.timeseries.model.signals.commands.RetrieveTimeseries.of(query,
                            DittoHeaders.newBuilder().correlationId("query-test").build());

            ingest.tell(cmd, getRef());
            final org.eclipse.ditto.timeseries.model.signals.commands.RetrieveTimeseriesResponse response =
                    expectMsgClass(org.eclipse.ditto.timeseries.model.signals.commands.RetrieveTimeseriesResponse.class);
            assertThat((Object) response.getEntityId()).isEqualTo(tid);
            assertThat(response.getResults()).isEmpty();
        }};
    }

    @Test
    public void retrieveTimeseriesSurfacesAdapterFailureAsInternalError() {
        new TestKit(actorSystem) {{
            final RuntimeException backendError = new RuntimeException("mongo unavailable");
            final RecordingAdapter adapter = new RecordingAdapter().failingQueryWith(backendError);
            final ThingId tid = ThingId.of("org.eclipse.ditto", "query-fail-1");
            final ActorRef ingest = startEntity(adapter, tid);

            final org.eclipse.ditto.timeseries.model.TimeseriesQuery query =
                    org.eclipse.ditto.timeseries.model.TimeseriesQuery.of(tid,
                            Collections.singletonList(PATH),
                            Instant.parse("2026-01-01T00:00:00Z"),
                            Instant.parse("2026-01-02T00:00:00Z"));
            final org.eclipse.ditto.timeseries.model.signals.commands.RetrieveTimeseries cmd =
                    org.eclipse.ditto.timeseries.model.signals.commands.RetrieveTimeseries.of(query,
                            DittoHeaders.newBuilder().correlationId("query-fail-test").build());

            ingest.tell(cmd, getRef());
            final DittoInternalErrorException error = expectMsgClass(DittoInternalErrorException.class);
            assertThat(error.getHttpStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(error.getMessage()).doesNotContain("mongo unavailable");
            assertThat(error.getDittoHeaders().getCorrelationId()).contains("query-fail-test");
        }};
    }

    @Test
    public void idleEntityStopsOnStopShardedActor() {
        new TestKit(actorSystem) {{
            final ActorRef ingest = startEntity(new RecordingAdapter(), ThingId.of("org.eclipse.ditto", "stop-idle"));
            watch(ingest);

            ingest.tell(new StopShardedActor(), getRef());

            expectTerminated(Duration.ofSeconds(3), ingest);
        }};
    }

    @Test
    public void entityStopsAfterInFlightWriteIsAcknowledged() {
        new TestKit(actorSystem) {{
            final CompletableFuture<Void> pendingWrite = new CompletableFuture<>();
            final ThingId tid = ThingId.of("org.eclipse.ditto", "stop-in-flight");
            final ActorRef ingest = startEntity(new RecordingAdapter().withPendingWrite(pendingWrite), tid);
            watch(ingest);

            ingest.tell(IngestDataPoints.of(tid, sampleBatch(tid),
                    DittoHeaders.newBuilder().correlationId("stop-in-flight").build()), getRef());
            ingest.tell(new StopShardedActor(), getRef());
            expectNoMessage(Duration.ofMillis(500));

            pendingWrite.complete(null);

            final IngestDataPointsResponse ack = expectMsgClass(IngestDataPointsResponse.class);
            assertThat(ack.getDittoHeaders().getCorrelationId()).contains("stop-in-flight");
            expectTerminated(Duration.ofSeconds(3), ingest);
        }};
    }

    @Test
    public void entityStopsAfterShutdownTimeoutWhenWriteNeverCompletes() {
        new TestKit(actorSystem) {{
            final ThingId tid = ThingId.of("org.eclipse.ditto", "stop-hanging");
            final ActorRef ingest = actorSystem.actorOf(TimeseriesIngestActor.propsForTest(
                    new RecordingAdapter().withPendingWrite(new CompletableFuture<>()), Duration.ofSeconds(3)),
                    tid.toString());
            watch(ingest);

            ingest.tell(IngestDataPoints.of(tid, sampleBatch(tid),
                    DittoHeaders.newBuilder().correlationId("stop-hanging").build()), getRef());
            ingest.tell(new StopShardedActor(), getRef());
            expectNoMessage(Duration.ofSeconds(1));
            ingest.tell(new StopShardedActor(), getRef());
            expectNoMessage(Duration.ofSeconds(1));

            expectTerminated(Duration.ofMillis(2500), ingest);
        }};
    }

    @Test
    public void entityWaitsForEveryInFlightWriteBeforeStopping() {
        new TestKit(actorSystem) {{
            final CompletableFuture<Void> pendingWrite = new CompletableFuture<>();
            final ThingId tid = ThingId.of("org.eclipse.ditto", "stop-two-in-flight");
            final ActorRef ingest = startEntity(new RecordingAdapter().withPendingWrite(pendingWrite), tid);
            watch(ingest);

            ingest.tell(IngestDataPoints.of(tid, sampleBatch(tid),
                    DittoHeaders.newBuilder().correlationId("first").build()), getRef());
            ingest.tell(new StopShardedActor(), getRef());
            ingest.tell(IngestDataPoints.of(tid, sampleBatch(tid),
                    DittoHeaders.newBuilder().correlationId("second").build()), getRef());
            expectNoMessage(Duration.ofMillis(300));

            pendingWrite.complete(null);

            final List<String> ackedCorrelationIds = new ArrayList<>();
            ackedCorrelationIds.add(expectMsgClass(IngestDataPointsResponse.class)
                    .getDittoHeaders().getCorrelationId().orElseThrow());
            ackedCorrelationIds.add(expectMsgClass(IngestDataPointsResponse.class)
                    .getDittoHeaders().getCorrelationId().orElseThrow());
            assertThat(ackedCorrelationIds).containsExactlyInAnyOrder("first", "second");
            expectTerminated(Duration.ofSeconds(3), ingest);
        }};
    }

    @Test
    public void failedWriteWhileStoppingIsReportedBeforeStopping() {
        new TestKit(actorSystem) {{
            final CompletableFuture<Void> pendingWrite = new CompletableFuture<>();
            final ThingId tid = ThingId.of("org.eclipse.ditto", "stop-failed-write");
            final ActorRef ingest = startEntity(new RecordingAdapter().withPendingWrite(pendingWrite), tid);
            watch(ingest);

            ingest.tell(IngestDataPoints.of(tid, sampleBatch(tid),
                    DittoHeaders.newBuilder().correlationId("stop-failed-write").build()), getRef());
            ingest.tell(new StopShardedActor(), getRef());
            expectNoMessage(Duration.ofMillis(300));

            pendingWrite.completeExceptionally(new RuntimeException("backend unavailable"));

            final DittoInternalErrorException failure = expectMsgClass(DittoInternalErrorException.class);
            assertThat(failure.getDittoHeaders().getCorrelationId()).contains("stop-failed-write");
            expectTerminated(Duration.ofSeconds(3), ingest);
        }};
    }

    @Test
    public void retryOfInFlightBatchWhileStoppingIsAcknowledgedToTheRetry() {
        new TestKit(actorSystem) {{
            final CompletableFuture<Void> pendingWrite = new CompletableFuture<>();
            final RecordingAdapter adapter = new RecordingAdapter().withPendingWrite(pendingWrite);
            final ThingId tid = ThingId.of("org.eclipse.ditto", "stop-retry-in-flight");
            final ActorRef ingest = startEntity(adapter, tid);
            final TestKit retrySender = new TestKit(actorSystem);
            watch(ingest);
            final IngestDataPoints command = IngestDataPoints.of(tid, sampleBatch(tid),
                    DittoHeaders.newBuilder().correlationId("stop-retry-in-flight").build());

            ingest.tell(command, getRef());
            ingest.tell(new StopShardedActor(), getRef());
            ingest.tell(command, retrySender.getRef());
            expectNoMessage(Duration.ofMillis(300));

            pendingWrite.complete(null);

            retrySender.expectMsgClass(IngestDataPointsResponse.class);
            expectTerminated(Duration.ofSeconds(3), ingest);
            assertThat(adapter.writtenBatches).hasSize(1);
        }};
    }

    @Test
    public void idleEntityPassivatesWithStopShardedActor() {
        new TestKit(actorSystem) {{
            final ActorRef ingest = childActorOf(TimeseriesIngestActor.propsForTest(new RecordingAdapter()),
                    ThingId.of("org.eclipse.ditto", "passivate-idle").toString());

            ingest.tell(ReceiveTimeout.getInstance(), getRef());

            final ShardRegion.Passivate passivate = expectMsgClass(ShardRegion.Passivate.class);
            assertThat(passivate.stopMessage()).isInstanceOf(StopShardedActor.class);
        }};
    }

    @Test
    public void entityDoesNotPassivateWhileStopping() {
        new TestKit(actorSystem) {{
            final ActorRef ingest = childActorOf(TimeseriesIngestActor.propsForTest(
                    new RecordingAdapter().withPendingWrite(new CompletableFuture<>())),
                    ThingId.of("org.eclipse.ditto", "passivate-stopping").toString());
            final ThingId tid = ThingId.of("org.eclipse.ditto", "passivate-stopping");

            ingest.tell(IngestDataPoints.of(tid, sampleBatch(tid),
                    DittoHeaders.newBuilder().correlationId("passivate-stopping").build()), getRef());
            ingest.tell(new StopShardedActor(), getRef());
            ingest.tell(ReceiveTimeout.getInstance(), getRef());

            expectNoMessage(Duration.ofMillis(500));
        }};
    }

    private ActorRef startEntity(final TimeseriesAdapter adapter, final ThingId thingId) {
        // Cluster sharding sets the entity actor name to the entityId; we mimic that
        // for tests so the actor's thingId is consistent with production wiring.
        return actorSystem.actorOf(TimeseriesIngestActor.propsForTest(adapter), thingId.toString());
    }

    private static List<TimeseriesDataPoint> sampleBatch(final ThingId tid) {
        return List.of(
                TimeseriesDataPoint.of(tid, PATH, Instant.parse("2026-01-01T00:00:00Z"),
                        JsonValue.of(21.5), 1L, Collections.emptyMap(), "Cel"),
                TimeseriesDataPoint.of(tid, PATH, Instant.parse("2026-01-01T00:00:30Z"),
                        JsonValue.of(21.6), 2L, Collections.emptyMap(), "Cel"));
    }

    /**
     * Test double for {@link TimeseriesAdapter}. Records every batch and lets the test
     * seed (and clear) a synthetic backend failure for the failure-then-recover paths.
     */
    private static final class RecordingAdapter implements TimeseriesAdapter {

        final List<List<TimeseriesDataPoint>> writtenBatches = new ArrayList<>();
        private volatile Throwable cannedFailure = null;
        private volatile Throwable cannedQueryFailure = null;
        private volatile CompletableFuture<Void> pendingWrite = null;

        RecordingAdapter withPendingWrite(final CompletableFuture<Void> future) {
            pendingWrite = future;
            return this;
        }

        RecordingAdapter failingWith(final Throwable t) {
            cannedFailure = t;
            return this;
        }

        RecordingAdapter failingQueryWith(final Throwable t) {
            cannedQueryFailure = t;
            return this;
        }

        void clearFailure() {
            cannedFailure = null;
        }

        @Override
        public CompletionStage<Void> initialize() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<Void> shutdown() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public HealthStatus getHealth() {
            return HealthStatus.UP;
        }

        @Override
        public CompletionStage<Void> write(final TimeseriesDataPoint dataPoint) {
            return writeBatch(List.of(dataPoint));
        }

        @Override
        public CompletionStage<Void> writeBatch(final List<TimeseriesDataPoint> dataPoints) {
            synchronized (writtenBatches) {
                writtenBatches.add(new ArrayList<>(dataPoints));
            }
            if (cannedFailure != null) {
                final CompletableFuture<Void> future = new CompletableFuture<>();
                future.completeExceptionally(cannedFailure);
                return future;
            }
            if (pendingWrite != null) {
                return pendingWrite;
            }
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<List<TimeseriesQueryResult>> query(final TimeseriesQuery query) {
            if (cannedQueryFailure != null) {
                final CompletableFuture<List<TimeseriesQueryResult>> future = new CompletableFuture<>();
                future.completeExceptionally(cannedQueryFailure);
                return future;
            }
            return CompletableFuture.completedFuture(Collections.emptyList());
        }
    }
}
