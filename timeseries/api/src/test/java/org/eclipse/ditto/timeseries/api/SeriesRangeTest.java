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
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;

import org.eclipse.ditto.json.JsonPointer;
import org.junit.Test;

public final class SeriesRangeTest {

    private static final JsonPointer PATH = JsonPointer.of("/features/env/properties/temperature");
    private static final Instant FROM = Instant.parse("2026-01-01T06:00:00Z");
    private static final Instant TO = Instant.parse("2026-01-01T12:00:00Z");

    @Test
    public void rangesOfTheSamePathAndTimesAreEqual() {
        final SeriesRange range = new SeriesRange(PATH, FROM, TO);

        assertThat(range).isEqualTo(new SeriesRange(JsonPointer.of(PATH.toString()), FROM, TO))
                .hasSameHashCodeAs(new SeriesRange(PATH, FROM, TO));
        assertThat(range).isNotEqualTo(new SeriesRange(JsonPointer.of("/features/env/properties/humidity"), FROM, TO));
        assertThat(range).isNotEqualTo(new SeriesRange(PATH, FROM.minusSeconds(1), TO));
        assertThat(range).isNotEqualTo(new SeriesRange(PATH, FROM, TO.plusSeconds(1)));
    }

    @Test
    public void anEmptyRangeIsRejected() {
        assertThatIllegalArgumentException().isThrownBy(() -> new SeriesRange(PATH, FROM, FROM));
    }

    @Test
    public void aRangeEndingBeforeItsStartIsRejected() {
        assertThatIllegalArgumentException().isThrownBy(() -> new SeriesRange(PATH, TO, FROM));
    }

    @Test
    public void nullsAreRejected() {
        assertThatExceptionOfType(NullPointerException.class).isThrownBy(() -> new SeriesRange(null, FROM, TO));
        assertThatExceptionOfType(NullPointerException.class).isThrownBy(() -> new SeriesRange(PATH, null, TO));
        assertThatExceptionOfType(NullPointerException.class).isThrownBy(() -> new SeriesRange(PATH, FROM, null));
    }
}
