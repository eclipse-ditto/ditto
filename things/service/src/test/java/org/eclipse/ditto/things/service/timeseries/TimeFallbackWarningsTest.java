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
package org.eclipse.ditto.things.service.timeseries;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.things.model.ThingId;
import org.junit.Test;

public final class TimeFallbackWarningsTest {

    private static final ThingId THING = ThingId.of("org.eclipse.ditto:meter");
    private static final JsonPointer PROPERTY = JsonPointer.of("/features/env/properties/temperature");

    private final AtomicLong nanos = new AtomicLong();
    private final TimeFallbackWarnings warnings = new TimeFallbackWarnings(nanos::get);

    @Test
    public void warnsOncePerThingPropertyAndReasonWithinTheWindow() {
        assertThat(warnings.shouldWarn(THING, PROPERTY, "future")).isTrue();
        assertThat(warnings.shouldWarn(THING, PROPERTY, "future")).isFalse();

        assertThat(warnings.shouldWarn(THING, PROPERTY, "past")).isTrue();
        assertThat(warnings.shouldWarn(THING, JsonPointer.of("/features/env/properties/humidity"), "future"))
                .isTrue();
        assertThat(warnings.shouldWarn(ThingId.of("org.eclipse.ditto:other"), PROPERTY, "future")).isTrue();
    }

    @Test
    public void warnsAgainAfterTheWindow() {
        assertThat(warnings.shouldWarn(THING, PROPERTY, "invalid")).isTrue();

        nanos.addAndGet(TimeFallbackWarnings.WINDOW.toNanos() - 1);
        assertThat(warnings.shouldWarn(THING, PROPERTY, "invalid")).isFalse();

        nanos.addAndGet(1);
        assertThat(warnings.shouldWarn(THING, PROPERTY, "invalid")).isTrue();
    }
}
