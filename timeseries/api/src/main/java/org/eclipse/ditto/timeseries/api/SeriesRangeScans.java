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

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import javax.annotation.Nullable;

import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.model.TimeseriesDataValue;

/**
 * The default of {@link TimeseriesAdapter#occupiedRanges}: one {@code scan} per run of adjacent ranges of a path.
 */
final class SeriesRangeScans {

    private SeriesRangeScans() {
        throw new AssertionError();
    }

    static CompletableFuture<Set<SeriesRange>> occupiedRanges(final TimeseriesAdapter adapter, final ThingId thingId,
            final Collection<SeriesRange> ranges) {

        final Map<JsonPointer, List<SeriesRange>> byPath = new LinkedHashMap<>();
        for (final SeriesRange range : new LinkedHashSet<>(ranges)) {
            byPath.computeIfAbsent(range.path(), path -> new ArrayList<>()).add(range);
        }
        final List<CompletableFuture<Set<SeriesRange>>> scans = new ArrayList<>();
        for (final List<SeriesRange> pathRanges : byPath.values()) {
            pathRanges.sort(Comparator.comparing(SeriesRange::from));
            for (final List<SeriesRange> run : adjacentRuns(pathRanges)) {
                scans.add(scanRun(adapter, thingId, run));
            }
        }
        return CompletableFuture.allOf(scans.toArray(CompletableFuture[]::new)).thenApply(ignored -> {
            final Set<SeriesRange> occupied = new HashSet<>();
            scans.forEach(scan -> occupied.addAll(scan.join()));
            return occupied;
        });
    }

    private static List<List<SeriesRange>> adjacentRuns(final List<SeriesRange> sortedRanges) {
        final List<List<SeriesRange>> runs = new ArrayList<>();
        List<SeriesRange> run = new ArrayList<>();
        for (final SeriesRange range : sortedRanges) {
            if (!run.isEmpty() && !run.get(run.size() - 1).to().equals(range.from())) {
                runs.add(run);
                run = new ArrayList<>();
            }
            run.add(range);
        }
        if (!run.isEmpty()) {
            runs.add(run);
        }
        return runs;
    }

    /**
     * Scans the whole run with a limit of one point per range; when that limit is reached, the ranges after the last
     * point found are scanned again.
     */
    private static CompletableFuture<Set<SeriesRange>> scanRun(final TimeseriesAdapter adapter, final ThingId thingId,
            final List<SeriesRange> run) {

        final SeriesRange first = run.get(0);
        final SeriesRange last = run.get(run.size() - 1);
        return adapter.scan(thingId, first.path(), first.from(), last.to(), run.size())
                .toCompletableFuture()
                .thenCompose(points -> {
                    final Set<SeriesRange> occupied = new HashSet<>();
                    @Nullable Instant newest = null;
                    for (final TimeseriesDataValue point : points) {
                        newest = point.getTimestamp();
                        for (final SeriesRange range : run) {
                            if (!point.getTimestamp().isBefore(range.from()) &&
                                    point.getTimestamp().isBefore(range.to())) {
                                occupied.add(range);
                            }
                        }
                    }
                    final Instant scannedUntil = newest;
                    if (points.size() < run.size() || scannedUntil == null) {
                        return CompletableFuture.completedFuture(occupied);
                    }
                    final List<SeriesRange> rest =
                            run.stream().filter(range -> range.from().isAfter(scannedUntil)).toList();
                    if (rest.isEmpty()) {
                        return CompletableFuture.completedFuture(occupied);
                    }
                    return scanRun(adapter, thingId, rest).thenApply(more -> {
                        occupied.addAll(more);
                        return occupied;
                    });
                });
    }
}
