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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.util.List;

import org.eclipse.ditto.internal.utils.persistence.mongo.config.MongoDbConfig;
import org.eclipse.ditto.timeseries.api.RetentionTiers;
import org.junit.Test;

import com.typesafe.config.ConfigFactory;

/**
 * Unit tests for {@link RetentionLabels}.
 */
public final class RetentionLabelsTest {

    private static final RetentionTiers TIERS =
            RetentionTiers.of(List.of(Duration.ofDays(30), Duration.ofDays(90), Duration.ofDays(3650)),
                    Duration.ofDays(3650));
    private static final MongoDbTimeseriesAdapterConfig TIERED = config("""
            retention = 90d
            retention-overrides { "org.eclipse.long" = 7300d, "org.eclipse.short" = 7d }
            """, TIERS);

    @Test
    public void theTiersComeFromTheSharedConfig() {
        assertThat(TIERED.getRetentionTiers()).isEqualTo(TIERS);
        assertThat(config("retention = 90d", RetentionTiers.disabled()).getRetentionTiers().isEnabled()).isFalse();
        assertThat(DefaultMongoDbTimeseriesAdapterConfig.of(mock(MongoDbConfig.class),
                ConfigFactory.parseString("retention = 90d")).getRetentionTiers())
                .isEqualTo(RetentionTiers.disabled());
    }

    @Test
    public void aPointWithoutResolvedRetentionTakesTheNamespaceRetention() {
        assertThat(RetentionLabels.retentionOf(TIERED, "org.eclipse.ditto", null)).isEqualTo(Duration.ofDays(90));
        assertThat(RetentionLabels.retentionOf(TIERED, "org.eclipse.short", null)).isEqualTo(Duration.ofDays(7));
        assertThat(RetentionLabels.retentionOf(TIERED, "org.eclipse.short", Duration.ofDays(90)))
                .isEqualTo(Duration.ofDays(90));
        assertThat(RetentionLabels.retentionOf(config("retention = unlimited", TIERS), "any", null)).isNull();
    }

    @Test
    public void collectionExpiryIsTheLongerOfMaximumAndNamespaceRetention() {
        assertThat(RetentionLabels.collectionExpiry(TIERED, "org.eclipse.ditto")).contains(Duration.ofDays(3650));
        assertThat(RetentionLabels.collectionExpiry(TIERED, "org.eclipse.long")).contains(Duration.ofDays(7300));
        assertThat(RetentionLabels.collectionExpiry(config("retention = unlimited", TIERS), "any")).isEmpty();
        assertThat(RetentionLabels.collectionExpiry(config("retention = 90d", RetentionTiers.disabled()), "any"))
                .contains(Duration.ofDays(90));
    }

    @Test
    public void onlyRetentionsShorterThanTheCollectionNeedAnIndex() {
        final Duration tenYears = Duration.ofDays(3650);

        assertThat(RetentionLabels.needsIndex(tenYears, Duration.ofDays(90))).isTrue();
        assertThat(RetentionLabels.needsIndex(tenYears, tenYears)).isFalse();
        assertThat(RetentionLabels.needsIndex(tenYears, Duration.ofDays(7300))).isFalse();
        assertThat(RetentionLabels.needsIndex(null, Duration.ofDays(30))).isTrue();
    }

    @Test
    public void labelsAreTheFormattedRetentionOrUnlimited() {
        assertThat(RetentionLabels.label(Duration.ofDays(3650))).isEqualTo("3650d");
        assertThat(RetentionLabels.label(null)).isEqualTo("unlimited");
    }

    @Test
    public void aLabelParsesBackToItsRetention() {
        for (final Duration retention : List.of(Duration.ofDays(3650), Duration.ofHours(36), Duration.ofMinutes(90),
                Duration.ofSeconds(61))) {
            assertThat(RetentionLabels.retentionOfLabel(RetentionLabels.label(retention))).contains(retention);
        }
        assertThat(RetentionLabels.retentionOfLabel("unlimited")).isEmpty();
        assertThat(RetentionLabels.retentionOfLabel("0d")).isEmpty();
        assertThat(RetentionLabels.retentionOfLabel("30x")).isEmpty();
    }

    private static MongoDbTimeseriesAdapterConfig config(final String hocon, final RetentionTiers tiers) {
        return DefaultMongoDbTimeseriesAdapterConfig.of(mock(MongoDbConfig.class), ConfigFactory.parseString(hocon),
                tiers);
    }
}
