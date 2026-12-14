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
package org.eclipse.ditto.timeseries.mongodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.bson.Document;
import javax.annotation.Nullable;

import org.eclipse.ditto.internal.utils.config.DefaultScopedConfig;
import org.eclipse.ditto.internal.utils.persistence.mongo.config.DefaultMongoDbConfig;
import org.eclipse.ditto.internal.utils.persistence.mongo.config.MongoDbConfig;
import org.eclipse.ditto.internal.utils.test.docker.mongo.MongoDbResource;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.api.HealthStatus;
import org.eclipse.ditto.timeseries.model.Aggregation;
import org.eclipse.ditto.timeseries.model.FillStrategy;
import org.eclipse.ditto.timeseries.model.SortOrder;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.eclipse.ditto.timeseries.model.TimeseriesDataValue;
import org.eclipse.ditto.timeseries.model.TimeseriesQuery;
import org.eclipse.ditto.timeseries.model.TimeseriesQueryResult;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TestRule;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import com.mongodb.ConnectionString;
import com.mongodb.reactivestreams.client.MongoClient;
import com.mongodb.reactivestreams.client.MongoClients;
import com.mongodb.reactivestreams.client.MongoCollection;
import com.mongodb.reactivestreams.client.MongoDatabase;
import com.typesafe.config.Config;
import com.typesafe.config.ConfigFactory;

/**
 * Integration test for {@link MongoDbTimeseriesAdapter} against a real MongoDB instance.
 * <p>
 * Runs against a throwaway MongoDB container. Set
 * {@code TIMESERIES_MONGODB_TEST_URI=mongodb://localhost:27017} to point it at an existing instance
 * instead, which skips the container. Each test uses a fresh randomly-named demo Thing namespace so test runs
 * do not collide; the test database is dropped in {@code @AfterClass}.
 */
public final class MongoDbTimeseriesAdapterIT {

    private static final String ENV_VAR = "TIMESERIES_MONGODB_TEST_URI";
    private static final String DATABASE = "ditto_ts_it";
    private static final JsonPointer PATH =
            JsonPointer.of("/features/environment/properties/temperature");

    /** Optional override pointing at an existing MongoDB; when set, no container is started. */
    private static final String URI_OVERRIDE = System.getenv(ENV_VAR);
    /**
     * Null when {@value ENV_VAR} is set. Constructed lazily like this because
     * {@code new MongoDbResource()} already reaches for the Docker daemon, so an unconditional field
     * would fail class initialisation on a machine without Docker even though the override means no
     * container is needed.
     */
    @Nullable
    private static final MongoDbResource CONTAINER = isOverridden() ? null : new MongoDbResource();

    private static String uri;
    private MongoDbTimeseriesAdapter adapter;
    private ThingId thingId;

    /**
     * Starts a throwaway MongoDB container for the class. Replaced by a no-op rule — so no container
     * is started at all — when {@value ENV_VAR} points at an already-running instance.
     * <p>
     * Running by default is deliberate. This IT previously required {@value ENV_VAR} to be set,
     * which meant CI always skipped it; the harness then broke unnoticed (the database name was
     * passed via a config key nothing reads) and every case here errored the moment it was enabled.
     * A test that only runs when someone remembers to opt in provides no regression protection.
     */
    @ClassRule
    public static final TestRule MONGO = CONTAINER == null ? (base, description) -> base : CONTAINER;

    @BeforeClass
    public static void resolveUri() {
        uri = isOverridden()
                ? URI_OVERRIDE
                : "mongodb://" + requireContainer().getBindIp() + ":" + requireContainer().getPort();
    }

    private static boolean isOverridden() {
        return URI_OVERRIDE != null && !URI_OVERRIDE.isEmpty();
    }

    private static MongoDbResource requireContainer() {
        if (CONTAINER == null) {
            throw new IllegalStateException("No container was started; " + ENV_VAR + " is set.");
        }
        return CONTAINER;
    }

    private MongoDbTimeseriesAdapterConfig config;

    @Before
    public void setUp() throws Exception {
        // Random suffix lives in the name part (which permits digits and hyphens); the namespace
        // is fixed and follows Ditto's namespace convention.
        thingId = ThingId.of("it.timeseries.test",
                "sensor-" + UUID.randomUUID().toString().substring(0, 8));

        // Build a MongoDbConfig from a Typesafe Config rooted at "ditto" — same shape as
        // DefaultMongoDbConfig consumes at runtime. Production code reads `ditto.mongodb.uri`
        // and `ditto.mongodb.database`; the IT does the same here.
        // The database name must be a path segment of the URI: DefaultMongoDbConfig reads only
        // `ditto.mongodb.uri`, so a separate `ditto.mongodb.database` key is silently ignored and
        // getDefaultDatabase() then resolves to null.
        final Config rootConfig = ConfigFactory.parseString(String.format(
                "ditto.mongodb.uri = \"%s\"\n", MongoDbItUris.withDatabase(uri, DATABASE)));
        final MongoDbConfig mongoDbConfig =
                DefaultMongoDbConfig.of(DefaultScopedConfig.dittoScoped(rootConfig));
        config = DefaultMongoDbTimeseriesAdapterConfig.of(mongoDbConfig, "ts_", Granularity.SECONDS);
        adapter = new MongoDbTimeseriesAdapter(config);
        adapter.initialize().toCompletableFuture().get();
    }

