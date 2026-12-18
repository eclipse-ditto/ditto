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

import org.eclipse.ditto.json.JsonPointer;
import org.junit.Test;

public final class PathWindowsTest {

    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final Instant TEN = Instant.parse("2026-01-01T10:00:00Z");

    @Test
    public void windowsAfterTheNewestCurrentOneAreKnownToBeEmpty() {
        final TimeseriesIngestActor.PathWindows underTest = currentAtTen();

        assertThat(underTest.isKnown(TEN.plus(MINUTE.multipliedBy(2)))).isTrue();
        assertThat(underTest.isStored(TEN.plus(MINUTE.multipliedBy(2)))).isFalse();
        assertThat(underTest.isKnown(TEN.minus(MINUTE))).isFalse();
    }

    @Test
    public void windowsADirectWriteCouldAlreadyHoldAreNotKnownToBeEmpty() {
        final TimeseriesIngestActor.PathWindows underTest = currentAtTen();

        assertThat(underTest.isKnown(TEN.plus(MINUTE))).as("a direct write may lie up to a minute ahead").isFalse();
        assertThat(underTest.isKnown(TEN.plus(MINUTE.multipliedBy(2)))).isTrue();
    }

    @Test
    public void aStoredWindowDroppedFromMemoryIsNoLongerKnownToBeEmpty() {
        final TimeseriesIngestActor.PathWindows underTest = currentAtTen();
        for (int minute = 1; minute <= 70; minute++) {
            underTest.remember(TEN.plus(MINUTE.multipliedBy(minute)));
        }

        assertThat(underTest.isStored(TEN.plus(MINUTE))).isFalse();
        assertThat(underTest.isKnown(TEN.plus(MINUTE))).as("dropped, so it must be looked up").isFalse();
        assertThat(underTest.isKnown(TEN.plus(MINUTE.multipliedBy(6)))).isFalse();
        assertThat(underTest.isKnown(TEN.plus(MINUTE.multipliedBy(7)))).isTrue();
        assertThat(underTest.isKnown(TEN.plus(MINUTE.multipliedBy(71)))).isTrue();
    }

    @Test
    public void aForgottenWindowAfterTheNewestCurrentOneIsLookedUpAgain() {
        final TimeseriesIngestActor.PathWindows underTest = currentAtTen();
        final Instant later = TEN.plus(MINUTE.multipliedBy(5));
        underTest.remember(later);

        underTest.forget(later);

        assertThat(underTest.isStored(later)).isFalse();
        assertThat(underTest.isKnown(later)).as("its write may have stored a point").isFalse();
        assertThat(underTest.isKnown(later.plus(MINUTE))).isTrue();
    }

    @Test
    public void aForgottenWindowBeforeTheNewestCurrentOneIsLookedUpAgain() {
        final TimeseriesIngestActor.PathWindows underTest = currentAtTen();
        underTest.remember(TEN);

        underTest.forget(TEN);

        assertThat(underTest.isKnown(TEN)).isFalse();
        assertThat(underTest.isKnown(TEN.plus(MINUTE.multipliedBy(2)))).isTrue();
    }

    private static TimeseriesIngestActor.PathWindows currentAtTen() {
        final TimeseriesIngestActor.PathWindows windows = new TimeseriesIngestActor.PathWindows(MINUTE);
        windows.decided(new TimeseriesIngestActor.Window(JsonPointer.of("/features/b/properties/voltage"), MINUTE,
                TEN, TEN.plus(MINUTE)), TEN.plusSeconds(30));
        return windows;
    }
}
