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

import java.time.Duration;

import javax.annotation.concurrent.ThreadSafe;

import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.things.model.ThingId;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;

/**
 * Limits the WARN for a rejected measurement time to one per Thing, property and reason within a window, so a
 * device with a broken clock does not log on every update.
 */
@ThreadSafe
final class TimeFallbackWarnings {

    static final Duration WINDOW = Duration.ofMinutes(10);

    private static final long MAXIMUM_SIZE = 10_000;

    private final Cache<Key, Boolean> warned;

    TimeFallbackWarnings() {
        this(Ticker.systemTicker());
    }

    TimeFallbackWarnings(final Ticker ticker) {
        warned = Caffeine.newBuilder()
                .maximumSize(MAXIMUM_SIZE)
                .expireAfterWrite(WINDOW)
                .ticker(ticker)
                .build();
    }

    /**
     * @return whether this is the first rejection of {@code reason} for the property within the window.
     */
    boolean shouldWarn(final ThingId thingId, final JsonPointer propertyPath, final String reason) {
        return warned.asMap().putIfAbsent(new Key(thingId, propertyPath, reason), Boolean.TRUE) == null;
    }

    private record Key(ThingId thingId, JsonPointer propertyPath, String reason) {}

}
