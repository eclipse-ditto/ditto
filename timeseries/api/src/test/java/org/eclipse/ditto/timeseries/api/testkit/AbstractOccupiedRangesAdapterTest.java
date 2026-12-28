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
package org.eclipse.ditto.timeseries.api.testkit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.api.SeriesRange;
import org.eclipse.ditto.timeseries.api.TimeseriesAdapter;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * What {@link TimeseriesAdapter#occupiedRanges} must answer, whether an adapter overrides it or keeps the default.
 * Extend it per adapter and implement {@link #createAdapter}.
 */
public abstract class AbstractOccupiedRangesAdapterTest {

    private static final JsonPointer TEMPERATURE = JsonPointer.of("/features/env/properties/temperature");
    private static final JsonPointer HUMIDITY = JsonPointer.of("/features/env/properties/humidity");
    private static final JsonPointer BATTERY = JsonPointer.of("/features/battery/properties/level");
    private static final JsonPointer UNICODE = JsonPointer.of("/features/zähler/properties/wärme menge");

    private TimeseriesAdapter adapter;
    private ThingId thingId;
    private Instant day;

    /**
     * @param namespace the namespace of every test Thing.
     * @return a new, not yet initialised adapter.
     * @throws Exception if it cannot be created.
     */
    protected abstract TimeseriesAdapter createAdapter(String namespace) throws Exception;

    @Before
    public void startAdapter() throws Exception {
        final String namespace = "it.ranges";
        thingId = ThingId.of(namespace, "sensor-" + UUID.randomUUID().toString().substring(0, 8));
        day = Instant.now().truncatedTo(ChronoUnit.DAYS).minus(Duration.ofDays(1));
        adapter = createAdapter(namespace);
        adapter.initialize().toCompletableFuture().get(30, TimeUnit.SECONDS);
    }

    @After
    public void stopAdapter() throws Exception {
        if (adapter != null) {
            adapter.shutdown().toCompletableFuture().get(30, TimeUnit.SECONDS);
        }
    }

    @Test
    public void noRangesHoldNoPoint() throws Exception {
        assertThat(occupied(List.of())).isEmpty();
    }

    @Test
    public void rangesOfPathsWithDifferentLengthsAreAnsweredEachForItsOwnPath() throws Exception {
        write(point(TEMPERATURE, at(6, 10)), point(BATTERY, at(0, 5)), point(HUMIDITY, at(7, 0)));
        final SeriesRange temperature = range(TEMPERATURE, at(6, 0), at(12, 0));
        final SeriesRange humidity = range(HUMIDITY, at(8, 0), at(10, 0));
        final SeriesRange battery = range(BATTERY, at(0, 0), at(24, 0));

        assertThat(occupied(List.of(temperature, humidity, battery))).containsExactlyInAnyOrder(temperature, battery);
    }

    @Test
    public void theStartBelongsToTheRangeAndTheEndDoesNot() throws Exception {
        write(point(TEMPERATURE, at(6, 0)), point(HUMIDITY, at(12, 0)));
        final SeriesRange temperature = range(TEMPERATURE, at(6, 0), at(12, 0));
        final SeriesRange humidity = range(HUMIDITY, at(6, 0), at(12, 0));

        assertThat(occupied(List.of(temperature, humidity))).containsExactly(temperature);
    }

    @Test
    public void aRangeWithManyPointsIsReturnedOnce() throws Exception {
        final List<TimeseriesDataPoint> points = new ArrayList<>();
        for (int minute = 0; minute < 360; minute += 5) {
            points.add(point(TEMPERATURE, at(0, 0).plus(Duration.ofMinutes(minute))));
        }
        write(points.toArray(TimeseriesDataPoint[]::new));
        final SeriesRange first = range(TEMPERATURE, at(0, 0), at(6, 0));
        final SeriesRange second = range(TEMPERATURE, at(6, 0), at(12, 0));

        assertThat(occupied(List.of(first, second))).containsExactly(first);
    }

    @Test
    public void adjacentRangesOfOnePathAreAnsweredEach() throws Exception {
        write(point(TEMPERATURE, at(0, 30)), point(TEMPERATURE, at(0, 40)), point(TEMPERATURE, at(1, 30)),
                point(TEMPERATURE, at(3, 30)));
        final List<SeriesRange> hours = new ArrayList<>();
        for (int hour = 0; hour < 5; hour++) {
            hours.add(range(TEMPERATURE, at(hour, 0), at(hour + 1, 0)));
        }

        assertThat(occupied(hours)).containsExactlyInAnyOrder(hours.get(0), hours.get(1), hours.get(3));
    }

    @Test
    public void pointsOfAnotherThingOrPathDoNotCount() throws Exception {
        final ThingId other = ThingId.of(thingId.getNamespace(), thingId.getName() + "-other");
        write(TimeseriesDataPoint.of(other, TEMPERATURE, at(6, 30), JsonValue.of(1), 1L, Map.of(), null),
                point(HUMIDITY, at(6, 30)));

        assertThat(occupied(List.of(range(TEMPERATURE, at(6, 0), at(12, 0))))).isEmpty();
    }

    @Test
    public void aPathWithSpecialCharactersIsMatched() throws Exception {
        write(point(UNICODE, at(6, 30)));
        final SeriesRange range = range(UNICODE, at(6, 0), at(12, 0));

        assertThat(occupied(List.of(range))).containsExactly(range);
    }

    @Test
    public void aRepeatedRangeIsReturnedOnce() throws Exception {
        write(point(TEMPERATURE, at(6, 30)));
        final SeriesRange range = range(TEMPERATURE, at(6, 0), at(12, 0));

        assertThat(occupied(List.of(range, range))).containsExactly(range);
    }

    @Test
    public void aThingWithoutPointsHoldsNoRange() throws Exception {
        assertThat(occupied(List.of(range(TEMPERATURE, at(6, 0), at(12, 0))))).isEmpty();
    }

    private Instant at(final int hour, final int minute) {
        return day.plus(Duration.ofHours(hour)).plus(Duration.ofMinutes(minute));
    }

    private static SeriesRange range(final JsonPointer path, final Instant from, final Instant to) {
        return new SeriesRange(path, from, to);
    }

    private TimeseriesDataPoint point(final JsonPointer path, final Instant timestamp) {
        return TimeseriesDataPoint.of(thingId, path, timestamp, JsonValue.of(1), 1L, Map.of(), null);
    }

    private void write(final TimeseriesDataPoint... points) throws Exception {
        adapter.writeBatch(List.of(points)).toCompletableFuture().get(30, TimeUnit.SECONDS);
    }

    private Set<SeriesRange> occupied(final List<SeriesRange> ranges) throws Exception {
        return adapter.occupiedRanges(thingId, ranges).toCompletableFuture().get(30, TimeUnit.SECONDS);
    }
}
