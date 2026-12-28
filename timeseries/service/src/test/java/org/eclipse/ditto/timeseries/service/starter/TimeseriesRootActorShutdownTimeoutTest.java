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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.eclipse.ditto.internal.utils.config.DittoConfigError;
import org.eclipse.ditto.timeseries.service.handlers.TimeseriesIngestActor;
import org.junit.Test;

import com.typesafe.config.ConfigException;
import com.typesafe.config.ConfigFactory;
import com.typesafe.config.ConfigResolveOptions;

public final class TimeseriesRootActorShutdownTimeoutTest {

    @Test
    public void missingKeyFallsBackToDefault() {
        assertThat(TimeseriesRootActor.resolveShutdownTimeout(ConfigFactory.empty()))
                .isEqualTo(TimeseriesIngestActor.DEFAULT_SHUTDOWN_TIMEOUT);
    }

    @Test
    public void configuredDurationIsUsed() {
        assertThat(TimeseriesRootActor.resolveShutdownTimeout(
                ConfigFactory.parseString("ditto.timeseries.shutdown-timeout = 5s")))
                .isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    public void shippedDefaultIsTwelveSeconds() {
        assertThat(TimeseriesRootActor.resolveShutdownTimeout(ConfigFactory.parseResources("timeseries.conf")
                .resolve(ConfigResolveOptions.noSystem())))
                .isEqualTo(Duration.ofSeconds(12));
    }

    @Test
    public void zeroIsRejectedAtStartup() {
        assertThatThrownBy(() -> TimeseriesRootActor.resolveShutdownTimeout(
                ConfigFactory.parseString("ditto.timeseries.shutdown-timeout = 0s")))
                .isInstanceOf(DittoConfigError.class)
                .hasMessageContaining("ditto.timeseries.shutdown-timeout");
    }

    @Test
    public void negativeIsRejectedAtStartup() {
        assertThatThrownBy(() -> TimeseriesRootActor.resolveShutdownTimeout(
                ConfigFactory.parseString("ditto.timeseries.shutdown-timeout = -1s")))
                .isInstanceOf(DittoConfigError.class);
    }

    @Test
    public void nonDurationIsRejected() {
        assertThatThrownBy(() -> TimeseriesRootActor.resolveShutdownTimeout(
                ConfigFactory.parseString("ditto.timeseries.shutdown-timeout = soon")))
                .isInstanceOf(ConfigException.class);
    }
}
