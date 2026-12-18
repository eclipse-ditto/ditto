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
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import javax.annotation.Nullable;
import javax.annotation.concurrent.Immutable;

import org.eclipse.ditto.internal.utils.config.DittoConfigError;

import com.typesafe.config.Config;
import com.typesafe.config.ConfigException;

/**
 * The retentions a property may request in its WoT model, configured once for every adapter at
 * {@value #TIERS_CONFIG_PATH} and {@value #MAX_CONFIG_PATH}. A requested retention is capped at the maximum and
 * rounded up to the next tier, so a point is kept at least as long as requested and an adapter only ever sees a few
 * distinct retentions. Without tiers, requested retentions are ignored.
 *
 * @since 4.0.0
 */
@Immutable
public final class RetentionTiers {

    /**
     * Config path of the tier list.
     */
    public static final String TIERS_CONFIG_PATH = "ditto.timeseries.retention-tiers";

    /**
     * Config path of the longest retention a property may request.
     */
    public static final String MAX_CONFIG_PATH = "ditto.timeseries.max-property-retention";

    static final Duration DEFAULT_MAX = Duration.ofDays(3650);

    private static final RetentionTiers DISABLED = new RetentionTiers(List.of(), DEFAULT_MAX);

    private final List<Duration> tiers;
    private final Duration max;

    private RetentionTiers(final List<Duration> tiers, final Duration max) {
        this.tiers = tiers;
        this.max = max;
    }

    /**
     * @return tiers that ignore every requested retention.
     */
    public static RetentionTiers disabled() {
        return DISABLED;
    }

    /**
     * @param tiers the retentions a request is rounded up to, in any order; empty disables per-property retention.
     * @param max the longest retention a property may request.
     * @return the tiers.
     * @throws DittoConfigError if a value is no positive whole number of seconds or a tier is longer than {@code max}.
     */
    public static RetentionTiers of(final List<Duration> tiers, final Duration max) {
        checkNotNull(tiers, "tiers");
        checkNotNull(max, "max");
        requirePositiveWholeSeconds(MAX_CONFIG_PATH, max);
        for (final Duration tier : tiers) {
            requirePositiveWholeSeconds(TIERS_CONFIG_PATH, tier);
            if (tier.compareTo(max) > 0) {
                throw new DittoConfigError("Configuration <" + TIERS_CONFIG_PATH + "> contains <" + format(tier) +
                        ">, which is longer than <" + MAX_CONFIG_PATH + "> <" + format(max) + ">.");
            }
        }
        return new RetentionTiers(tiers.stream().distinct().sorted().toList(), max);
    }

    /**
     * @param rootConfig the root config of the service.
     * @return the configured tiers; disabled when none are configured.
     * @throws DittoConfigError if the configuration is invalid.
     */
    public static RetentionTiers fromConfig(final Config rootConfig) {
        checkNotNull(rootConfig, "rootConfig");
        try {
            final Duration max = rootConfig.hasPath(MAX_CONFIG_PATH)
                    ? rootConfig.getDuration(MAX_CONFIG_PATH)
                    : DEFAULT_MAX;
            final List<Duration> tiers = rootConfig.hasPath(TIERS_CONFIG_PATH)
                    ? rootConfig.getDurationList(TIERS_CONFIG_PATH)
                    : List.of();
            return of(tiers, max);
        } catch (final ConfigException e) {
            throw new DittoConfigError(e);
        }
    }

    /**
     * @return whether requested retentions apply.
     */
    public boolean isEnabled() {
        return !tiers.isEmpty();
    }

    /**
     * @return the tiers, ascending.
     */
    public List<Duration> getTiers() {
        return tiers;
    }

    /**
     * @return the longest retention a property may request; every resolved retention is at most this long.
     */
    public Duration getMaxPropertyRetention() {
        return max;
    }

    /**
     * @param requested the retention a property requests.
     * @return the retention its points are kept for: {@code requested} capped at the maximum and rounded up to the
     * next tier, or the maximum when no tier holds it.
     */
    public Duration resolve(final Duration requested) {
        checkNotNull(requested, "requested");
        final Duration capped = isCapped(requested) ? max : requested;
        return tiers.stream()
                .filter(tier -> tier.compareTo(capped) >= 0)
                .findFirst()
                .orElse(max);
    }

    /**
     * @param requested the retention a property requests.
     * @param namespaceRetention the retention of the property's namespace, {@code null} for unlimited.
     * @return the retention to keep the property's points for, or empty to keep them as long as the namespace, which
     * is the case whenever the namespace retention lies between the request and its tier: a request longer than the
     * namespace retention never ends up shorter than it, even when capped, and a shorter one never longer than it.
     */
    public Optional<Duration> resolve(final Duration requested, @Nullable final Duration namespaceRetention) {
        final Duration resolved = resolve(requested);
        if (namespaceRetention != null) {
            final boolean requestedFirst = requested.compareTo(resolved) <= 0;
            final Duration lower = requestedFirst ? requested : resolved;
            final Duration upper = requestedFirst ? resolved : requested;
            if (lower.compareTo(namespaceRetention) <= 0 && namespaceRetention.compareTo(upper) <= 0) {
                return Optional.empty();
            }
        }
        return Optional.of(resolved);
    }

    /**
     * @param requested the retention a property requests.
     * @return whether it is longer than the maximum.
     */
    public boolean isCapped(final Duration requested) {
        return requested.compareTo(max) > 0;
    }

    /**
     * @param duration a whole number of seconds.
     * @return the duration in its largest whole unit, e.g. {@code 3650d}, {@code 36h}, {@code 90m} or {@code 61s}.
     */
    public static String format(final Duration duration) {
        final long seconds = duration.getSeconds();
        if (seconds % 86_400 == 0) {
            return seconds / 86_400 + "d";
        } else if (seconds % 3_600 == 0) {
            return seconds / 3_600 + "h";
        } else if (seconds % 60 == 0) {
            return seconds / 60 + "m";
        }
        return seconds + "s";
    }

    private static void requirePositiveWholeSeconds(final String path, final Duration duration) {
        if (duration.isNegative() || duration.isZero() || duration.getNano() != 0 ||
                duration.getSeconds() > Integer.MAX_VALUE) {
            throw new DittoConfigError("Configuration <" + path + "> must hold positive whole numbers of seconds, " +
                    "of at most " + Integer.MAX_VALUE + " (a TTL in seconds), but contains <" + duration + ">.");
        }
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final RetentionTiers that = (RetentionTiers) o;
        return tiers.equals(that.tiers) && max.equals(that.max);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tiers, max);
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " [tiers=" + tiers + ", max=" + max + "]";
    }
}
