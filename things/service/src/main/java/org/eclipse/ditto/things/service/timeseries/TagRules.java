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

import java.util.Optional;

import org.eclipse.ditto.internal.utils.metrics.DittoMetrics;
import org.eclipse.ditto.internal.utils.metrics.instruments.counter.Counter;
import org.eclipse.ditto.json.JsonPointer;

/**
 * Reading a tag needs READ on the Thing field its key names, so a tag key must be a Thing path, and its placeholders
 * may read no other field, which {@link TagExpressionResolver} enforces.
 */
final class TagRules {

    static final Counter TAGS_SKIPPED = DittoMetrics.counter("timeseries_ingest_tags_skipped");

    private TagRules() {
        throw new AssertionError();
    }

    /**
     * @param key the declared tag key.
     * @return the Thing field the key names, or empty if the key is no Thing path.
     */
    static Optional<JsonPointer> fieldOf(final String key) {
        try {
            final JsonPointer pointer = JsonPointer.of(key);
            return pointer.isEmpty() ? Optional.empty() : Optional.of(pointer);
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }
}
