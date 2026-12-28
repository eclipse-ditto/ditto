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

import java.time.Duration;
import java.util.List;

import org.eclipse.ditto.internal.utils.config.DittoConfigError;
import org.junit.Test;

import com.typesafe.config.ConfigFactory;

import nl.jqno.equalsverifier.EqualsVerifier;
import nl.jqno.equalsverifier.Warning;

/**
 * Unit tests for {@link RetentionTiers}.
 */
public final class RetentionTiersTest {

    private static final RetentionTiers TIERS = fromConfig("""
            ditto.timeseries.retention-tiers = [ 3650d, 30d, 90d, 365d, 90d ]
            ditto.timeseries.max-property-retention = 3650d
            """);

    @Test
    public void hashCodeAndEquals() {
        EqualsVerifier.forClass(RetentionTiers.class).usingGetClass().suppress(Warning.NULL_FIELDS).verify();
    }

    @Test
    public void tiersAreSortedAndDistinct() {
        assertThat(TIERS.getTiers()).containsExactly(days(30), days(90), days(365), days(3650));
        assertThat(TIERS.isEnabled()).isTrue();
    }

    @Test
    public void absentOrEmptyTiersAreDisabled() {
        assertThat(fromConfig("")).isEqualTo(RetentionTiers.disabled());
        assertThat(fromConfig("ditto.timeseries.retention-tiers = []").isEnabled()).isFalse();
        assertThat(RetentionTiers.disabled().getMaxPropertyRetention()).isEqualTo(days(3650));
    }

    @Test
    public void requestedRetentionIsRoundedUpToTheNextTier() {
        assertThat(TIERS.resolve(Duration.ofSeconds(1))).isEqualTo(days(30));
        assertThat(TIERS.resolve(days(1))).isEqualTo(days(30));
        assertThat(TIERS.resolve(days(30))).isEqualTo(days(30));
        assertThat(TIERS.resolve(days(45))).isEqualTo(days(90));
        assertThat(TIERS.resolve(days(366))).isEqualTo(days(3650));
    }

    @Test
    public void resolvingATierAgainKeepsIt() {
        for (final Duration tier : TIERS.getTiers()) {
            assertThat(TIERS.resolve(tier)).isEqualTo(tier);
        }
    }

    @Test
    public void requestedRetentionAboveTheMaximumIsCapped() {
        assertThat(TIERS.isCapped(days(7300))).isTrue();
        assertThat(TIERS.isCapped(days(3650))).isFalse();
        assertThat(TIERS.resolve(days(7300))).isEqualTo(days(3650));
    }

    @Test
    public void aRetentionAboveTheLargestTierIsKeptForTheMaximum() {
        final RetentionTiers underTest = RetentionTiers.of(List.of(days(30), days(365)), days(3650));

        assertThat(underTest.resolve(days(400))).isEqualTo(days(3650));
    }

    @Test
    public void aRequestShorterThanTheNamespaceKeepsItsTier() {
        assertThat(TIERS.resolve(days(20), days(90))).contains(days(30));
        assertThat(TIERS.resolve(days(45), days(90))).as("the namespace is the tier").isEmpty();
        assertThat(TIERS.resolve(days(3650), null)).contains(days(3650));
    }

    @Test
    public void aRequestShorterThanTheNamespaceIsNeverKeptLongerThanTheNamespace() {
        assertThat(TIERS.resolve(days(45), days(60))).isEmpty();
        assertThat(TIERS.resolve(days(60), days(60))).isEmpty();
        assertThat(TIERS.resolve(days(91), days(120))).isEmpty();
        assertThat(TIERS.resolve(days(20), days(31))).contains(days(30));
    }

    @Test
    public void aRequestLongerThanTheNamespaceIsNeverKeptShorterThanTheNamespace() {
        assertThat(TIERS.resolve(days(3650), days(90))).contains(days(3650));
        assertThat(TIERS.resolve(days(10950), days(7300))).as("capped below the namespace").isEmpty();
        assertThat(TIERS.resolve(days(100), days(90))).contains(days(365));
    }

    @Test
    public void aCappedRequestIsNeverKeptShorterThanTheNamespace() {
        assertThat(TIERS.resolve(days(5000), days(7300))).as("request between maximum and namespace").isEmpty();
        assertThat(TIERS.resolve(days(5000), days(5000))).isEmpty();
        assertThat(TIERS.resolve(days(5000), days(3650))).isEmpty();
        assertThat(TIERS.resolve(days(5000), days(3649))).contains(days(3650));
        assertThat(TIERS.resolve(days(36500), null)).as("unlimited namespace").isEmpty();
    }

    @Test
    public void formatUsesTheLargestWholeUnit() {
        assertThat(RetentionTiers.format(days(3650))).isEqualTo("3650d");
        assertThat(RetentionTiers.format(Duration.ofHours(36))).isEqualTo("36h");
        assertThat(RetentionTiers.format(Duration.ofMinutes(90))).isEqualTo("90m");
        assertThat(RetentionTiers.format(Duration.ofSeconds(61))).isEqualTo("61s");
    }

    @Test
    public void aTierLongerThanTheMaximumIsRejected() {
        assertThatExceptionOfType(DittoConfigError.class).isThrownBy(() -> fromConfig("""
                ditto.timeseries.retention-tiers = [ 30d, 7300d ]
                ditto.timeseries.max-property-retention = 3650d
                """)).withMessageContaining("7300d").withMessageContaining("3650d");
    }

    @Test
    public void invalidValuesAreRejected() {
        for (final String tiers : List.of("[ 0d ]", "[ -1d ]", "[ 1500ms ]", "[ \"often\" ]", "30d")) {
            assertThatExceptionOfType(DittoConfigError.class)
                    .as("tiers %s", tiers)
                    .isThrownBy(() -> fromConfig("ditto.timeseries.retention-tiers = " + tiers));
        }
        assertThatExceptionOfType(DittoConfigError.class).isThrownBy(() -> fromConfig("""
                ditto.timeseries.retention-tiers = [ 30d ]
                ditto.timeseries.max-property-retention = 0d
                """));
        assertThatExceptionOfType(DittoConfigError.class).as("longer than a TTL in seconds can hold")
                .isThrownBy(() -> fromConfig("""
                        ditto.timeseries.retention-tiers = [ 30d ]
                        ditto.timeseries.max-property-retention = 30000d
                        """));
    }

    private static RetentionTiers fromConfig(final String hocon) {
        return RetentionTiers.fromConfig(ConfigFactory.parseString(hocon));
    }

    private static Duration days(final long days) {
        return Duration.ofDays(days);
    }
}