    @After
    public void tearDown() throws Exception {
        if (adapter != null) {
            adapter.shutdown().toCompletableFuture().get();
        }
    }

    @AfterClass
    public static void dropTestDatabase() throws Exception {
        if (uri == null || uri.isEmpty()) {
            return;
        }
        final MongoClient client = MongoClients.create(new ConnectionString(uri));
        try {
            blockUntilComplete(client.getDatabase(DATABASE).drop());
        } finally {
            client.close();
        }
    }

    @Test
    public void initializingAgainClosesThePreviousConnection() throws Exception {
        final MongoClient previousClient = mock(MongoClient.class);
        final MongoDbTimeseriesAdapter reinitialized =
                MongoDbTimeseriesAdapter.forTesting(previousClient, mock(MongoDatabase.class), config);
        try {
            reinitialized.initialize().toCompletableFuture().get();

            verify(previousClient).close();
            assertThat(reinitialized.getHealth()).isEqualTo(HealthStatus.UP);
        } finally {
            reinitialized.shutdown().toCompletableFuture().get();
        }
    }

    @Test
    public void writeThenQueryReturnsTheStoredDataPoint() throws Exception {
        final TimeseriesDataPoint dp = dataPoint(Instant.parse("2026-01-14T10:00:00Z"), 22.5);

        adapter.write(dp).toCompletableFuture().get();

        final List<TimeseriesQueryResult> results = adapter.query(buildQuery(
                Instant.parse("2026-01-14T00:00:00Z"),
                Instant.parse("2026-01-15T00:00:00Z"))).toCompletableFuture().get();

        assertThat(results).hasSize(1);
        final TimeseriesQueryResult result = results.get(0);
        assertThat(result.getData()).hasSize(1);
        final TimeseriesDataValue value = result.getData().get(0);
        assertThat(value.getTimestamp()).isEqualTo(dp.getTimestamp());
        assertThat(value.getValue()).contains(JsonValue.of(22.5));
    }

    @Test
    public void writeBatchPersistsAllDataPointsInChronologicalOrder() throws Exception {
        final List<TimeseriesDataPoint> batch = new ArrayList<>();
        Instant t = Instant.parse("2026-01-14T10:00:00Z");
        final double[] values = {22.0, 22.5, 23.0, 23.5, 24.0};
        for (final double v : values) {
            batch.add(dataPoint(t, v));
            t = t.plus(5, ChronoUnit.MINUTES);
        }

        adapter.writeBatch(batch).toCompletableFuture().get();

        final List<TimeseriesQueryResult> results = adapter.query(buildQuery(
                Instant.parse("2026-01-14T09:00:00Z"),
                Instant.parse("2026-01-14T11:00:00Z"))).toCompletableFuture().get();

        assertThat(results.get(0).getData()).hasSize(values.length);
        for (int i = 0; i < values.length; i++) {
            assertThat(results.get(0).getData().get(i).getValue()).contains(JsonValue.of(values[i]));
        }
    }

    @Test
    public void queryEmptyTimeRangeReturnsEmptyData() throws Exception {
        adapter.write(dataPoint(Instant.parse("2026-01-14T10:00:00Z"), 22.5))
                .toCompletableFuture().get();

        final List<TimeseriesQueryResult> results = adapter.query(buildQuery(
                Instant.parse("2026-02-01T00:00:00Z"),
                Instant.parse("2026-02-02T00:00:00Z"))).toCompletableFuture().get();

        assertThat(results.get(0).getData()).isEmpty();
        assertThat(results.get(0).getMeta().getCount()).isZero();
    }

    @Test
    public void queryAppliesLimitWhenSet() throws Exception {
        final List<TimeseriesDataPoint> batch = new ArrayList<>();
        Instant t = Instant.parse("2026-01-14T10:00:00Z");
        for (int i = 0; i < 10; i++) {
            batch.add(dataPoint(t, 20.0 + i));
            t = t.plus(1, ChronoUnit.MINUTES);
        }
        adapter.writeBatch(batch).toCompletableFuture().get();

        final TimeseriesQuery limitedQuery = TimeseriesQuery.of(
                thingId,
                Collections.singletonList(PATH),
                Instant.parse("2026-01-14T09:00:00Z"),
                Instant.parse("2026-01-14T11:00:00Z"),
                null, null, null, 3, null);

        final List<TimeseriesQueryResult> results =
                adapter.query(limitedQuery).toCompletableFuture().get();

        assertThat(results.get(0).getData()).hasSize(3);
    }

