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
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import javax.annotation.Nullable;

import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.ActorSystem;
import org.apache.pekko.actor.PoisonPill;
import org.apache.pekko.testkit.javadsl.TestKit;
import org.eclipse.ditto.base.model.exceptions.DittoInternalErrorException;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.api.HealthStatus;
import org.eclipse.ditto.timeseries.api.RetentionTiers;
import org.eclipse.ditto.timeseries.api.SeriesRange;
import org.eclipse.ditto.timeseries.api.TimeseriesAdapter;
import org.eclipse.ditto.timeseries.api.commands.IngestDataPoints;
import org.eclipse.ditto.timeseries.api.commands.IngestDataPointsResponse;
import org.eclipse.ditto.timeseries.api.compute.TimeseriesComputeKernel;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.eclipse.ditto.timeseries.model.TimeseriesDataSeries;
import org.eclipse.ditto.timeseries.model.TimeseriesDataValue;
import org.eclipse.ditto.timeseries.model.TimeseriesQuery;
import org.eclipse.ditto.timeseries.model.TimeseriesQueryResult;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesData;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesDataResponse;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import com.typesafe.config.ConfigFactory;

/**
 * Tests the ingest interval of {@link TimeseriesIngestActor}: only the first point per window of a path is stored.
 */
public final class TimeseriesIngestActorIntervalTest {

    private static final JsonPointer VOLTAGE = JsonPointer.of("/features/battery/properties/voltage");
    private static final JsonPointer TEMPERATURE = JsonPointer.of("/features/env/properties/temperature");
    private static final JsonPointer BATTERY = JsonPointer.of("/features/battery/properties/level");
    private static final Duration SIX_HOURS = Duration.ofHours(6);

    private static ActorSystem actorSystem;

    @BeforeClass
    public static void beforeClass() {
        actorSystem = ActorSystem.create("TimeseriesIngestActorIntervalTest", ConfigFactory.load("test.conf"));
    }

    @AfterClass
    public static void afterClass() {
        if (actorSystem != null) {
            TestKit.shutdownActorSystem(actorSystem);
            actorSystem = null;
        }
    }

