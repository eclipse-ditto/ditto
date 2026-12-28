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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.api.RetentionTiers;
import org.eclipse.ditto.timeseries.api.TimeseriesAdapter;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * What an adapter declaring {@link TimeseriesAdapter#supportsPropertyRetention()} must do, against its real backend:
 * keep each point for the retention it was written with, shorter or longer than its namespace, and read back points
 * of every retention. Extend it per adapter and implement {@link #createAdapter}.
 */
public abstract class AbstractPropertyRetentionAdapterIT {

    /**
     * The retention the namespace of the test Thing must have in the adapter {@link #createAdapter} returns.
     */
    protected static final Duration NAMESPACE_RETENTION = Duration.ofDays(90);

    /**
     * The tiers {@link #createAdapter} is called with.
     */
    protected static final RetentionTiers TIERS = RetentionTiers.of(
            List.of(Duration.ofDays(30), Duration.ofDays(90), Duration.ofDays(3650)), Duration.ofDays(3650));

    private static final String NAMESPACE = "it.retention";
    private static final JsonPointer SHORT = JsonPointer.of("/features/s/properties/rssi");
    private static final JsonPointer LONG = JsonPointer.of("/features/s/properties/voltage");
    private static final JsonPointer DEFAULT = JsonPointer.of("/features/s/properties/temperature");

    private TimeseriesAdapter adapter;
    private ThingId thingId;
    private Instant now;

    /**
     * @param tiers the tiers of per-property retention.
     * @param namespace the namespace of every test Thing; its retention must be {@link #NAMESPACE_RETENTION}.
     * @return a new, not yet initialised adapter.
     * @throws Exception if it cannot be created.
     */
    protected abstract TimeseriesAdapter createAdapter(RetentionTiers tiers, String namespace) throws Exception;

    /**
     * @return how long the backend may take to remove an expired point.
     */
    protected Duration expiryTimeout() {
        return Duration.ofMinutes(3);
    }

    @Before
    public void startAdapter() throws Exception {
        thingId = ThingId.of(NAMESPACE, "sensor-" + UUID.randomUUID().toString().substring(0, 8));
        now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        adapter = createAdapter(TIERS, NAMESPACE);
        adapter.initialize().toCompletableFuture().get(30, TimeUnit.SECONDS);
    }

    @After
    public void stopAdapter() throws Exception {
        if (adapter != null) {
            adapter.shutdown().toCompletableFuture().get(30, TimeUnit.SECONDS);
        }
    }

    @Test
    public void adapterDeclaresSupport() {
        assertThat(adapter.supportsPropertyRetention()).isTrue();
    }

    @Test
    public void pointsOfEveryRetentionAreReadBack() throws Exception {
        final Instant recent = now.minus(Duration.ofHours(1));
        write(Map.of(SHORT, Duration.ofDays(30), LONG, Duration.ofDays(3650)),
                point(SHORT, recent), point(LONG, recent), point(DEFAULT, recent));

        assertThat(count(SHORT)).isEqualTo(1);
        assertThat(count(LONG)).isEqualTo(1);
        assertThat(count(DEFAULT)).isEqualTo(1);
    }

    @Test
    public void eachPointExpiresWithItsOwnRetention() throws Exception {
        final Instant fortyDaysAgo = now.minus(Duration.ofDays(40));
        final Instant hundredDaysAgo = now.minus(Duration.ofDays(100));
        write(Map.of(SHORT, Duration.ofDays(30), LONG, Duration.ofDays(3650)),
                point(SHORT, fortyDaysAgo), point(LONG, hundredDaysAgo),
                point(DEFAULT, fortyDaysAgo), point(DEFAULT, hundredDaysAgo));

        final long deadline = System.nanoTime() + expiryTimeout().toNanos();
        while ((count(SHORT) > 0 || count(DEFAULT) > 1) && System.nanoTime() < deadline) {
            if (adapter.getExpiryInterval().isPresent()) {
                adapter.deleteExpired().toCompletableFuture().get(30, TimeUnit.SECONDS);
            }
            TimeUnit.SECONDS.sleep(2);
        }

        assertThat(count(SHORT)).as("40-day-old point kept for 30d").isZero();
        assertThat(count(DEFAULT)).as("namespace retention of 90d: the 40-day-old point only").isEqualTo(1);
        assertThat(count(LONG)).as("100-day-old point kept for 3650d, longer than its namespace").isEqualTo(1);
    }

    private void write(final Map<JsonPointer, Duration> retentions, final TimeseriesDataPoint... points)
            throws Exception {
        adapter.writeBatch(List.of(points), retentions).toCompletableFuture().get(30, TimeUnit.SECONDS);
    }

    private TimeseriesDataPoint point(final JsonPointer path, final Instant timestamp) {
        return TimeseriesDataPoint.of(thingId, path, timestamp, JsonValue.of(1), 1L, Map.of(), null);
    }

    private int count(final JsonPointer path) throws Exception {
        return adapter.scan(thingId, path, now.minus(Duration.ofDays(365)), now.plusSeconds(1), 100)
                .toCompletableFuture().get(30, TimeUnit.SECONDS).size();
    }
}
