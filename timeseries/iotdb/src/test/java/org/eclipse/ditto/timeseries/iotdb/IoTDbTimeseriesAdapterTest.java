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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import javax.annotation.Nullable;

import org.apache.iotdb.isession.ITableSession;
import org.apache.iotdb.isession.SessionDataSet;
import org.apache.iotdb.isession.pool.ITableSessionPool;
import org.apache.iotdb.rpc.IoTDBConnectionException;
import org.apache.iotdb.rpc.StatementExecutionException;
import org.apache.tsfile.enums.ColumnCategory;
import org.apache.tsfile.write.record.Tablet;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.api.HealthStatus;
import org.eclipse.ditto.timeseries.api.RetentionTiers;
import org.eclipse.ditto.timeseries.iotdb.IoTDbSql.TagType;
import org.eclipse.ditto.timeseries.model.Aggregation;
import org.eclipse.ditto.timeseries.model.CrossThingTimeseriesQuery;
import org.eclipse.ditto.timeseries.model.FillStrategy;
import org.eclipse.ditto.timeseries.model.GroupBy;
import org.eclipse.ditto.timeseries.model.TimeseriesCursor;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.eclipse.ditto.timeseries.model.TimeseriesQuery;
import org.eclipse.ditto.timeseries.model.TimeseriesQueryInvalidException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.typesafe.config.ConfigFactory;

/**
 * Unit tests for {@link IoTDbTimeseriesAdapter} without a live IoTDB.
 */
public final class IoTDbTimeseriesAdapterTest {

    private static final RetentionTiers TIERS = RetentionTiers.of(List.of(Duration.ofDays(30), Duration.ofDays(90)),
            Duration.ofDays(3650));
    private static final ThingId THING_ID = ThingId.of("org.eclipse.ditto", "sensor-1");
    private static final JsonPointer PATH = JsonPointer.of("/features/env/properties/temperature");
    private static final Instant FROM = Instant.parse("2026-01-14T10:00:00Z");
    private static final Instant TO = Instant.parse("2026-01-14T11:00:00Z");
    private static final String TABLE = "ts_org_2eeclipse_2editto";

    private ITableSessionPool pool;
    private ITableSession session;
    private IoTDbTimeseriesAdapter adapter;

    @Before
    public void setUp() throws Exception {
        pool = mock(ITableSessionPool.class);
        session = mock(ITableSession.class);
        when(pool.getSession()).thenReturn(session);
        adapter = IoTDbTimeseriesAdapter.forTesting(pool, DefaultIoTDbTimeseriesAdapterConfig.of(
                ConfigFactory.parseString("query-timeout = 300ms\nmax-sessions = 2")));
    }

    @After
    public void tearDown() {
        adapter.shutdown().toCompletableFuture().join();
    }

    @Test
    public void advertisesNativeQueryCrossThingAndPushedDownAggregations() {
        assertThat(adapter.capabilities().supportsNativeQuery()).isTrue();
        assertThat(adapter.capabilities().supportsNativeCrossThingQuery()).isTrue();
        assertThat(adapter.capabilities().getPushableAggregations()).containsExactlyInAnyOrder(Aggregation.AVG,
                Aggregation.MIN, Aggregation.MAX, Aggregation.SUM, Aggregation.COUNT, Aggregation.FIRST,
                Aggregation.LAST, Aggregation.STDDEV, Aggregation.DERIVATIVE, Aggregation.RATE);
        assertThat(adapter.capabilities().getNativeFillStrategies()).isEmpty();
    }

    @Test
    public void rejectsNullConfig() {
        assertThatNullPointerException().isThrownBy(() -> new IoTDbTimeseriesAdapter((IoTDbTimeseriesAdapterConfig) null));
    }

    @Test
    public void operationsFailBeforeInitialize() {
        final IoTDbTimeseriesAdapter uninitialised =
                new IoTDbTimeseriesAdapter(DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.empty()));