    @Test
    public void onlyTheFirstPointOfEachWindowIsStored() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);

            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z"));
            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T00:50:00Z"));
            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T05:59:59Z"));
            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T06:00:00Z"));

            assertThat(adapter.storedTimes()).containsExactly(
                    Instant.parse("2026-01-01T00:30:00Z"), Instant.parse("2026-01-01T06:00:00Z"));
            assertThat(adapter.scans).as("one lookup per past window").hasValue(2);
        }};
    }

    @Test
    public void aRestartedEntityFindsTheStoredPointOfTheWindow() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef first = startEntity(adapter, thingId);
            ingestAndExpectAck(this, first, thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z"));
            watch(first);
            first.tell(PoisonPill.getInstance(), ActorRef.noSender());
            expectTerminated(first);

            final ActorRef second = restartEntity(this, adapter, thingId);
            ingestAndExpectAck(this, second, thingId, point(thingId, VOLTAGE, "2026-01-01T00:50:00Z"));
            ingestAndExpectAck(this, second, thingId, point(thingId, VOLTAGE, "2026-01-01T01:10:00Z"));

            assertThat(adapter.storedTimes()).containsExactly(Instant.parse("2026-01-01T00:30:00Z"));
            assertThat(adapter.scans).hasValue(2);
        }};
    }

    @Test
    public void withinOneBatchTheEarliestPointOfAWindowIsKeptAndPathsWithoutIntervalKeepAll() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);
            final TimeseriesDataPoint later = point(thingId, VOLTAGE, "2026-01-01T02:00:00Z");
            final TimeseriesDataPoint earlier = point(thingId, VOLTAGE, "2026-01-01T01:00:00Z");
            final TimeseriesDataPoint temperature1 = point(thingId, TEMPERATURE, "2026-01-01T01:00:00Z");
            final TimeseriesDataPoint temperature2 = point(thingId, TEMPERATURE, "2026-01-01T02:00:00Z");

            ingestAndExpectAck(this, ingest, thingId, later, temperature1, earlier, temperature2);

            assertThat(adapter.written).containsExactly(List.of(temperature1, earlier, temperature2));
        }};
    }

    @Test
    public void equalPointsInOneBatchAreStoredOnce() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);
            final TimeseriesDataPoint point = point(thingId, VOLTAGE, "2026-01-01T01:00:00Z");

            ingestAndExpectAck(this, ingest, thingId, point, point);

            assertThat(adapter.written).containsExactly(List.of(point));
        }};
    }

    @Test
    public void aBatchWhosePointsAreAllSampledOutIsAcknowledgedWithoutWriting() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);
            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z"));
            final IngestDataPoints sampledOut = command(thingId, point(thingId, VOLTAGE, "2026-01-01T00:40:00Z"));

            ingest.tell(sampledOut, getRef());
            expectMsgClass(IngestDataPointsResponse.class);
            ingest.tell(sampledOut, getRef());
            expectMsgClass(IngestDataPointsResponse.class);

            assertThat(adapter.written).hasSize(1);
        }};
    }

    @Test
    public void aPointOlderThanTheLatestStoredWindowIsLookedUp() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);
            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z"));
            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T12:30:00Z"));

            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T06:30:00Z"));
            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T01:30:00Z"));

            assertThat(adapter.storedTimes()).containsExactly(Instant.parse("2026-01-01T00:30:00Z"),
                    Instant.parse("2026-01-01T12:30:00Z"), Instant.parse("2026-01-01T06:30:00Z"));
            assertThat(adapter.scans).as("01:30 falls into the remembered window of 00:30").hasValue(3);
        }};
    }

    @Test
    public void twoLatePointsOfOneWindowAreStoredOnceWhileTheFirstIsStillBeingWritten() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);
            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-02T00:30:00Z"));
            final CompletableFuture<Void> writeGate = new CompletableFuture<>();
            adapter.writeGate = writeGate;

            ingest.tell(command(thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z")), getRef());
            ingest.tell(command(thingId, point(thingId, VOLTAGE, "2026-01-01T00:40:00Z")), getRef());
            expectNoMessage(Duration.ofMillis(200));
            writeGate.complete(null);
            expectMsgClass(IngestDataPointsResponse.class);
            expectMsgClass(IngestDataPointsResponse.class);

            assertThat(adapter.storedTimes()).containsExactlyInAnyOrder(
                    Instant.parse("2026-01-02T00:30:00Z"), Instant.parse("2026-01-01T00:30:00Z"));
        }};
    }

    @Test
    public void aFailedLookupKeepsThePoint() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            adapter.scanFailure = new IllegalStateException("backend down");
            final ActorRef ingest = startEntity(adapter, thingId);

            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z"));

            assertThat(adapter.scans).hasValue(1);
            assertThat(adapter.written).hasSize(1);
        }};
    }

    @Test
    public void anAdapterWithoutScanKeepsThePoint() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            adapter.scanSupported = false;
            final ActorRef ingest = startEntity(adapter, thingId);

            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z"));
            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T00:40:00Z"));

            assertThat(adapter.written).hasSize(1);
        }};
    }

    @Test
    public void aFailedWriteForgetsItsWindowSoTheRetryIsStored() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            adapter.writeFailure = new IllegalStateException("write concern timeout");
            final ActorRef ingest = startEntity(adapter, thingId);
            final IngestDataPoints command = command(thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z"));

            ingest.tell(command, getRef());
            expectMsgClass(DittoInternalErrorException.class);
            adapter.writeFailure = null;
            ingest.tell(command, getRef());
            expectMsgClass(IngestDataPointsResponse.class);

            assertThat(adapter.storedTimes()).containsExactly(Instant.parse("2026-01-01T00:30:00Z"));
        }};
    }

    @Test
    public void batchesArrivingDuringALookupAreDecidedInOrder() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final CompletableFuture<Void> lookupGate = new CompletableFuture<>();
            adapter.scanGate = lookupGate;
            final ActorRef ingest = startEntity(adapter, thingId);

            ingest.tell(command(thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z")), getRef());
            ingest.tell(command(thingId, point(thingId, VOLTAGE, "2026-01-01T00:40:00Z")), getRef());
            expectNoMessage(Duration.ofMillis(200));
            lookupGate.complete(null);
            expectMsgClass(IngestDataPointsResponse.class);
            expectMsgClass(IngestDataPointsResponse.class);

            assertThat(adapter.storedTimes()).containsExactly(Instant.parse("2026-01-01T00:30:00Z"));
            assertThat(adapter.scans).hasValue(1);
        }};
    }

    @Test
    public void aWriteThatFailedButLandedIsFoundByTheRetry() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);
            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2025-12-31T00:30:00Z"));
            adapter.failAfterStoring = true;
            final IngestDataPoints command = command(thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z"));

            ingest.tell(command, getRef());
            expectMsgClass(DittoInternalErrorException.class);
            adapter.failAfterStoring = false;
            ingest.tell(command, getRef());
            expectMsgClass(IngestDataPointsResponse.class);

            assertThat(adapter.storedTimes()).containsExactly(Instant.parse("2025-12-31T00:30:00Z"),
                    Instant.parse("2026-01-01T00:30:00Z"));
        }};
    }

    @Test
    public void aLatePointOfAWindowForgottenWhileItsWriteIsInFlightWaitsForThatWrite() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);
            final Instant start = Instant.parse("2026-01-01T00:00:00Z");
            final List<TimeseriesDataPoint> manyWindows = IntStream.range(0, 70)
                    .mapToObj(minute -> TimeseriesDataPoint.of(thingId, VOLTAGE, start.plusSeconds(60L * minute),
                            JsonValue.of(minute), 1L, Collections.emptyMap(), null))
                    .toList();
            final CompletableFuture<Void> writeGate = new CompletableFuture<>();
            adapter.writeGate = writeGate;

            ingest.tell(IngestDataPoints.of(thingId, manyWindows, Map.of(VOLTAGE, Duration.ofMinutes(1)), Map.of(),
                    headers()), getRef());
            ingest.tell(IngestDataPoints.of(thingId, List.of(point(thingId, VOLTAGE, "2026-01-01T00:00:30Z")),
                    Map.of(VOLTAGE, Duration.ofMinutes(1)), Map.of(), headers()), getRef());
            expectNoMessage(Duration.ofMillis(200));
            writeGate.complete(null);
            expectMsgClass(IngestDataPointsResponse.class);
            expectMsgClass(IngestDataPointsResponse.class);

            assertThat(adapter.storedTimes()).hasSize(70).doesNotContain(Instant.parse("2026-01-01T00:00:30Z"));
            assertThat(adapter.scans).as("one scan for the 70 consecutive windows, one for the dropped one")
                    .hasValue(2);
        }};
    }

    @Test
    public void aNewerWindowIsLookedUpAfterARestartThatStartedWithALatePoint() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef first = startEntity(adapter, thingId);
            ingestAndExpectAck(this, first, thingId, point(thingId, VOLTAGE, "2026-01-01T12:30:00Z"));
            watch(first);
            first.tell(PoisonPill.getInstance(), ActorRef.noSender());
            expectTerminated(first);

            final ActorRef second = restartEntity(this, adapter, thingId);
            ingestAndExpectAck(this, second, thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z"));
            ingestAndExpectAck(this, second, thingId, point(thingId, VOLTAGE, "2026-01-01T12:40:00Z"));

            assertThat(adapter.storedTimes()).containsExactly(Instant.parse("2026-01-01T12:30:00Z"),
                    Instant.parse("2026-01-01T00:30:00Z"));
        }};
    }

    @Test
    public void windowsNewerThanTheCurrentOneAreNotLookedUp() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);
            final Instant now = Instant.now();
            final Duration interval = Duration.ofHours(1);

            ingestAndExpectAck(this, ingest, thingId, interval,
                    TimeseriesDataPoint.of(thingId, VOLTAGE, now, JsonValue.of(1), 1L, Collections.emptyMap(), null));
            ingestAndExpectAck(this, ingest, thingId, interval, TimeseriesDataPoint.of(thingId, VOLTAGE,
                    now.plus(interval.multipliedBy(2)), JsonValue.of(2), 1L, Collections.emptyMap(), null));

            assertThat(adapter.storedTimes()).hasSize(2);
            assertThat(adapter.scans).hasValue(1);
        }};
    }

    @Test
    public void aWindowWrittenDirectlyIsLookedUpBeforeTheNextValueIsStored() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);
            final Duration interval = Duration.ofSeconds(10);
            final Instant current = Instant.now();
            final Instant nextWindow = TimeseriesComputeKernel.bucketStart(current, interval, null)
                    .plus(interval).plusSeconds(1);
            ingestAndExpectAck(this, ingest, thingId, interval,
                    TimeseriesDataPoint.of(thingId, VOLTAGE, current, JsonValue.of(1), 1L, Collections.emptyMap(), null));

            ingest.tell(ModifyTimeseriesData.of(thingId, List.of(TimeseriesDataSeries.of(VOLTAGE,
                    List.of(TimeseriesDataValue.of(nextWindow, JsonValue.of(2))), Map.of(), null, 0L)), headers()),
                    getRef());
            expectMsgClass(ModifyTimeseriesDataResponse.class);
            ingestAndExpectAck(this, ingest, thingId, interval, TimeseriesDataPoint.of(thingId, VOLTAGE,
                    nextWindow.plusSeconds(1), JsonValue.of(3), 1L, Collections.emptyMap(), null));

            assertThat(adapter.storedTimes()).containsExactly(current, nextWindow);
        }};
    }

    @Test
    public void aDirectWriteBeforeAnyWindowIsKnownIsFoundForTheNextWindow() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);
            final Duration interval = Duration.ofSeconds(10);
            final Instant current = Instant.now();
            final Instant nextWindow = TimeseriesComputeKernel.bucketStart(current, interval, null)
                    .plus(interval).plusSeconds(1);

            ingest.tell(ModifyTimeseriesData.of(thingId, List.of(TimeseriesDataSeries.of(VOLTAGE,
                    List.of(TimeseriesDataValue.of(nextWindow, JsonValue.of(2))), Map.of(), null, 0L)), headers()),
                    getRef());
            expectMsgClass(ModifyTimeseriesDataResponse.class);
            ingestAndExpectAck(this, ingest, thingId, interval,
                    TimeseriesDataPoint.of(thingId, VOLTAGE, current, JsonValue.of(1), 1L, Collections.emptyMap(), null));
            ingestAndExpectAck(this, ingest, thingId, interval, TimeseriesDataPoint.of(thingId, VOLTAGE,
                    nextWindow.plusSeconds(1), JsonValue.of(3), 1L, Collections.emptyMap(), null));

            assertThat(adapter.storedTimes()).containsExactlyInAnyOrder(nextWindow, current);
        }};
    }

    @Test
    public void aChangedIntervalDoesNotReuseTheWindowsOfTheOldOne() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);

            ingestAndExpectAck(this, ingest, thingId, Duration.ofDays(1),
                    point(thingId, VOLTAGE, "2026-01-01T12:00:00Z"));
            ingestAndExpectAck(this, ingest, thingId, SIX_HOURS, point(thingId, VOLTAGE, "2026-01-01T03:00:00Z"));

            assertThat(adapter.storedTimes()).containsExactly(Instant.parse("2026-01-01T12:00:00Z"),
                    Instant.parse("2026-01-01T03:00:00Z"));
        }};
    }

    @Test
    public void aRunWithMorePointsThanWindowsIsScannedAgainFromTheLastPointFound() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);
            adapter.stored.add(point(thingId, VOLTAGE, "2026-01-01T00:10:00Z"));
            adapter.stored.add(point(thingId, VOLTAGE, "2026-01-01T00:20:00Z"));
            adapter.stored.add(point(thingId, VOLTAGE, "2026-01-01T06:10:00Z"));

            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z"),
                    point(thingId, VOLTAGE, "2026-01-01T06:30:00Z"), point(thingId, VOLTAGE, "2026-01-01T12:30:00Z"));

            assertThat(adapter.storedTimes()).endsWith(Instant.parse("2026-01-01T12:30:00Z")).hasSize(4);
            assertThat(adapter.scans).hasValue(2);
        }};
    }

    @Test
    public void anAdapterWithoutScanIsAskedOnlyOnce() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            adapter.scanSupported = false;
            final ActorRef ingest = startEntity(adapter, thingId);

            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z"));
            ingestAndExpectAck(this, ingest, thingId, point(thingId, VOLTAGE, "2025-01-01T00:30:00Z"));

            assertThat(adapter.scanAttempts).hasValue(1);
            assertThat(adapter.written).hasSize(2);
        }};
    }

    @Test
    public void aBatchWithoutCorrelationIdIsAcknowledged() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);

            ingest.tell(IngestDataPoints.of(thingId, List.of(point(thingId, VOLTAGE, "2026-01-01T00:30:00Z")),
                    Map.of(VOLTAGE, SIX_HOURS), Map.of(), DittoHeaders.empty()), getRef());

            expectMsgClass(IngestDataPointsResponse.class);
            assertThat(adapter.written).hasSize(1);
        }};
    }

    @Test
    public void aWriteThatThrowsIsAnsweredWithAnError() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            adapter.throwOnWrite = true;
            final ActorRef ingest = startEntity(adapter, thingId);

            ingest.tell(command(thingId, point(thingId, VOLTAGE, "2026-01-01T00:30:00Z")), getRef());

            expectMsgClass(DittoInternalErrorException.class);
        }};
    }

    @Test
    public void windowsAreAlignedWithTheBucketsOfReads() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);
            final Duration week = Duration.ofDays(7);
            final Instant wednesday = Instant.parse("2025-12-31T12:00:00Z");
            final Instant thursday = Instant.parse("2026-01-01T12:00:00Z");

            ingestAndExpectAck(this, ingest, thingId, week, point(thingId, VOLTAGE, "2025-12-31T12:00:00Z"),
                    point(thingId, VOLTAGE, "2026-01-01T12:00:00Z"));

            assertThat(TimeseriesComputeKernel.bucketStart(wednesday, week, null))
                    .isEqualTo(TimeseriesComputeKernel.bucketStart(thursday, week, null));
            assertThat(adapter.storedTimes()).containsExactly(wednesday);
        }};
    }

    @Test
    public void windowsAreCountedInUtc() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);

            ingestAndExpectAck(this, ingest, thingId, Duration.ofDays(1),
                    point(thingId, VOLTAGE, "2026-01-01T23:59:59+00:00"),
                    point(thingId, VOLTAGE, "2026-01-02T00:30:00+01:00"),
                    point(thingId, VOLTAGE, "2026-01-02T00:00:00Z"));

            assertThat(adapter.storedTimes()).containsExactly(
                    Instant.parse("2026-01-01T23:30:00Z"), Instant.parse("2026-01-02T00:00:00Z"));
        }};
    }

    @Test
    public void requestedRetentionsReachTheAdapterResolvedToTheirTier() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            adapter.namespaceRetention = Duration.ofDays(365);
            final RetentionTiers tiers = RetentionTiers.of(List.of(Duration.ofDays(30), Duration.ofDays(90)),
                    Duration.ofDays(3650));
            final ActorRef ingest = actorSystem.actorOf(TimeseriesIngestActor.propsForTest(adapter,
                    Duration.ofSeconds(5), tiers), thingId.toString());
            final JsonPointer humidity = JsonPointer.of("/features/s/properties/humidity");
            final JsonPointer huge = JsonPointer.of("/features/s/properties/huge");

            ingest.tell(IngestDataPoints.of(thingId,
                    List.of(point(thingId, VOLTAGE, "2026-01-01T00:30:00Z"),
                            point(thingId, VOLTAGE, "2026-01-01T00:40:00Z"),
                            point(thingId, humidity, "2026-01-01T00:40:00Z"),
                            point(thingId, huge, "2026-01-01T00:40:00Z")),
                    Map.of(VOLTAGE, SIX_HOURS),
                    Map.of(VOLTAGE, Duration.ofDays(1), humidity, Duration.ofDays(45), huge, Duration.ofDays(7300)),
                    headers()), getRef());
            expectMsgClass(IngestDataPointsResponse.class);

            assertThat(adapter.written).hasSize(1);
            assertThat(adapter.written.get(0)).hasSize(3);
            assertThat(adapter.retentions).containsExactly(Map.of(VOLTAGE, Duration.ofDays(30),
                    humidity, Duration.ofDays(90), huge, Duration.ofDays(3650)));
        }};
    }

    @Test
    public void aRetentionCappedBelowTheNamespaceRetentionLeavesThePointToTheNamespace() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            adapter.namespaceRetention = Duration.ofDays(7300);
            final RetentionTiers tiers = RetentionTiers.of(List.of(Duration.ofDays(30)), Duration.ofDays(3650));
            final ActorRef ingest = actorSystem.actorOf(TimeseriesIngestActor.propsForTest(adapter,
                    Duration.ofSeconds(5), tiers), thingId.toString());
            final JsonPointer rssi = JsonPointer.of("/features/s/properties/rssi");

            ingest.tell(IngestDataPoints.of(thingId,
                    List.of(point(thingId, VOLTAGE, "2026-01-01T00:30:00Z"), point(thingId, rssi,
                            "2026-01-01T00:30:00Z")),
                    Map.of(), Map.of(VOLTAGE, Duration.ofDays(10950), rssi, Duration.ofDays(1)), headers()), getRef());
            expectMsgClass(IngestDataPointsResponse.class);

            assertThat(adapter.retentions).containsExactly(Map.of(rssi, Duration.ofDays(30)));
        }};
    }

    @Test
    public void withoutTiersNoRetentionReachesTheAdapter() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            final ActorRef ingest = startEntity(adapter, thingId);

            ingest.tell(IngestDataPoints.of(thingId, List.of(point(thingId, VOLTAGE, "2026-01-01T00:30:00Z")),
                    Map.of(), Map.of(VOLTAGE, Duration.ofDays(3650)), headers()), getRef());
            expectMsgClass(IngestDataPointsResponse.class);

            assertThat(adapter.retentions).containsExactly(Map.of());
        }};
    }

    @Test
    public void allPropertiesOfABatchAreLookedUpWithOneCall() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            adapter.oneLookup = true;
            adapter.stored.add(point(thingId, VOLTAGE, "2026-01-01T06:10:00Z"));
            adapter.stored.add(point(thingId, BATTERY, "2026-01-01T00:05:00Z"));
            final ActorRef ingest = startEntity(adapter, thingId);
            final TimeseriesDataPoint temperature = point(thingId, TEMPERATURE, "2026-01-01T09:20:00Z");

            ingest.tell(IngestDataPoints.of(thingId,
                    List.of(point(thingId, VOLTAGE, "2026-01-01T09:20:00Z"), temperature,
                            point(thingId, BATTERY, "2026-01-01T09:20:00Z")),
                    Map.of(VOLTAGE, SIX_HOURS, TEMPERATURE, Duration.ofHours(2), BATTERY, Duration.ofDays(1)),
                    Map.of(), headers()), getRef());
            expectMsgClass(IngestDataPointsResponse.class);

            assertThat(adapter.rangeLookups).hasValue(1);
            assertThat(adapter.lookedUpRanges).containsExactly(Set.of(
                    range(VOLTAGE, "2026-01-01T06:00:00Z", "2026-01-01T12:00:00Z"),
                    range(TEMPERATURE, "2026-01-01T08:00:00Z", "2026-01-01T10:00:00Z"),
                    range(BATTERY, "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z")));
            assertThat(adapter.written).containsExactly(List.of(temperature));
            assertThat(adapter.scans).hasValue(0);
        }};
    }

    @Test
    public void aFailedLookupOfAllPropertiesKeepsTheirPoints() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            adapter.oneLookup = true;
            adapter.scanFailure = new IllegalStateException("lookup failed");
            adapter.stored.add(point(thingId, VOLTAGE, "2026-01-01T06:10:00Z"));
            final ActorRef ingest = startEntity(adapter, thingId);
            final TimeseriesDataPoint voltage = point(thingId, VOLTAGE, "2026-01-01T09:20:00Z");
            final TimeseriesDataPoint temperature = point(thingId, TEMPERATURE, "2026-01-01T09:20:00Z");

            ingest.tell(IngestDataPoints.of(thingId, List.of(voltage, temperature),
                    Map.of(VOLTAGE, SIX_HOURS, TEMPERATURE, Duration.ofHours(2)), Map.of(), headers()), getRef());
            expectMsgClass(IngestDataPointsResponse.class);

            assertThat(adapter.rangeLookups).hasValue(1);
            assertThat(adapter.written).containsExactly(List.of(voltage, temperature));
        }};
    }

    @Test
    public void windowsBeyondTheLookupLimitAreAskedInAFurtherCall() {
        new TestKit(actorSystem) {{
            final ThingId thingId = newThingId();
            final StoringAdapter adapter = new StoringAdapter();
            adapter.oneLookup = true;
            final ActorRef ingest = startEntity(adapter, thingId);
            final Instant start = Instant.parse("2026-01-01T00:00:00Z");
            final TimeseriesDataPoint[] points = IntStream.range(0, 300)
                    .mapToObj(hour -> point(thingId, VOLTAGE, start.plus(Duration.ofHours(hour)).toString()))
                    .toArray(TimeseriesDataPoint[]::new);

            ingestAndExpectAck(this, ingest, thingId, Duration.ofHours(1), points);

            assertThat(adapter.lookedUpRanges).extracting(Set::size).containsExactlyInAnyOrder(256, 44);
            assertThat(adapter.stored).hasSize(300);
        }};
    }

    private static void ingestAndExpectAck(final TestKit testKit, final ActorRef ingest, final ThingId thingId,
            final TimeseriesDataPoint... points) {
        ingestAndExpectAck(testKit, ingest, thingId, SIX_HOURS, points);
    }

    private static void ingestAndExpectAck(final TestKit testKit, final ActorRef ingest, final ThingId thingId,
            final Duration interval, final TimeseriesDataPoint... points) {
        ingest.tell(IngestDataPoints.of(thingId, List.of(points), Map.of(VOLTAGE, interval), Map.of(), headers()),
                testKit.getRef());
        testKit.expectMsgClass(IngestDataPointsResponse.class);
    }

    private static IngestDataPoints command(final ThingId thingId, final TimeseriesDataPoint... points) {
        return IngestDataPoints.of(thingId, List.of(points), Map.of(VOLTAGE, SIX_HOURS), Map.of(), headers());
    }

    private static DittoHeaders headers() {
        return DittoHeaders.newBuilder().correlationId(UUID.randomUUID().toString()).build();
    }

    private static TimeseriesDataPoint point(final ThingId thingId, final JsonPointer path, final String time) {
        return TimeseriesDataPoint.of(thingId, path, OffsetDateTime.parse(time).toInstant(),
                JsonValue.of(3.1), 1L, Collections.emptyMap(), null);
    }

    private static SeriesRange range(final JsonPointer path, final String from, final String to) {
        return new SeriesRange(path, Instant.parse(from), Instant.parse(to));
    }

    private static ThingId newThingId() {
        return ThingId.of("org.eclipse.ditto", "battery-" + UUID.randomUUID());
    }

    private static ActorRef startEntity(final TimeseriesAdapter adapter, final ThingId thingId) {
        return actorSystem.actorOf(TimeseriesIngestActor.propsForTest(adapter), thingId.toString());
    }

    /** The guardian may release the name of a terminated entity only after its Terminated was delivered. */
    private static ActorRef restartEntity(final TestKit kit, final TimeseriesAdapter adapter, final ThingId thingId) {
        return kit.awaitAssert(() -> startEntity(adapter, thingId));
    }

    private static final class StoringAdapter implements TimeseriesAdapter {

        final List<List<TimeseriesDataPoint>> written = Collections.synchronizedList(new ArrayList<>());
        final List<TimeseriesDataPoint> stored = Collections.synchronizedList(new ArrayList<>());
        final List<Map<JsonPointer, Duration>> retentions = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger scans = new AtomicInteger();
        final AtomicInteger scanAttempts = new AtomicInteger();
        final AtomicInteger rangeLookups = new AtomicInteger();
        final List<Set<SeriesRange>> lookedUpRanges = Collections.synchronizedList(new ArrayList<>());
        volatile boolean oneLookup;
        volatile boolean throwOnWrite;
        volatile boolean scanSupported = true;
        volatile Throwable scanFailure;
        volatile Throwable writeFailure;
        volatile CompletableFuture<Void> scanGate = CompletableFuture.completedFuture(null);
        volatile CompletableFuture<Void> writeGate = CompletableFuture.completedFuture(null);
        volatile boolean failAfterStoring;
        @Nullable volatile Duration namespaceRetention;

        List<Instant> storedTimes() {
            synchronized (stored) {
                return stored.stream().map(TimeseriesDataPoint::getTimestamp).toList();
            }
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
            if (throwOnWrite) {
                throw new IllegalStateException("thrown by the adapter");
            }
            if (writeFailure != null) {
                return CompletableFuture.failedFuture(writeFailure);
            }
            written.add(List.copyOf(dataPoints));
            if (failAfterStoring) {
                stored.addAll(dataPoints);
                return CompletableFuture.failedFuture(new IllegalStateException("socket timeout after the insert"));
            }
            return writeGate.thenRun(() -> stored.addAll(dataPoints));
        }

        @Override
        public CompletionStage<Void> writeBatch(final List<TimeseriesDataPoint> dataPoints,
                final Map<JsonPointer, Duration> requestedRetentions) {
            retentions.add(requestedRetentions);
            return writeBatch(dataPoints);
        }

        @Override
        public Optional<Duration> getRetention(final String namespace) {
            return Optional.ofNullable(namespaceRetention);
        }

        @Override
        public CompletionStage<List<TimeseriesDataValue>> scan(final ThingId thingId, final JsonPointer path,
                final Instant from, final Instant to, final int limit) {
            scanAttempts.incrementAndGet();
            if (!scanSupported) {
                throw new UnsupportedOperationException("no scan");
            }
            scans.incrementAndGet();
            if (scanFailure != null) {
                return CompletableFuture.failedFuture(scanFailure);
            }
            return scanGate.thenApply(ignored -> {
                synchronized (stored) {
                    return stored.stream()
                            .filter(p -> p.getThingId().equals(thingId) && p.getPath().equals(path) &&
                                    !p.getTimestamp().isBefore(from) && p.getTimestamp().isBefore(to))
                            .limit(limit)
                            .map(p -> TimeseriesDataValue.of(p.getTimestamp(), p.getValue()))
                            .toList();
                }
            });
        }

        @Override
        public CompletionStage<Set<SeriesRange>> occupiedRanges(final ThingId thingId,
                final Collection<SeriesRange> ranges) {
            if (!oneLookup) {
                return TimeseriesAdapter.super.occupiedRanges(thingId, ranges);
            }
            rangeLookups.incrementAndGet();
            lookedUpRanges.add(Set.copyOf(ranges));
            if (scanFailure != null) {
                return CompletableFuture.failedFuture(scanFailure);
            }
            synchronized (stored) {
                return CompletableFuture.completedFuture(ranges.stream()
                        .filter(range -> stored.stream().anyMatch(p -> p.getThingId().equals(thingId) &&
                                p.getPath().equals(range.path()) && !p.getTimestamp().isBefore(range.from()) &&
                                p.getTimestamp().isBefore(range.to())))
                        .collect(Collectors.toSet()));
            }
        }

        @Override
        public CompletionStage<List<TimeseriesQueryResult>> query(final TimeseriesQuery query) {
            return CompletableFuture.completedFuture(Collections.emptyList());
        }
    }
}