    @Test
    public void paginationWalksEntireRangeWithoutGapsOrDuplicates() throws Exception {
        final List<TimeseriesDataPoint> batch = new ArrayList<>();
        Instant t = Instant.parse("2026-01-14T10:00:00Z");
        for (int i = 0; i < 10; i++) {
            batch.add(dataPoint(t, 20.0 + i));
            t = t.plus(1, ChronoUnit.MINUTES);
        }
        adapter.writeBatch(batch).toCompletableFuture().get();

        final Instant from = Instant.parse("2026-01-14T09:00:00Z");
        final Instant to = Instant.parse("2026-01-14T11:00:00Z");
        final List<Double> collected = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            final TimeseriesQuery page = TimeseriesQuery.of(thingId, Collections.singletonList(PATH),
                    from, to, null, null, null, 3, null, null, cursor);
            final TimeseriesQueryResult result = adapter.query(page).toCompletableFuture().get().get(0);
            for (final TimeseriesDataValue value : result.getData()) {
                collected.add(value.getValue().orElseThrow().asDouble());
            }
            cursor = result.getMeta().getNextCursor().orElse(null);
            pages++;
            assertThat(pages).as("pagination must terminate").isLessThanOrEqualTo(10);
        } while (cursor != null);

        // Every point returned exactly once, in chronological order — no gaps, no duplicates.
        assertThat(collected)
                .containsExactly(20.0, 21.0, 22.0, 23.0, 24.0, 25.0, 26.0, 27.0, 28.0, 29.0);
        assertThat(pages).isEqualTo(4); // 3 + 3 + 3 + 1
    }

    @Test
    public void descendingPaginationWalksRangeNewestFirst() throws Exception {
        final List<TimeseriesDataPoint> batch = new ArrayList<>();
        Instant t = Instant.parse("2026-01-14T10:00:00Z");
        for (int i = 0; i < 10; i++) {
            batch.add(dataPoint(t, 20.0 + i));
            t = t.plus(1, ChronoUnit.MINUTES);
        }
        adapter.writeBatch(batch).toCompletableFuture().get();

        final Instant from = Instant.parse("2026-01-14T09:00:00Z");
        final Instant to = Instant.parse("2026-01-14T11:00:00Z");
        final List<Double> collected = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            final TimeseriesQuery page = TimeseriesQuery.of(thingId, Collections.singletonList(PATH),
                    from, to, null, null, null, 3, null, null, cursor, SortOrder.DESC);
            final TimeseriesQueryResult result = adapter.query(page).toCompletableFuture().get().get(0);
            for (final TimeseriesDataValue value : result.getData()) {
                collected.add(value.getValue().orElseThrow().asDouble());
            }
            cursor = result.getMeta().getNextCursor().orElse(null);
            pages++;
            assertThat(pages).as("pagination must terminate").isLessThanOrEqualTo(10);
        } while (cursor != null);

        // Newest first, every point exactly once.
        assertThat(collected)
                .containsExactly(29.0, 28.0, 27.0, 26.0, 25.0, 24.0, 23.0, 22.0, 21.0, 20.0);
    }

    @Test
    public void paginationTieBreaksSameTimestampOnRevision() throws Exception {
        // Two points share a timestamp but differ in revision: keyset paging with page size 1 must
        // return both exactly once (revision is the tie-breaker), never skipping or repeating one.
        final Instant ts = Instant.parse("2026-01-14T10:00:00Z");
        adapter.writeBatch(Arrays.asList(
                dataPoint(ts, 1.0, PATH, 1L),
                dataPoint(ts, 2.0, PATH, 2L))).toCompletableFuture().get();

        final Instant from = Instant.parse("2026-01-14T09:00:00Z");
        final Instant to = Instant.parse("2026-01-14T11:00:00Z");
        final List<Double> collected = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            final TimeseriesQuery page = TimeseriesQuery.of(thingId, Collections.singletonList(PATH),
                    from, to, null, null, null, 1, null, null, cursor);
            final TimeseriesQueryResult result = adapter.query(page).toCompletableFuture().get().get(0);
            result.getData().forEach(v -> collected.add(v.getValue().orElseThrow().asDouble()));
            cursor = result.getMeta().getNextCursor().orElse(null);
            pages++;
            assertThat(pages).as("pagination must terminate").isLessThanOrEqualTo(3);
        } while (cursor != null);

        assertThat(collected).containsExactly(1.0, 2.0);
    }

    @Test
    public void paginationReturnsEveryPointSharingTimestampAndRevision() throws Exception {
        final Instant ts = Instant.parse("2026-01-14T10:00:00Z");
        adapter.writeBatch(Arrays.asList(
                dataPoint(ts, 1.0, PATH, 0L),
                dataPoint(ts, 2.0, PATH, 0L),
                dataPoint(ts, 3.0, PATH, 0L))).toCompletableFuture().get();

        for (final SortOrder order : SortOrder.values()) {
            final List<Double> collected = new ArrayList<>();
            String cursor = null;
            int pages = 0;
            do {
                final TimeseriesQuery page = TimeseriesQuery.of(thingId, Collections.singletonList(PATH),
                        Instant.parse("2026-01-14T09:00:00Z"), Instant.parse("2026-01-14T11:00:00Z"),
                        null, null, null, 1, null, null, cursor, order);
                final TimeseriesQueryResult result = adapter.query(page).toCompletableFuture().get().get(0);
                result.getData().forEach(v -> collected.add(v.getValue().orElseThrow().asDouble()));
                cursor = result.getMeta().getNextCursor().orElse(null);
                pages++;
                assertThat(pages).as("pagination must terminate").isLessThanOrEqualTo(4);
            } while (cursor != null);

            assertThat(collected).as(order.name()).containsExactlyInAnyOrder(1.0, 2.0, 3.0);
        }
    }

    @Test
    public void tagsAreReturnedInResultMeta() throws Exception {
        adapter.writeBatch(Collections.singletonList(
                dataPoint(Instant.parse("2026-01-14T10:00:00Z"), 22.5))).toCompletableFuture().get();

        final TimeseriesQuery query = buildQuery(
                Instant.parse("2026-01-14T09:00:00Z"), Instant.parse("2026-01-14T11:00:00Z"));
        final List<TimeseriesQueryResult> results = adapter.query(query).toCompletableFuture().get();

        assertThat(results.get(0).getMeta().getTags())
                .containsEntry("attributes/building", JsonValue.of("A"))
                .containsEntry("attributes/floor", JsonValue.of(2));
    }

    @Test
    public void tagFilterSelectsMatchingPointsOnly() throws Exception {
        final Instant t = Instant.parse("2026-01-14T10:00:00Z");
        adapter.writeBatch(Arrays.asList(
                dataPointWithTags(t, 1.0, Map.of("building", JsonValue.of("A"))),
                dataPointWithTags(t.plusSeconds(1), 2.0, Map.of("building", JsonValue.of("B"))),
                dataPointWithTags(t.plusSeconds(2), 3.0, Map.of("building", JsonValue.of("A"))))).toCompletableFuture().get();

        final TimeseriesQuery query = buildQuery(
                Instant.parse("2026-01-14T09:00:00Z"), Instant.parse("2026-01-14T11:00:00Z"))
                .withTagFilters(Map.of("building", JsonValue.of("A")));
        final List<TimeseriesDataValue> data =
                adapter.query(query).toCompletableFuture().get().get(0).getData();

        final List<Double> values = new ArrayList<>();
        for (final TimeseriesDataValue v : data) {
            values.add(v.getValue().orElseThrow().asDouble());
        }
        // Only the two building=A points, in time order; building=B is filtered out.
        assertThat(values).containsExactly(1.0, 3.0);
    }

    @Test
    public void numericTagFilterMatchesNumberAndStringTagsButStringFilterOnlyStrings() throws Exception {
        final Instant t = Instant.parse("2026-01-14T10:00:00Z");
        adapter.writeBatch(Arrays.asList(
                dataPointWithTags(t, 1.0, Map.of("floor", JsonValue.of(2))),
                dataPointWithTags(t.plusSeconds(1), 2.0, Map.of("floor", JsonValue.of("2")))))
                .toCompletableFuture().get();
        final TimeseriesQuery query = buildQuery(
                Instant.parse("2026-01-14T09:00:00Z"), Instant.parse("2026-01-14T11:00:00Z"));

        final List<TimeseriesDataValue> numeric = adapter.query(
                query.withTagFilters(Map.of("floor", JsonValue.of(2)))).toCompletableFuture().get().get(0).getData();
        final List<TimeseriesDataValue> string = adapter.query(
                query.withTagFilters(Map.of("floor", JsonValue.of("2")))).toCompletableFuture().get().get(0).getData();

        assertThat(numeric).hasSize(2);
        assertThat(string).hasSize(1);
        assertThat(string.get(0).getValue().orElseThrow().asDouble()).isEqualTo(2.0);
    }

    @Test
    public void tagFilterKeyWithLeadingSlashMatches() throws Exception {
        final Instant t = Instant.parse("2026-01-14T10:00:00Z");
        adapter.writeBatch(List.of(dataPointWithTags(t, 1.0, Map.of("attributes/building", JsonValue.of("A")))))
                .toCompletableFuture().get();

        final List<TimeseriesDataValue> data = adapter.query(buildQuery(
                        Instant.parse("2026-01-14T09:00:00Z"), Instant.parse("2026-01-14T11:00:00Z"))
                        .withTagFilters(Map.of("/attributes/building", JsonValue.of("A"))))
                .toCompletableFuture().get().get(0).getData();

        assertThat(data).hasSize(1);
    }

    @Test
    public void queryReturnsOneResultPerPath() throws Exception {
        final JsonPointer humidityPath = JsonPointer.of("/features/environment/properties/humidity");
        final Instant ts = Instant.parse("2026-01-14T10:00:00Z");

        adapter.writeBatch(Arrays.asList(
                dataPoint(ts, 22.5, PATH),
                dataPoint(ts, 65.2, humidityPath))).toCompletableFuture().get();

        final TimeseriesQuery multiPath = TimeseriesQuery.of(
                thingId,
                Arrays.asList(PATH, humidityPath),
                Instant.parse("2026-01-14T09:00:00Z"),
                Instant.parse("2026-01-14T11:00:00Z"));

        final List<TimeseriesQueryResult> results =
                adapter.query(multiPath).toCompletableFuture().get();

        assertThat(results).hasSize(2);
        assertThat(results.get(0).getData()).hasSize(1);
        assertThat(results.get(1).getData()).hasSize(1);
        assertThat(results.get(0).getData().get(0).getValue()).contains(JsonValue.of(22.5));
        assertThat(results.get(1).getData().get(0).getValue()).contains(JsonValue.of(65.2));
    }

    // ----- Phase 2: downsampling + aggregation -------------------------------------------------
    // Deterministic fixture: 6 points inside one UTC hour [10:00, 11:00), values 10..60.
    private static final Instant BUCKET_HOUR = Instant.parse("2026-01-14T10:00:00Z");
    private static final Instant BUCKET_HOUR_END = Instant.parse("2026-01-14T11:00:00Z");

    @Test
    public void downsampleAvgReturnsBucketMean() throws Exception {
        writeRampSeries();
        final List<TimeseriesDataValue> data = aggregate(Duration.ofHours(1), Aggregation.AVG);
        assertThat(data).hasSize(1);
        assertThat(data.get(0).getValue().orElseThrow().asDouble()).isEqualTo(35.0);
        assertThat(data.get(0).getTimestamp()).isEqualTo(BUCKET_HOUR);
    }

    @Test
    public void downsampleMinMaxSumCount() throws Exception {
        writeRampSeries();
        assertThat(aggregate(Duration.ofHours(1), Aggregation.MIN).get(0).getValue().orElseThrow().asDouble())
                .isEqualTo(10.0);
        assertThat(aggregate(Duration.ofHours(1), Aggregation.MAX).get(0).getValue().orElseThrow().asDouble())
                .isEqualTo(60.0);
        assertThat(aggregate(Duration.ofHours(1), Aggregation.SUM).get(0).getValue().orElseThrow().asDouble())
                .isEqualTo(210.0);
        assertThat(aggregate(Duration.ofHours(1), Aggregation.COUNT).get(0).getValue().orElseThrow().asInt())
                .isEqualTo(6);
    }

    @Test
    public void downsampleStddevIsSampleStandardDeviation() throws Exception {
        writeRampSeries();
        final double stddev = aggregate(Duration.ofHours(1), Aggregation.STDDEV)
                .get(0).getValue().orElseThrow().asDouble();
        assertThat(stddev).isCloseTo(18.708286, within(1e-5));
    }

    @Test
    public void derivativeReturnsPerSecondRateBetweenPoints() throws Exception {
        writeRampSeries();
        // No step: differenced between consecutive raw points; 6 points -> 5 derivatives.
        // (20-10) / 600s = 0.0166667 per second.
        final List<TimeseriesDataValue> data = aggregate(null, Aggregation.DERIVATIVE);
        assertThat(data).hasSize(5);
        assertThat(data.get(0).getValue().orElseThrow().asDouble()).isCloseTo(0.0166667, within(1e-6));
    }

    @Test
    public void rateTreatsCounterDecreaseAsReset() throws Exception {
        // 95000 -> 100000 (5000 over 600s) then reset to 2000 (treated as 2000 over 600s, not negative).
        adapter.writeBatch(Arrays.asList(
                dataPoint(BUCKET_HOUR.plus(0, ChronoUnit.MINUTES), 95000.0),
                dataPoint(BUCKET_HOUR.plus(10, ChronoUnit.MINUTES), 100000.0),
                dataPoint(BUCKET_HOUR.plus(20, ChronoUnit.MINUTES), 2000.0))).toCompletableFuture().get();

        final List<TimeseriesDataValue> data = aggregate(null, Aggregation.RATE);
        assertThat(data).hasSize(2);
        assertThat(data.get(0).getValue().orElseThrow().asDouble()).isCloseTo(5000.0 / 600.0, within(1e-6));
        assertThat(data.get(1).getValue().orElseThrow().asDouble()).isCloseTo(2000.0 / 600.0, within(1e-6));
    }

    @Test
    public void integralReturnsTrapezoidalArea() throws Exception {
        writeRampSeries();
        // Trapezoidal over 6 points: (15+25+35+45+55) * 600 = 105000 value-seconds, single point.
        final List<TimeseriesDataValue> data = aggregate(null, Aggregation.INTEGRAL);
        assertThat(data).hasSize(1);
        assertThat(data.get(0).getValue().orElseThrow().asDouble()).isCloseTo(105000.0, within(1e-3));
    }

    @Test
    public void percentileInterpolatesPerBucket() throws Exception {
        writeRampSeries();
        assertThat(percentile(Duration.ofHours(1), 50.0).get(0).getValue().orElseThrow().asDouble())
                .isEqualTo(35.0);
        assertThat(percentile(Duration.ofHours(1), 95.0).get(0).getValue().orElseThrow().asDouble())
                .isEqualTo(57.5);
    }

    @Test
    public void fillPreviousCarriesValueAcrossInteriorGap() throws Exception {
        // Points in bucket1 [10:00,10:20) and bucket3 [10:40,11:00); bucket2 [10:20,10:40) is empty.
        adapter.writeBatch(Arrays.asList(
                dataPoint(BUCKET_HOUR.plus(5, ChronoUnit.MINUTES), 10.0),
                dataPoint(BUCKET_HOUR.plus(15, ChronoUnit.MINUTES), 20.0),
                dataPoint(BUCKET_HOUR.plus(45, ChronoUnit.MINUTES), 50.0),
                dataPoint(BUCKET_HOUR.plus(55, ChronoUnit.MINUTES), 60.0))).toCompletableFuture().get();

        final TimeseriesQuery query = TimeseriesQuery.of(thingId, Collections.singletonList(PATH),
                BUCKET_HOUR, BUCKET_HOUR_END, Duration.ofMinutes(20), Aggregation.AVG,
                FillStrategy.PREVIOUS, null, null);
        final List<TimeseriesDataValue> data =
                adapter.query(query).toCompletableFuture().get().get(0).getData();

        assertThat(data).hasSize(3);
        assertThat(data.get(0).getValue().orElseThrow().asDouble()).isEqualTo(15.0);
        assertThat(data.get(1).isGap()).isTrue();
        assertThat(data.get(1).getValue().orElseThrow().asDouble()).isEqualTo(15.0);
        assertThat(data.get(2).getValue().orElseThrow().asDouble()).isEqualTo(55.0);
    }

    @Test
    public void fillLinearInterpolatesAcrossInteriorGap() throws Exception {
        // Buckets: bucket1 [10:00,10:20)=avg(10,20)=15, bucket2 [10:20,10:40) empty,
        // bucket3 [10:40,11:00)=avg(50,60)=55. Linear fill of the midpoint bucket = (15+55)/2 = 35.
        adapter.writeBatch(Arrays.asList(
                dataPoint(BUCKET_HOUR.plus(5, ChronoUnit.MINUTES), 10.0),
                dataPoint(BUCKET_HOUR.plus(15, ChronoUnit.MINUTES), 20.0),
                dataPoint(BUCKET_HOUR.plus(45, ChronoUnit.MINUTES), 50.0),
                dataPoint(BUCKET_HOUR.plus(55, ChronoUnit.MINUTES), 60.0))).toCompletableFuture().get();

        final TimeseriesQuery query = TimeseriesQuery.of(thingId, Collections.singletonList(PATH),
                BUCKET_HOUR, BUCKET_HOUR_END, Duration.ofMinutes(20), Aggregation.AVG,
                FillStrategy.LINEAR, null, null);
        final List<TimeseriesDataValue> data =
                adapter.query(query).toCompletableFuture().get().get(0).getData();

        assertThat(data).hasSize(3);
        assertThat(data.get(0).getValue().orElseThrow().asDouble()).isEqualTo(15.0);
        assertThat(data.get(1).isGap()).isTrue();
        assertThat(data.get(1).getValue().orElseThrow().asDouble()).isEqualTo(35.0);
        assertThat(data.get(2).getValue().orElseThrow().asDouble()).isEqualTo(55.0);
    }

    @Test
    public void fillWithTimezoneDayStepAlignsBucketsAcrossDstTransition() throws Exception {
        // Europe/Berlin springs forward on 2026-03-29 (01:00 UTC), making that local day 23h long.
        // Daily buckets must stay pinned to local midnight, so their UTC instants shift from +01:00
        // to +02:00 across the transition. A point on 2026-03-28 and 2026-03-31 leaves the 03-29 and
        // 03-30 local days empty; previous-fill carries 10 forward onto both gap days.
        final ZoneId berlin = ZoneId.of("Europe/Berlin");
        adapter.writeBatch(Arrays.asList(
                dataPoint(Instant.parse("2026-03-28T12:00:00Z"), 10.0),
                dataPoint(Instant.parse("2026-03-31T12:00:00Z"), 40.0))).toCompletableFuture().get();

        final TimeseriesQuery query = TimeseriesQuery.of(thingId, Collections.singletonList(PATH),
                Instant.parse("2026-03-27T00:00:00Z"), Instant.parse("2026-04-01T00:00:00Z"),
                Duration.ofDays(1), Aggregation.AVG, FillStrategy.PREVIOUS, null, berlin);
        final List<TimeseriesDataValue> data =
                adapter.query(query).toCompletableFuture().get().get(0).getData();

        // Local-midnight bucket starts: 03-28 → 03-27T23:00Z (+01:00), 03-29 → 03-28T23:00Z (+01:00),
        // 03-30 → 03-29T22:00Z (+02:00, post-DST), 03-31 → 03-30T22:00Z (+02:00). A fixed-24h stepper
        // would place the third bucket at 03-29T23:00Z and never realign — the assertion below pins
        // it to the tz-correct 03-29T22:00Z.
        assertThat(data).hasSize(4);
        assertThat(data.get(0).getTimestamp()).isEqualTo(Instant.parse("2026-03-27T23:00:00Z"));
        assertThat(data.get(0).getValue().orElseThrow().asDouble()).isEqualTo(10.0);
        assertThat(data.get(1).getTimestamp()).isEqualTo(Instant.parse("2026-03-28T23:00:00Z"));
        assertThat(data.get(1).isGap()).isTrue();
        assertThat(data.get(1).getValue().orElseThrow().asDouble()).isEqualTo(10.0);
        assertThat(data.get(2).getTimestamp()).isEqualTo(Instant.parse("2026-03-29T22:00:00Z"));
        assertThat(data.get(2).isGap()).isTrue();
        assertThat(data.get(2).getValue().orElseThrow().asDouble()).isEqualTo(10.0);
        assertThat(data.get(3).getTimestamp()).isEqualTo(Instant.parse("2026-03-30T22:00:00Z"));
        assertThat(data.get(3).getValue().orElseThrow().asDouble()).isEqualTo(40.0);
    }

    @Test
    public void fillLinearWithTimezoneDayStepInterpolatesByActualBucketSpacing() throws Exception {
        // Same DST setup, linear fill. Interpolation weights by the real wall-clock spacing of the
        // tz-aligned bucket starts, not a uniform 1/3 per bucket. Spans from 03-27T23:00Z: gap1 is
        // +24h, gap2 is +47h (the 03-29 day is only 23h), total span 71h. So the gap values are
        // 10+30*(24/71)≈20.14 and 10+30*(47/71)≈29.86 — non-uniform, which proves DST-aware spacing.
        final ZoneId berlin = ZoneId.of("Europe/Berlin");
        adapter.writeBatch(Arrays.asList(
                dataPoint(Instant.parse("2026-03-28T12:00:00Z"), 10.0),
                dataPoint(Instant.parse("2026-03-31T12:00:00Z"), 40.0))).toCompletableFuture().get();

        final TimeseriesQuery query = TimeseriesQuery.of(thingId, Collections.singletonList(PATH),
                Instant.parse("2026-03-27T00:00:00Z"), Instant.parse("2026-04-01T00:00:00Z"),
                Duration.ofDays(1), Aggregation.AVG, FillStrategy.LINEAR, null, berlin);
        final List<TimeseriesDataValue> data =
                adapter.query(query).toCompletableFuture().get().get(0).getData();

        assertThat(data).hasSize(4);
        assertThat(data.get(1).isGap()).isTrue();
        assertThat(data.get(1).getValue().orElseThrow().asDouble()).isCloseTo(20.14, within(0.01));
        assertThat(data.get(2).isGap()).isTrue();
        assertThat(data.get(2).getValue().orElseThrow().asDouble()).isCloseTo(29.86, within(0.01));
    }

    @Test
    public void retentionAppliesOnCreateAndReconcilesExistingCollectionOnRestart() throws Exception {
        // Its own collection: an expiry of hours on the shared one lets the TTL monitor delete other tests' points.
        thingId = ThingId.of("it.timeseries.retention", thingId.getName());
        final String collectionName = MongoDbTimeseriesAdapter.collectionNameFor(
                DefaultMongoDbTimeseriesAdapterConfig.of(mongoDbConfig(), "ts_", Granularity.SECONDS),
                thingId);

        // First adapter run with a 1h retention: creates the collection (or reconciles an existing
        // one) so expireAfterSeconds == 3600.
        final MongoDbTimeseriesAdapter first = newAdapterWithRetention(Duration.ofHours(1));
        try {
            first.write(dataPoint(Instant.parse("2026-01-14T10:00:00Z"), 1.0))
                    .toCompletableFuture().get();
        } finally {
            first.shutdown().toCompletableFuture().get();
        }
        assertThat(readExpireAfterSeconds(collectionName)).isEqualTo(3600L);

        // Second adapter run (fresh instance = fresh ensured-collection cache) with a 2h retention:
        // the collection now exists, so it is reconciled via collMod to expireAfterSeconds == 7200.
        final MongoDbTimeseriesAdapter second = newAdapterWithRetention(Duration.ofHours(2));
        try {
            second.write(dataPoint(Instant.parse("2026-01-14T10:05:00Z"), 2.0))
                    .toCompletableFuture().get();
        } finally {
            second.shutdown().toCompletableFuture().get();
        }
        assertThat(readExpireAfterSeconds(collectionName)).isEqualTo(7200L);
    }

    private MongoDbConfig mongoDbConfig() {
        // The database name must be a path segment of the URI: DefaultMongoDbConfig reads only
        // `ditto.mongodb.uri`, so a separate `ditto.mongodb.database` key is silently ignored and
        // getDefaultDatabase() then resolves to null.
        final Config rootConfig = ConfigFactory.parseString(String.format(
                "ditto.mongodb.uri = \"%s\"\n", MongoDbItUris.withDatabase(uri, DATABASE)));
        return DefaultMongoDbConfig.of(DefaultScopedConfig.dittoScoped(rootConfig));
    }

    private MongoDbTimeseriesAdapter newAdapterWithRetention(final Duration retention)
            throws Exception {
        final MongoDbTimeseriesAdapterConfig config = DefaultMongoDbTimeseriesAdapterConfig.of(
                mongoDbConfig(), "ts_", Granularity.SECONDS, retention);
        final MongoDbTimeseriesAdapter newAdapter = new MongoDbTimeseriesAdapter(config);
        newAdapter.initialize().toCompletableFuture().get();
        return newAdapter;
    }

    private static Long readExpireAfterSeconds(final String collectionName) throws Exception {
        final MongoClient client = MongoClients.create(new ConnectionString(uri));
        try {
            final List<Document> infos = collectDocuments(client.getDatabase(DATABASE)
                    .listCollections()
                    .filter(com.mongodb.client.model.Filters.eq("name", collectionName)));
            assertThat(infos).hasSize(1);
            final Document info = infos.get(0);
            // TTL on a time series collection surfaces as expireAfterSeconds, either top-level or
            // under options depending on server version — accept whichever carries it.
            final Object topLevel = info.get("expireAfterSeconds");
            if (topLevel instanceof Number number) {
                return number.longValue();
            }
            final Document options = info.get("options", Document.class);
            final Object inOptions = options == null ? null : options.get("expireAfterSeconds");
            return inOptions instanceof Number number ? number.longValue() : null;
        } finally {
            client.close();
        }
    }

    private static List<Document> collectDocuments(final org.reactivestreams.Publisher<Document> pub)
            throws Exception {
        final List<Document> collected = new ArrayList<>();
        final java.util.concurrent.CompletableFuture<Void> done =
                new java.util.concurrent.CompletableFuture<>();
        pub.subscribe(new Subscriber<Document>() {
            @Override public void onSubscribe(final Subscription s) { s.request(Long.MAX_VALUE); }
            @Override public void onNext(final Document d) { collected.add(d); }
            @Override public void onError(final Throwable t) { done.completeExceptionally(t); }
            @Override public void onComplete() { done.complete(null); }
        });
        done.get();
        return collected;
    }

    private void writeRampSeries() throws Exception {
        final int[] minutes = {5, 15, 25, 35, 45, 55};
        final double[] values = {10, 20, 30, 40, 50, 60};
        final List<TimeseriesDataPoint> batch = new ArrayList<>();
        for (int i = 0; i < minutes.length; i++) {
            batch.add(dataPoint(BUCKET_HOUR.plus(minutes[i], ChronoUnit.MINUTES), values[i]));
        }
        adapter.writeBatch(batch).toCompletableFuture().get();
    }

    private List<TimeseriesDataValue> aggregate(final Duration step, final Aggregation agg)
            throws Exception {
        final TimeseriesQuery query = TimeseriesQuery.of(thingId, Collections.singletonList(PATH),
                BUCKET_HOUR, BUCKET_HOUR_END, step, agg, null, null, null);
        return adapter.query(query).toCompletableFuture().get().get(0).getData();
    }

    private List<TimeseriesDataValue> percentile(final Duration step, final double pct)
            throws Exception {
        final TimeseriesQuery query = TimeseriesQuery.of(thingId, Collections.singletonList(PATH),
                BUCKET_HOUR, BUCKET_HOUR_END, step, Aggregation.PERCENTILE, null, null, null, pct);
        return adapter.query(query).toCompletableFuture().get().get(0).getData();
    }

    @Test
    public void healthIsUpAfterInitialise() {
        assertThat(adapter.getHealth())
                .isEqualTo(org.eclipse.ditto.timeseries.api.HealthStatus.UP);
    }

    private TimeseriesQuery buildQuery(final Instant from, final Instant to) {
        return TimeseriesQuery.of(
                thingId, Collections.singletonList(PATH), from, to);
    }

    private TimeseriesDataPoint dataPoint(final Instant timestamp, final double value) {
        return dataPoint(timestamp, value, PATH);
    }

    private TimeseriesDataPoint dataPoint(final Instant timestamp, final double value,
            final JsonPointer path) {

        return dataPoint(timestamp, value, path, 1L);
    }

    private TimeseriesDataPoint dataPoint(final Instant timestamp, final double value,
            final JsonPointer path, final long revision) {

        final Map<String, JsonValue> tags = new LinkedHashMap<>();
        tags.put("attributes/building", JsonValue.of("A"));
        tags.put("attributes/floor", JsonValue.of(2));
        return TimeseriesDataPoint.of(
                thingId, path, timestamp, JsonValue.of(value), revision, tags, "cel");
    }

    private TimeseriesDataPoint dataPointWithTags(final Instant timestamp, final double value,
            final Map<String, JsonValue> tags) {
        return TimeseriesDataPoint.of(
                thingId, PATH, timestamp, JsonValue.of(value), 1L, tags, "cel");
    }

    /** Drains a publisher synchronously — used only for the AfterClass DB-drop. */
    private static void blockUntilComplete(final org.reactivestreams.Publisher<?> publisher)
            throws Exception {

        final java.util.concurrent.CompletableFuture<Void> future =
                new java.util.concurrent.CompletableFuture<>();
        publisher.subscribe(new Subscriber<Object>() {

            @Override
            public void onSubscribe(final Subscription s) { s.request(Long.MAX_VALUE); }
            @Override
            public void onNext(final Object item) { /* discard */ }
            @Override
            public void onError(final Throwable t) { future.completeExceptionally(t); }
            @Override
            public void onComplete() { future.complete(null); }
        });
        future.get();
    }

    @SuppressWarnings("unused")
    private static Document anyDoc() {
        // Suppress import-purge: keeps the Document import explicit so future authors don't
        // have to remember to add it when extending the test.
        return new Document();
    }
}