        assertThat(uninitialised.getHealth()).isEqualTo(HealthStatus.DOWN);
        assertThat(uninitialised.checkHealth().toCompletableFuture().join()).isEqualTo(HealthStatus.DOWN);
        assertThatThrownBy(() -> uninitialised.query(TimeseriesQuery.of(THING_ID, List.of(PATH), FROM, TO))
                .toCompletableFuture().join()).hasCauseInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> uninitialised.write(point(JsonValue.of(1))).toCompletableFuture().join())
                .hasCauseInstanceOf(IllegalStateException.class);
    }

    @Test
    public void checkHealthIsUpWhenIoTDbAnswersThePing() throws Exception {
        final SessionDataSet dataSet = mock(SessionDataSet.class);
        when(session.executeQueryStatement("SELECT 1")).thenReturn(dataSet);

        assertThat(adapter.checkHealth().toCompletableFuture().join()).isEqualTo(HealthStatus.UP);
        verify(session).close();
    }

    @Test
    public void checkHealthIsDownWhenNoSessionCanBeObtained() throws Exception {
        when(pool.getSession()).thenThrow(new IoTDBConnectionException("unreachable"));

        assertThat(adapter.checkHealth().toCompletableFuture().join()).isEqualTo(HealthStatus.DOWN);
    }

    @Test
    public void checkHealthIsDownWhenThePingHangs() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        when(session.executeQueryStatement("SELECT 1")).thenAnswer(invocation -> {
            release.await(10, TimeUnit.SECONDS);
            return mock(SessionDataSet.class);
        });

        final long start = System.nanoTime();
        assertThat(adapter.checkHealth().toCompletableFuture().join()).isEqualTo(HealthStatus.DOWN);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        release.countDown();
    }

    @Test
    public void shutdownClosesThePoolAndIsIdempotent() {
        adapter.shutdown().toCompletableFuture().join();
        adapter.shutdown().toCompletableFuture().join();

        verify(pool).close();
        assertThat(adapter.getHealth()).isEqualTo(HealthStatus.DOWN);
    }

    @Test
    public void unsupportedQueryShapesAreRejectedWithoutTouchingIoTDb() throws Exception {
        for (final TimeseriesQuery query : List.of(
                TimeseriesQuery.of(THING_ID, List.of(PATH), FROM, TO, Duration.ofDays(1), Aggregation.AVG, null,
                        null, ZoneId.of("Europe/Berlin")),
                TimeseriesQuery.of(THING_ID, List.of(PATH), FROM, TO, null, Aggregation.PERCENTILE, null, null,
                        null, 50.0),
                TimeseriesQuery.of(THING_ID, List.of(PATH), FROM, TO, null, Aggregation.INTEGRAL, null, null,
                        null))) {
            assertThatThrownBy(() -> adapter.query(query).toCompletableFuture().join())
                    .isInstanceOf(CompletionException.class)
                    .hasCauseInstanceOf(TimeseriesQueryInvalidException.class);
        }
        verify(pool, never()).getSession();
    }

    @Test
    public void gapFillIsBoundedByTheResultCeiling() {
        final LinkedHashMap<Instant, JsonValue> byBucket = new LinkedHashMap<>();
        byBucket.put(FROM, JsonValue.of(1.0));
        byBucket.put(FROM.plus(Duration.ofMinutes(10)), JsonValue.of(11.0));

        assertThat(IoTDbTimeseriesAdapter.filledBuckets(byBucket, Duration.ofMinutes(1), FillStrategy.LINEAR, 11,
                PATH)).hasSize(11);
        assertThat(IoTDbTimeseriesAdapter.filledBuckets(byBucket, Duration.ofMinutes(1), null, 2, PATH))
                .hasSize(2);
        assertThatThrownBy(() -> IoTDbTimeseriesAdapter.filledBuckets(byBucket, Duration.ofMinutes(1),
                FillStrategy.PREVIOUS, 10, PATH)).isInstanceOf(TimeseriesQueryInvalidException.class);
    }

    @Test
    public void crossThingWithoutAnyPermittedThingDoesNotQuery() throws Exception {
        final CrossThingTimeseriesQuery query = crossThing(List.of());

        assertThat(adapter.queryCrossThing(query, Map.of()).toCompletableFuture().join()).isEmpty();
        assertThat(adapter.queryCrossThing(query, Map.of(PATH, List.of())).toCompletableFuture().join())
                .isEmpty();
        verify(pool, never()).getSession();
    }

    @Test
    public void createTableStatementDeclaresTheSchema() {
        assertThat(IoTDbTimeseriesAdapter.createTableStatement(TABLE, "86400000")).isEqualTo(
                "CREATE TABLE IF NOT EXISTS \"" + TABLE + "\" (\"thing_id\" STRING TAG, \"path\" STRING TAG, " +
                        "\"value_double\" DOUBLE FIELD, \"value_text\" STRING FIELD, \"value_bool\" BOOLEAN FIELD, " +
                        "\"revision\" INT64 FIELD, \"unit\" STRING FIELD, \"rev_slot\" STRING TAG) WITH (TTL=86400000)");
    }

    @Test
    public void rawReadStatementPagesByTime() {
        final String where = IoTDbTimeseriesAdapter.seriesWhere(THING_ID, PATH, FROM, TO);
        assertThat(where).isEqualTo("\"thing_id\" = 'org.eclipse.ditto:sensor-1' AND " +
                "\"path\" = '/features/env/properties/temperature' AND time >= 1768384800000 AND " +
                "time < 1768388400000");

        assertThat(IoTDbTimeseriesAdapter.rawReadStatement(TABLE, "w", null, false))
                .isEqualTo("SELECT * FROM \"" + TABLE + "\" WHERE w ORDER BY time ASC");
        assertThat(IoTDbTimeseriesAdapter.rawReadStatement(TABLE, "w", TimeseriesCursor.of(FROM, 7L), true))
                .isEqualTo("SELECT * FROM \"" + TABLE + "\" WHERE w AND time <= 1768384800000 AND " +
                        "(time < 1768384800000 OR \"revision\" < 7) ORDER BY time DESC");
    }

    @Test
    public void userTextInTheSeriesFilterIsQuoted() {
        final JsonPointer path = JsonPointer.of("/features/x'; DROP TABLE t; --/properties/y");

        assertThat(IoTDbTimeseriesAdapter.seriesWhere(THING_ID, path, FROM, TO))
                .contains("\"path\" = '/features/x''; DROP TABLE t; --/properties/y'");
    }

    @Test
    public void bucketAggregationStatementGroupsOnTheSharedGrid() {
        assertThat(IoTDbTimeseriesAdapter.bucketAggregationStatement(TABLE, "w", Duration.ofMinutes(15),
                Aggregation.COUNT)).isEqualTo("SELECT date_bin(900000ms, time, 946684800000) AS b, count(*) AS v, " +
                "first(\"unit\", time) AS u FROM \"" + TABLE + "\" WHERE w GROUP BY 1 ORDER BY 1");
        assertThat(IoTDbTimeseriesAdapter.aggregateExpression(Aggregation.LAST))
                .isEqualTo("last(\"value_double\", time)");
        assertThat(IoTDbTimeseriesAdapter.aggregateExpression(Aggregation.STDDEV))
                .isEqualTo("stddev_samp(\"value_double\")");
    }

    @Test
    public void derivativeStatementUsesLag() {
        assertThat(IoTDbTimeseriesAdapter.derivativeStatement(TABLE, "w", null, false)).isEqualTo(
                "SELECT t, (v - pv) * 1000.0 / dt AS d FROM (SELECT t, v, LAG(v) OVER (ORDER BY t) AS pv, " +
                        "CAST(t AS INT64) - CAST(LAG(t) OVER (ORDER BY t) AS INT64) AS dt FROM (" +
                        "SELECT time AS t, \"value_double\" AS v FROM \"" + TABLE + "\" WHERE w AND " +
                        "\"value_double\" IS NOT NULL)) WHERE dt > 0 ORDER BY t");
        assertThat(IoTDbTimeseriesAdapter.derivativeStatement(TABLE, "w", Duration.ofMinutes(1), true))
                .contains("(CASE WHEN v < pv THEN v ELSE v - pv END) * 1000.0 / dt")
                .contains("SELECT date_bin(60000ms, time, 946684800000) AS t, last(\"value_double\", time) AS v")
                .contains("GROUP BY 1");
    }

    @Test
    public void pathAccessIsRestrictedPerPath() {
        final JsonPointer other = JsonPointer.of("/features/env/properties/humidity");
        final Map<JsonPointer, Collection<ThingId>> readable = new LinkedHashMap<>();
        readable.put(PATH, List.of(THING_ID, ThingId.of("org.eclipse.ditto", "o'neil")));
        readable.put(other, List.of(THING_ID));

        assertThat(IoTDbTimeseriesAdapter.pathAccessPredicate(readable)).isEqualTo(
                "((\"path\" = '" + PATH + "' AND \"thing_id\" IN ('org.eclipse.ditto:sensor-1', " +
                        "'org.eclipse.ditto:o''neil')) OR (\"path\" = '" + other + "' AND \"thing_id\" IN " +
                        "('org.eclipse.ditto:sensor-1')))");
        assertThat(IoTDbTimeseriesAdapter.pathAccessPredicate(Map.of())).isEqualTo(IoTDbTagPredicates.FALSE);
    }

    @Test
    public void crossThingStatementGroupsBySeriesKeyThenBucket() {
        final String building = IoTDbSql.tagColumn("attributes/building", TagType.STRING);
        final CrossThingTimeseriesQuery query = CrossThingTimeseriesQuery.of("org.eclipse.ditto", List.of(PATH),
                FROM, TO, Duration.ofHours(1), Aggregation.AVG,
                List.of(GroupBy.thingId(), GroupBy.tag("attributes/building")),
                "eq(attributes/building,'A')", null, null, null);

        final IoTDbTimeseriesAdapter.CrossThingStatement statement = IoTDbTimeseriesAdapter.crossThingStatement(
                TABLE, query, Map.of(PATH, List.of(THING_ID)), Set.of(building));

        assertThat(statement.keyColumns()).containsExactly("p", "t", "g1_0");
        assertThat(statement.sql()).isEqualTo("SELECT date_bin(3600000ms, time, 946684800000) AS b, " +
                "\"path\" AS p, \"thing_id\" AS t, \"" + building + "\" AS g1_0, avg(\"value_double\") AS v, " +
                "first(\"unit\", time) AS u FROM \"" + TABLE + "\" WHERE (time >= 1768384800000 AND " +
                "time < 1768388400000 AND \"value_double\" IS NOT NULL AND (\"path\" = '" + PATH + "' AND " +
                "\"thing_id\" IN ('org.eclipse.ditto:sensor-1')) AND (\"" + building + "\" IS NOT NULL AND \"" +
                building + "\" = 'A')) GROUP BY 1, 2, 3, 4 ORDER BY 2, 3, 4, 1");
    }

    @Test
    public void discoveryStatementHasNoThingRestriction() {
        final String sql = IoTDbTimeseriesAdapter.discoveryStatement(TABLE, crossThing(List.of()), Set.of(), 11);

        assertThat(sql).isEqualTo("SELECT \"thing_id\" AS t, \"path\" AS p FROM \"" + TABLE + "\" WHERE " +
                "(time >= 1768384800000 AND time < 1768388400000 AND \"value_double\" IS NOT NULL AND " +
                "\"path\" IN ('" + PATH + "')) GROUP BY 1, 2 ORDER BY 1, 2 LIMIT 11");
    }

    @Test
    public void storedRevisionsStatementLooksUpTheBatchTimestampsOfTheThing() {
        final IoTDbTimeseriesAdapter.Row first = IoTDbTimeseriesAdapter.Row.of(
                TimeseriesDataPoint.of(THING_ID, PATH, FROM, JsonValue.of(1), 3L, Map.of(), null));
        final IoTDbTimeseriesAdapter.Row second = IoTDbTimeseriesAdapter.Row.of(
                TimeseriesDataPoint.of(THING_ID, JsonPointer.of("/features/env/properties/humidity"), FROM,
                        JsonValue.of(2), 3L, Map.of(), null));

        assertThat(IoTDbTimeseriesAdapter.storedRevisionsStatement(TABLE, List.of(first, second)))
                .isEqualTo("SELECT \"path\", time, \"revision\", \"rev_slot\" FROM \"" + TABLE + "\" WHERE " +
                        "\"thing_id\" = 'org.eclipse.ditto:sensor-1' AND time IN (1768384800000)");
    }

    @Test
    public void tabletCarriesTypedValuesAndTagColumns() {
        final TimeseriesDataPoint dataPoint = TimeseriesDataPoint.of(THING_ID, PATH, FROM, JsonValue.of("on"), 3L,
                Map.of("attributes/floor", JsonValue.of(2), "attributes/name", JsonValue.of("x")), "cel");
        final IoTDbTimeseriesAdapter.Row row = IoTDbTimeseriesAdapter.Row.of(dataPoint);
        final Map<String, TagType> tagColumns = new TreeMap<>();
        row.tags().forEach((column, typed) -> tagColumns.put(column, typed.type()));

        final Tablet tablet = IoTDbTimeseriesAdapter.toTablet(TABLE, List.of(row), tagColumns);

        assertThat(row.tags()).containsOnlyKeys(IoTDbSql.tagColumn("attributes/floor", TagType.NUMBER),
                IoTDbSql.tagColumn("attributes/name", TagType.STRING));
        assertThat(tablet.getRowSize()).isEqualTo(1);
        assertThat(tablet.getTimestamp(0)).isEqualTo(FROM.toEpochMilli());
        assertThat(tablet.getValue(0, 3).toString()).isEqualTo("on");
        assertThat(tablet.isNull(0, 2)).isTrue();
        assertThat(tablet.getValue(0, 5)).isEqualTo(3L);
        assertThat(tablet.isNull(0, 7)).isTrue();
        assertThat(tablet.getValue(0, 8)).isEqualTo(2.0);
        assertThat(tablet.getValue(0, 9).toString()).isEqualTo("x");
    }

    @Test
    public void tabletCarriesTheRetentionLabelAsTag() {
        final IoTDbTimeseriesAdapter.Row row = IoTDbTimeseriesAdapter.Row.of(point(JsonValue.of(1)))
                .withRetention("3650d");

        final Tablet tablet = IoTDbTimeseriesAdapter.toTablet(TABLE, List.of(row), Map.of(), true);

        assertThat(tablet.getSchemas().get(8).getMeasurementName()).isEqualTo(IoTDbSql.COL_RETENTION);
        assertThat(tablet.getColumnTypes().get(8)).isEqualTo(ColumnCategory.TAG);
        assertThat(tablet.getValue(0, 8).toString()).isEqualTo("3650d");
    }

    @Test
    public void expiryAlwaysRuns() {
        assertThat(new IoTDbTimeseriesAdapter(DefaultIoTDbTimeseriesAdapterConfig.of(
                ConfigFactory.parseString("retention = 90d"))).getExpiryInterval()).contains(Duration.ofDays(7));
        assertThat(new IoTDbTimeseriesAdapter(DefaultIoTDbTimeseriesAdapterConfig.of(
                ConfigFactory.parseString("retention-sweep-interval = 6h"), TIERS)).getExpiryInterval())
                .contains(Duration.ofHours(6));
    }

    @Test
    public void withoutTiersStoredLabelsShorterThanTheNamespaceAreSwept() {
        final DefaultIoTDbTimeseriesAdapterConfig config =
                DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString("retention = 90d"));

        assertThat(IoTDbTimeseriesAdapter.deleteExpiredStatements(config, TABLE, "ns", List.of("30d", "90d", "3650d"),
                FROM)).containsExactly(deleteStatement(Duration.ofDays(30), "30d"));
    }

    @Test
    public void everyLabelShorterThanTheTableTtlIsSweptInAscendingRetention() {
        final DefaultIoTDbTimeseriesAdapterConfig config = DefaultIoTDbTimeseriesAdapterConfig.of(
                ConfigFactory.parseString("retention = 90d"), TIERS);

        assertThat(IoTDbTimeseriesAdapter.deleteExpiredStatements(config, TABLE, "ns",
                List.of("90d", "3650d", "30d", "unlimited", "30d"), FROM)).containsExactly(
                deleteStatement(Duration.ofDays(30), "30d"),
                deleteStatement(Duration.ofDays(90), "90d"));
    }

    @Test
    public void labelsNoLongerConfiguredAreSwept() {
        final DefaultIoTDbTimeseriesAdapterConfig config = DefaultIoTDbTimeseriesAdapterConfig.of(
                ConfigFactory.parseString("retention = 90d"), TIERS);

        assertThat(IoTDbTimeseriesAdapter.deleteExpiredStatements(config, TABLE, "ns", List.of("7d", "12h"), FROM))
                .containsExactly(deleteStatement(Duration.ofHours(12), "12h"),
                        deleteStatement(Duration.ofDays(7), "7d"),
                        deleteStatement(Duration.ofDays(30), "30d"),
                        deleteStatement(Duration.ofDays(90), "90d"));
    }

    @Test
    public void configuredLabelsAreSweptWithoutStoredOnes() {
        final DefaultIoTDbTimeseriesAdapterConfig config = DefaultIoTDbTimeseriesAdapterConfig.of(
                ConfigFactory.parseString("retention = 90d"), TIERS);

        assertThat(IoTDbTimeseriesAdapter.deleteExpiredStatements(config, TABLE, "ns", List.of(), FROM))
                .containsExactly(deleteStatement(Duration.ofDays(30), "30d"),
                        deleteStatement(Duration.ofDays(90), "90d"));
    }

    @Test
    public void theLongestLabelIsSweptWhenTheNamespaceKeepsLonger() {
        final DefaultIoTDbTimeseriesAdapterConfig config = DefaultIoTDbTimeseriesAdapterConfig.of(
                ConfigFactory.parseString("retention = 5000d"), TIERS);

        assertThat(IoTDbTimeseriesAdapter.deleteExpiredStatements(config, TABLE, "ns",
                List.of("30d", "90d", "3650d", "5000d"), FROM))
                .hasSize(3)
                .last().asString().endsWith("\"ret\" = '3650d'");
    }

    @Test
    public void anUnlimitedNamespaceSweepsEveryLabelButNotItsOwnPoints() {
        final DefaultIoTDbTimeseriesAdapterConfig config = DefaultIoTDbTimeseriesAdapterConfig.of(
                ConfigFactory.parseString("retention = unlimited"), TIERS);

        assertThat(IoTDbTimeseriesAdapter.deleteExpiredStatements(config, TABLE, "ns",
                List.of("30d", "90d", "3650d", "unlimited"), FROM))
                .hasSize(3)
                .noneMatch(statement -> statement.contains(IoTDbSql.UNLIMITED_RETENTION));
    }

    @Test
    public void labelsThisAdapterNeverWritesAreLeftAlone() {
        final DefaultIoTDbTimeseriesAdapterConfig config =
                DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString("retention = unlimited"));

        assertThat(IoTDbTimeseriesAdapter.deleteExpiredStatements(config, TABLE, "ns",
                Arrays.asList(null, "", "24h", "30 d", "30D", "0d", "-5d", "05d", "30d' OR '1'='1", "30w"), FROM))
                .isEmpty();
    }

    @Test
    public void deleteExpiredFailsWhenNotConnected() {
        final IoTDbTimeseriesAdapter notInitialised = new IoTDbTimeseriesAdapter(
                DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString("retention = 90d"), TIERS));

        assertThatExceptionOfType(ExecutionException.class)
                .isThrownBy(() -> notInitialised.deleteExpired().toCompletableFuture().get(5, TimeUnit.SECONDS))
                .withCauseInstanceOf(IllegalStateException.class);
    }

    @Test
    public void retentionIsTheNamespaceRetentionWithOverrides() {
        final IoTDbTimeseriesAdapter underTest = new IoTDbTimeseriesAdapter(DefaultIoTDbTimeseriesAdapterConfig.of(
                ConfigFactory.parseString("retention = 90d\nretention-overrides { \"com.acme.hifreq\" = 7d }")));

        assertThat(underTest.getRetention("com.acme")).contains(Duration.ofDays(90));
        assertThat(underTest.getRetention("com.acme.hifreq")).contains(Duration.ofDays(7));
        assertThat(new IoTDbTimeseriesAdapter(DefaultIoTDbTimeseriesAdapterConfig.of(
                ConfigFactory.parseString("retention = unlimited"))).getRetention("com.acme")).isEmpty();
    }

    @Test
    public void retentionLabelOfAPoint() {
        final DefaultIoTDbTimeseriesAdapterConfig tiered = DefaultIoTDbTimeseriesAdapterConfig.of(
                ConfigFactory.parseString("retention = 90d\nretention-overrides { \"org.eclipse.ditto\" = 7d }"),
                TIERS);
        final DefaultIoTDbTimeseriesAdapterConfig unlimited = DefaultIoTDbTimeseriesAdapterConfig.of(
                ConfigFactory.parseString("retention = unlimited"), TIERS);
        final TimeseriesDataPoint other = TimeseriesDataPoint.of(ThingId.of("com.acme", "sensor-1"), PATH, FROM,
                JsonValue.of(1), 1L, Map.of(), null);

        assertThat(IoTDbTimeseriesAdapter.retentionLabel(tiered, other, Map.of(PATH, Duration.ofDays(30))))
                .isEqualTo("30d");
        assertThat(IoTDbTimeseriesAdapter.retentionLabel(tiered, other, Map.of())).isEqualTo("90d");
        assertThat(IoTDbTimeseriesAdapter.retentionLabel(tiered, point(JsonValue.of(1)), Map.of())).isEqualTo("7d");
        assertThat(IoTDbTimeseriesAdapter.retentionLabel(unlimited, other, Map.of()))
                .isEqualTo(IoTDbSql.UNLIMITED_RETENTION);
        assertThat(IoTDbTimeseriesAdapter.retentionLabel(
                DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString("retention = 90d")), other,
                Map.of(PATH, Duration.ofDays(30)))).isNull();
    }

    @Test
    public void writingWithTiersAddsTheRetentionColumnToAnExistingTable() throws Exception {
        final IoTDbTimeseriesAdapter tiered = IoTDbTimeseriesAdapter.forTesting(pool,
                DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString("retention = 90d"), TIERS));
        stubExistingTableWithoutRetentionColumn();
        try {
            tiered.writeBatch(List.of(point(JsonValue.of(1))), Map.of(PATH, Duration.ofDays(30)))
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);

            verify(session).executeNonQueryStatement("ALTER TABLE \"" + TABLE + "\" ADD COLUMN IF NOT EXISTS \"ret\" " +
                    "STRING TAG");
            verify(session).insert(argThat(tablet -> "30d".equals(String.valueOf(retentionOf(tablet)))));
        } finally {
            tiered.shutdown().toCompletableFuture().join();
        }
    }

    @Test
    public void writingWithoutTiersIntoALabelledTableLeavesTheLabelEmpty() throws Exception {
        final IoTDbTimeseriesAdapter untiered = IoTDbTimeseriesAdapter.forTesting(pool,
                DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString("retention = 90d")));
        stubExistingTable(true);
        try {
            untiered.writeBatch(List.of(point(JsonValue.of(1))), Map.of(PATH, Duration.ofDays(30)))
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);

            verify(session).insert(argThat(tablet -> hasRetentionColumn(tablet) && retentionOf(tablet) == null));
        } finally {
            untiered.shutdown().toCompletableFuture().join();
        }
    }

    @Test
    public void rewritingAStoredRevisionKeepsItsStoredLabel() throws Exception {
        final IoTDbTimeseriesAdapter tiered = IoTDbTimeseriesAdapter.forTesting(pool,
                DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString("retention = 90d"), TIERS));
        stubExistingTable(true);
        final TimeseriesDataPoint point = point(JsonValue.of(1));
        final SessionDataSet storedRevision = mock(SessionDataSet.class);
        final SessionDataSet.DataIterator row = mock(SessionDataSet.DataIterator.class);
        when(storedRevision.iterator()).thenReturn(row);
        when(row.next()).thenReturn(true, false);
        when(row.getString(IoTDbSql.COL_PATH)).thenReturn(PATH.toString());
        when(row.getLong(IoTDbSql.COL_TIME)).thenReturn(FROM.toEpochMilli());
        when(row.getLong(IoTDbSql.COL_REVISION)).thenReturn(1L);
        when(row.isNull(IoTDbSql.COL_REVISION_SLOT)).thenReturn(true);
        when(row.getString(IoTDbSql.COL_RETENTION)).thenReturn("90d");
        final String storedRevisions = IoTDbTimeseriesAdapter.storedRevisionsStatement(TABLE,
                List.of(IoTDbTimeseriesAdapter.Row.of(point)), true);
        when(session.executeQueryStatement(storedRevisions)).thenReturn(storedRevision);
        try {
            tiered.writeBatch(List.of(point), Map.of(PATH, Duration.ofDays(30)))
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);

            verify(session).insert(argThat(tablet -> "90d".equals(String.valueOf(retentionOf(tablet)))));
        } finally {
            tiered.shutdown().toCompletableFuture().join();
        }
    }

    @Test
    public void writingWithoutTiersAddsNoRetentionColumn() throws Exception {
        final IoTDbTimeseriesAdapter untiered = IoTDbTimeseriesAdapter.forTesting(pool,
                DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString("retention = 90d")));
        stubExistingTableWithoutRetentionColumn();
        try {
            untiered.writeBatch(List.of(point(JsonValue.of(1))), Map.of(PATH, Duration.ofDays(30)))
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);

            verify(session, never()).executeNonQueryStatement(contains("\"ret\""));
        } finally {
            untiered.shutdown().toCompletableFuture().join();
        }
    }

    private void stubExistingTableWithoutRetentionColumn() throws Exception {
        stubExistingTable(false);
    }

    private void stubExistingTable(final boolean labelled) throws Exception {
        when(session.executeQueryStatement(anyString())).thenAnswer(invocation -> emptyDataSet());
        when(session.executeQueryStatement(anyString(), anyLong())).thenAnswer(invocation -> emptyDataSet());
        final String[] columns = labelled
                ? new String[]{"time", "thing_id", "path", "value_double", "value_text", "value_bool", "revision",
                "unit", "rev_slot", IoTDbSql.COL_RETENTION}
                : new String[]{"time", "thing_id", "path", "value_double", "value_text", "value_bool", "revision",
                "unit", "rev_slot"};
        when(session.executeQueryStatement("DESC \"" + TABLE + "\""))
                .thenAnswer(invocation -> dataSet("ColumnName", columns));
        when(session.executeQueryStatement("SELECT time FROM \"" + TABLE + "\" LIMIT 1"))
                .thenAnswer(invocation -> dataSet("time", "1"));
    }

    private static boolean hasRetentionColumn(final Tablet tablet) {
        return tablet.getSchemas().stream()
                .anyMatch(schema -> IoTDbSql.COL_RETENTION.equals(schema.getMeasurementName()));
    }

    @Nullable
    private static Object retentionOf(final Tablet tablet) {
        for (int column = 0; column < tablet.getSchemas().size(); column++) {
            if (IoTDbSql.COL_RETENTION.equals(tablet.getSchemas().get(column).getMeasurementName())) {
                return tablet.isNull(0, column) ? null : tablet.getValue(0, column);
            }
        }
        return null;
    }

    private static String deleteStatement(final Duration retention, final String label) {
        return "DELETE FROM \"" + TABLE + "\" WHERE time < " + FROM.minus(retention).toEpochMilli() +
                " AND \"ret\" = '" + label + "'";
    }

    @Test
    public void sweepSkipsTablesWithoutRetentionColumn() throws Exception {
        final IoTDbTimeseriesAdapter tiered = IoTDbTimeseriesAdapter.forTesting(pool,
                DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString("retention = 90d"), TIERS));
        final SessionDataSet tables = dataSet("TableName", "ts_labelled", "ts_unlabelled", "other");
        final SessionDataSet labelled = dataSet("ColumnName", "time", "thing_id", IoTDbSql.COL_RETENTION);
        final SessionDataSet unlabelled = dataSet("ColumnName", "time", "thing_id");
        when(session.executeQueryStatement("SHOW TABLES")).thenReturn(tables);
        when(session.executeQueryStatement("DESC \"ts_labelled\"")).thenReturn(labelled);
        when(session.executeQueryStatement("DESC \"ts_unlabelled\"")).thenReturn(unlabelled);
        final SessionDataSet labels = dataSet("ret", "30d", "90d");
        when(session.executeQueryStatement("SELECT DISTINCT \"ret\" FROM \"ts_labelled\"")).thenReturn(labels);
        try {
            tiered.deleteExpired().toCompletableFuture().get(5, TimeUnit.SECONDS);

            verify(session, times(2)).executeNonQueryStatement(startsWith("DELETE FROM \"ts_labelled\" WHERE time < "));
            verify(session, never()).executeNonQueryStatement(contains("ts_unlabelled"));
            verify(session, never()).executeQueryStatement("DESC \"other\"");
        } finally {
            tiered.shutdown().toCompletableFuture().join();
        }
    }

    @Test
    public void oneFailingTableFailsTheRunButNotTheOthers() throws Exception {
        final IoTDbTimeseriesAdapter tiered = IoTDbTimeseriesAdapter.forTesting(pool,
                DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString("retention = 90d"), TIERS));
        final SessionDataSet tables = dataSet("TableName", "ts_broken", "ts_labelled");
        final SessionDataSet labelled = dataSet("ColumnName", "time", IoTDbSql.COL_RETENTION);
        final SessionDataSet labels = dataSet("ret", "30d");
        when(session.executeQueryStatement("SHOW TABLES")).thenReturn(tables);
        when(session.executeQueryStatement("DESC \"ts_broken\"")).thenThrow(new StatementExecutionException("boom"));
        when(session.executeQueryStatement("DESC \"ts_labelled\"")).thenReturn(labelled);
        when(session.executeQueryStatement("SELECT DISTINCT \"ret\" FROM \"ts_labelled\"")).thenReturn(labels);
        try {
            assertThatExceptionOfType(ExecutionException.class)
                    .isThrownBy(() -> tiered.deleteExpired().toCompletableFuture().get(5, TimeUnit.SECONDS))
                    .withMessageContaining("ts_broken");

            verify(session, times(2)).executeNonQueryStatement(startsWith("DELETE FROM \"ts_labelled\" WHERE time < "));
        } finally {
            tiered.shutdown().toCompletableFuture().join();
        }
    }

    @Test
    public void aRetryRepeatsOnlyTheTablesThatFailed() throws Exception {
        final IoTDbTimeseriesAdapter tiered = IoTDbTimeseriesAdapter.forTesting(pool,
                DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString("retention = 90d"), TIERS));
        final SessionDataSet tables = dataSet("TableName", "ts_broken", "ts_labelled");
        final SessionDataSet labelled = dataSet("ColumnName", "time", IoTDbSql.COL_RETENTION);
        final SessionDataSet labels = dataSet("ret", "30d");
        final SessionDataSet repaired = dataSet("ColumnName", "time", IoTDbSql.COL_RETENTION);
        final SessionDataSet repairedLabels = dataSet("ret", "30d");
        when(session.executeQueryStatement("SHOW TABLES")).thenReturn(tables);
        when(session.executeQueryStatement("DESC \"ts_broken\""))
                .thenThrow(new StatementExecutionException("boom"))
                .thenReturn(repaired);
        when(session.executeQueryStatement("DESC \"ts_labelled\"")).thenReturn(labelled);
        when(session.executeQueryStatement("SELECT DISTINCT \"ret\" FROM \"ts_labelled\"")).thenReturn(labels);
        when(session.executeQueryStatement("SELECT DISTINCT \"ret\" FROM \"ts_broken\"")).thenReturn(repairedLabels);
        try {
            assertThatExceptionOfType(ExecutionException.class)
                    .isThrownBy(() -> tiered.deleteExpired().toCompletableFuture().get(5, TimeUnit.SECONDS));

            tiered.retryFailedDeletions().toCompletableFuture().get(5, TimeUnit.SECONDS);

            verify(session, times(1)).executeQueryStatement("SHOW TABLES");
            verify(session, times(1)).executeQueryStatement("DESC \"ts_labelled\"");
            verify(session, times(2)).executeNonQueryStatement(startsWith("DELETE FROM \"ts_broken\" WHERE time < "));
            tiered.retryFailedDeletions().toCompletableFuture().get(5, TimeUnit.SECONDS);
            verify(session, times(2)).executeQueryStatement("DESC \"ts_broken\"");
        } finally {
            tiered.shutdown().toCompletableFuture().join();
        }
    }

    @Test
    public void aRetryAfterTheTablesCouldNotBeListedRunsInFull() throws Exception {
        final IoTDbTimeseriesAdapter tiered = IoTDbTimeseriesAdapter.forTesting(pool,
                DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString("retention = 90d"), TIERS));
        final SessionDataSet tables = dataSet("TableName", "ts_labelled");
        final SessionDataSet labelled = dataSet("ColumnName", "time", IoTDbSql.COL_RETENTION);
        final SessionDataSet labels = dataSet("ret", "30d");
        when(session.executeQueryStatement("SHOW TABLES"))
                .thenThrow(new StatementExecutionException("boom"))
                .thenReturn(tables);
        when(session.executeQueryStatement("DESC \"ts_labelled\"")).thenReturn(labelled);
        when(session.executeQueryStatement("SELECT DISTINCT \"ret\" FROM \"ts_labelled\"")).thenReturn(labels);
        try {
            assertThatExceptionOfType(ExecutionException.class)
                    .isThrownBy(() -> tiered.deleteExpired().toCompletableFuture().get(5, TimeUnit.SECONDS));

            tiered.retryFailedDeletions().toCompletableFuture().get(5, TimeUnit.SECONDS);

            verify(session, times(2)).executeQueryStatement("SHOW TABLES");
            verify(session, times(2)).executeNonQueryStatement(startsWith("DELETE FROM \"ts_labelled\" WHERE time < "));
        } finally {
            tiered.shutdown().toCompletableFuture().join();
        }
    }

    @Test
    public void unreadableStoredLabelsStillSweepTheConfiguredOnes() throws Exception {
        final IoTDbTimeseriesAdapter tiered = IoTDbTimeseriesAdapter.forTesting(pool,
                DefaultIoTDbTimeseriesAdapterConfig.of(ConfigFactory.parseString("retention = 90d"), TIERS));
        final SessionDataSet tables = dataSet("TableName", "ts_labelled");
        final SessionDataSet labelled = dataSet("ColumnName", "time", IoTDbSql.COL_RETENTION);
        when(session.executeQueryStatement("SHOW TABLES")).thenReturn(tables);
        when(session.executeQueryStatement("DESC \"ts_labelled\"")).thenReturn(labelled);
        when(session.executeQueryStatement("SELECT DISTINCT \"ret\" FROM \"ts_labelled\""))
                .thenThrow(new StatementExecutionException("timeout"));
        try {
            tiered.deleteExpired().toCompletableFuture().get(5, TimeUnit.SECONDS);

            verify(session).executeNonQueryStatement(contains("\"ret\" = '30d'"));
            verify(session).executeNonQueryStatement(contains("\"ret\" = '90d'"));
        } finally {
            tiered.shutdown().toCompletableFuture().join();
        }
    }

    private static SessionDataSet dataSet(final String column, final String... values) throws Exception {
        final SessionDataSet dataSet = mock(SessionDataSet.class);
        final SessionDataSet.DataIterator iterator = mock(SessionDataSet.DataIterator.class);
        when(dataSet.iterator()).thenReturn(iterator);
        final Boolean[] afterFirst = new Boolean[values.length];
        Arrays.fill(afterFirst, Boolean.TRUE);
        afterFirst[values.length - 1] = Boolean.FALSE;
        when(iterator.next()).thenReturn(Boolean.TRUE, afterFirst);
        when(iterator.getString(column)).thenReturn(values[0], Arrays.copyOfRange(values, 1, values.length));
        return dataSet;
    }

    private static SessionDataSet emptyDataSet() throws Exception {
        final SessionDataSet dataSet = mock(SessionDataSet.class);
        final SessionDataSet.DataIterator iterator = mock(SessionDataSet.DataIterator.class);
        when(dataSet.iterator()).thenReturn(iterator);
        return dataSet;
    }

    private static TimeseriesDataPoint point(final JsonValue value) {
        return TimeseriesDataPoint.of(THING_ID, PATH, FROM, value, 1L, Map.of(), null);
    }

    private static CrossThingTimeseriesQuery crossThing(final List<GroupBy> groupBy) {
        return CrossThingTimeseriesQuery.of("org.eclipse.ditto", List.of(PATH), FROM, TO, Duration.ofHours(1),
                Aggregation.AVG, groupBy, null, null, null, null);
    }
}
