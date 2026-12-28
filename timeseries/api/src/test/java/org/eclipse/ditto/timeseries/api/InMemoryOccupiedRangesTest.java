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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.api.testkit.AbstractOccupiedRangesAdapterTest;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.eclipse.ditto.timeseries.model.TimeseriesDataValue;
import org.eclipse.ditto.timeseries.model.TimeseriesQuery;
import org.eclipse.ditto.timeseries.model.TimeseriesQueryResult;
import org.junit.Test;

/**
 * Runs {@link AbstractOccupiedRangesAdapterTest} against the default of {@link TimeseriesAdapter#occupiedRanges},
 * which answers with {@code scan}.
 */
public final class InMemoryOccupiedRangesTest extends AbstractOccupiedRangesAdapterTest {

    private static final ThingId THING = ThingId.of("it.ranges", "sensor");
    private static final JsonPointer PATH = JsonPointer.of("/features/env/properties/temperature");

    @Override
    protected TimeseriesAdapter createAdapter(final String namespace) {
        return new InMemoryTimeseriesAdapter();
    }

    @Test
    public void adjacentRangesOfOnePathAreScannedTogether() throws Exception {
        final CountingAdapter adapter = new CountingAdapter();
        final List<SeriesRange> ranges = new ArrayList<>();
        for (int hour = 0; hour < 4; hour++) {
            ranges.add(new SeriesRange(PATH, hour(hour), hour(hour + 1)));
        }
        ranges.add(new SeriesRange(PATH, hour(10), hour(11)));

        adapter.occupiedRanges(THING, ranges).toCompletableFuture().get();

        assertThat(adapter.scans).containsExactly(List.of(hour(0), hour(4)), List.of(hour(10), hour(11)));
    }

    @Test
    public void anAdapterWithoutScanThrowsAtOnce() {
        final TimeseriesAdapter adapter = new CountingAdapter() {
            @Override
            public CompletionStage<List<TimeseriesDataValue>> scan(final ThingId thingId, final JsonPointer path,
                    final Instant from, final Instant to, final int limit) {
                throw new UnsupportedOperationException("no scan");
            }
        };

        assertThatExceptionOfType(UnsupportedOperationException.class).isThrownBy(() ->
                adapter.occupiedRanges(THING, List.of(new SeriesRange(PATH, hour(0), hour(1)))));
    }

    private static Instant hour(final int hour) {
        return Instant.parse("2026-01-01T00:00:00Z").plusSeconds(hour * 3600L);
    }

    private static class CountingAdapter implements TimeseriesAdapter {

        final List<List<Instant>> scans = new ArrayList<>();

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
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<List<TimeseriesQueryResult>> query(final TimeseriesQuery query) {
            return CompletableFuture.completedFuture(List.of());
        }

        @Override
        public CompletionStage<List<TimeseriesDataValue>> scan(final ThingId thingId, final JsonPointer path,
                final Instant from, final Instant to, final int limit) {
            scans.add(List.of(from, to));
            return CompletableFuture.completedFuture(List.of());
        }
    }
}
