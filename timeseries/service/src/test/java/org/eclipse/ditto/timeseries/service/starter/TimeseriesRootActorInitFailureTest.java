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
package org.eclipse.ditto.timeseries.service.starter;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CompletionException;

import org.eclipse.ditto.internal.utils.config.DittoConfigError;
import org.junit.Test;

public final class TimeseriesRootActorInitFailureTest {

    @Test
    public void aConfigErrorEndsTheRetries() {
        assertThat(TimeseriesRootActor.causedByConfigError(new DittoConfigError("MongoDB 6.0"))).isTrue();
        assertThat(TimeseriesRootActor.causedByConfigError(
                new CompletionException(new DittoConfigError("MongoDB 6.0")))).isTrue();
    }

    @Test
    public void anyOtherFailureIsRetried() {
        assertThat(TimeseriesRootActor.causedByConfigError(new IllegalStateException("unreachable"))).isFalse();
        assertThat(TimeseriesRootActor.causedByConfigError(
                new CompletionException(new RuntimeException("timeout")))).isFalse();
        assertThat(TimeseriesRootActor.causedByConfigError(null)).isFalse();
    }
}
