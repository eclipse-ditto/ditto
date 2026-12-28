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
package org.eclipse.ditto.timeseries.mongodb;

import java.time.Duration;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.Nullable;

import org.eclipse.ditto.timeseries.api.RetentionTiers;

/**
 * Maps the retention of a data point to its {@code meta.ret} label, the expiry of its collection and its partial TTL
 * index.
 */
final class RetentionLabels {

    static final String UNLIMITED_LABEL = "unlimited";

    private static final Pattern LABEL = Pattern.compile("(\\d{1,10})([dhms])");

    private RetentionLabels() {
        throw new AssertionError();
    }

    /**
     * @return the resolved retention of a data point, else the retention of its namespace; {@code null} for an
     * unlimited namespace retention.
     */
    @Nullable
    static Duration retentionOf(final MongoDbTimeseriesAdapterConfig config, final String namespace,
            @Nullable final Duration resolved) {
        return resolved != null ? resolved : config.getRetention(namespace).orElse(null);
    }

    /**
     * @param retention a retention, {@code null} for unlimited.
     */
    static String label(@Nullable final Duration retention) {
        return retention != null ? RetentionTiers.format(retention) : UNLIMITED_LABEL;
    }

    /**
     * @param label a stored label.
     * @return the retention the label stands for; empty for {@link #UNLIMITED_LABEL} and anything not written by
     * {@link #label}.
     */
    static Optional<Duration> retentionOfLabel(final String label) {
        final Matcher matcher = LABEL.matcher(label);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        final long amount = Long.parseLong(matcher.group(1));
        final Duration retention = switch (matcher.group(2)) {
            case "d" -> Duration.ofDays(amount);
            case "h" -> Duration.ofHours(amount);
            case "m" -> Duration.ofMinutes(amount);
            default -> Duration.ofSeconds(amount);
        };
        return retention.isZero() ? Optional.empty() : Optional.of(retention);
    }

    /**
     * @return the expiry of a whole collection: long enough for every tier, empty when the namespace keeps its data
     * forever.
     */
    static Optional<Duration> collectionExpiry(final MongoDbTimeseriesAdapterConfig config, final String namespace) {
        final RetentionTiers tiers = config.getRetentionTiers();
        if (!tiers.isEnabled()) {
            return config.getRetention(namespace);
        }
        return config.getRetention(namespace)
                .map(retention -> retention.compareTo(tiers.getMaxPropertyRetention()) > 0
                        ? retention
                        : tiers.getMaxPropertyRetention());
    }

    /**
     * @param collectionExpiry the expiry of the collection, {@code null} for none.
     * @param retention the retention of the points.
     * @return whether points with this retention need their own TTL index, because the collection would keep them
     * longer.
     */
    static boolean needsIndex(@Nullable final Duration collectionExpiry, final Duration retention) {
        return collectionExpiry == null || retention.compareTo(collectionExpiry) < 0;
    }
}
