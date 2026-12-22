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

import java.time.Instant;

import org.eclipse.ditto.json.JsonPointer;

/**
 * The half-open time range {@code [from, to)} of one property of a Thing.
 *
 * @param path the feature-property pointer identifying the series.
 * @param from the inclusive start.
 * @param to the exclusive end, after {@code from}.
 * @since 4.0.0
 */
public record SeriesRange(JsonPointer path, Instant from, Instant to) {

    /**
     * @throws NullPointerException if any argument is {@code null}.
     * @throws IllegalArgumentException if {@code to} is not after {@code from}.
     */
    public SeriesRange {
        checkNotNull(path, "path");
        checkNotNull(from, "from");
        checkNotNull(to, "to");
        if (!to.isAfter(from)) {
            throw new IllegalArgumentException("The end <" + to + "> must be after the start <" + from + ">.");
        }
    }
}
