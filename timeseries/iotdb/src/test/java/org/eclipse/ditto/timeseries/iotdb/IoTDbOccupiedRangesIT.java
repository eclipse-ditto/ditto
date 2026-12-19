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
package org.eclipse.ditto.timeseries.iotdb;

import java.util.List;
import java.util.UUID;

import org.apache.iotdb.isession.ITableSession;
import org.apache.iotdb.session.TableSessionBuilder;
import org.eclipse.ditto.timeseries.api.TimeseriesAdapter;
import org.eclipse.ditto.timeseries.api.testkit.AbstractOccupiedRangesAdapterTest;
import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.BeforeClass;

import com.typesafe.config.ConfigFactory;

/**
 * Runs {@link AbstractOccupiedRangesAdapterTest}, which ingest sampling relies on, against a real IoTDB 2.x, skipped
 * unless {@code TIMESERIES_IOTDB_TEST_HOST} is set.
 */
public final class IoTDbOccupiedRangesIT extends AbstractOccupiedRangesAdapterTest {

    private static final String DATABASE = "ditto_ts_ranges_it_" + UUID.randomUUID().toString().substring(0, 8);

    private static String host;
    private static int port;

    @BeforeClass
    public static void requireIoTDb() {
        host = System.getenv("TIMESERIES_IOTDB_TEST_HOST");
        Assume.assumeTrue("TIMESERIES_IOTDB_TEST_HOST is not set; skipping the IoTDB integration test.",
                host != null && !host.isEmpty());
        final String rawPort = System.getenv("TIMESERIES_IOTDB_TEST_PORT");
        port = rawPort == null || rawPort.isEmpty() ? 6667 : Integer.parseInt(rawPort);
    }

    @AfterClass
    public static void dropTestDatabase() throws Exception {
        if (host == null || host.isEmpty()) {
            return;
        }
        try (ITableSession session = new TableSessionBuilder()
                .nodeUrls(List.of(host + ":" + port))
                .username("root")
                .password("root")
                .build()) {
            session.executeNonQueryStatement("DROP DATABASE IF EXISTS " + DATABASE);
        }
    }

    @Override
    protected TimeseriesAdapter createAdapter(final String namespace) {
        return new IoTDbTimeseriesAdapter(DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString(
                "host = \"" + host + "\"\nport = " + port + "\ndatabase = " + DATABASE)));
    }
}
