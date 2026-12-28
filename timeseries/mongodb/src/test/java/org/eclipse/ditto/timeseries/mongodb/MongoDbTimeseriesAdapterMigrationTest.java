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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.bson.Document;
import org.eclipse.ditto.internal.utils.config.DittoConfigError;
import org.bson.conversions.Bson;
import org.eclipse.ditto.internal.utils.persistence.mongo.config.MongoDbConfig;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.api.HealthStatus;
import org.eclipse.ditto.timeseries.api.RetentionTiers;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.mockito.InOrder;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscription;

import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.result.InsertOneResult;
import com.mongodb.client.result.UpdateResult;
import com.mongodb.reactivestreams.client.AggregatePublisher;
import com.mongodb.reactivestreams.client.ListCollectionNamesPublisher;
import com.mongodb.reactivestreams.client.ListCollectionsPublisher;
import com.mongodb.reactivestreams.client.MongoClient;
import com.mongodb.reactivestreams.client.MongoCollection;
import com.mongodb.reactivestreams.client.MongoDatabase;
import com.typesafe.config.ConfigFactory;

/**
 * Order and retry of migrating an existing collection to retention tiers, against a mocked driver.
 */
public final class MongoDbTimeseriesAdapterMigrationTest {

    private static final String COLLECTION = "ts_org_eclipse_ditto";
    private static final long NINETY_DAYS = Duration.ofDays(90).toSeconds();
    private static final long ONE_YEAR = Duration.ofDays(365).toSeconds();
    private static final long TEN_YEARS = Duration.ofDays(3650).toSeconds();

    private final MongoDatabase database = mock(MongoDatabase.class);
    @SuppressWarnings("unchecked")
    private final MongoCollection<Document> collection = mock(MongoCollection.class);
    private MongoDbTimeseriesAdapterConfig config;

    @Before
    public void setUp() {
        config = DefaultMongoDbTimeseriesAdapterConfig.of(mock(MongoDbConfig.class),
                ConfigFactory.parseString("collection-prefix = \"ts_\"\ngranularity = seconds\nretention = 90d"),
                RetentionTiers.of(List.of(Duration.ofDays(30), Duration.ofDays(90), Duration.ofDays(3650)),
                        Duration.ofDays(3650)));
        when(database.getCollection(eq(COLLECTION), eq(Document.class))).thenReturn(collection);
        final ListCollectionNamesPublisher names = mock(ListCollectionNamesPublisher.class);
        stubPublisher(names, COLLECTION);
        when(database.listCollectionNames()).thenReturn(names);
        when(collection.insertMany(any())).thenAnswer(i -> emitting(mock(InsertOneResult.class)));
        when(collection.insertOne(any(Document.class))).thenAnswer(i -> emitting(mock(InsertOneResult.class)));
        when(collection.createIndex(any(Bson.class), any(IndexOptions.class))).thenAnswer(i -> emitting("index"));
        when(collection.updateMany(any(Bson.class), any(Bson.class)))
                .thenAnswer(i -> emitting(mock(UpdateResult.class)));
        when(database.runCommand(any(Bson.class))).thenAnswer(i -> emitting(new Document("ok", 1)));
        currentExpiry(NINETY_DAYS);
        storedLabels();
    }

    @Test
    public void theExpiryIsRaisedOnlyAfterTheIndexAndTheLabels() {
        write(newAdapter());

        final InOrder order = inOrder(collection, database);
        order.verify(collection).createIndex(any(Bson.class), argThat(indexNamed("ditto_retention_90d")));
        order.verify(collection).updateMany(any(Bson.class), any(Bson.class));
        order.verify(database).runCommand(eq(collMod(TEN_YEARS)));
    }

    @Test
    public void aFailedIndexKeepsTheExpiryWithoutFailingTheWrite() {
        when(collection.createIndex(any(Bson.class), any(IndexOptions.class)))
                .thenAnswer(i -> failing(new IllegalStateException("index build failed")));

        write(newAdapter());

        verify(collection).insertMany(any());
        verify(collection, never()).updateMany(any(Bson.class), any(Bson.class));
        verify(database, never()).runCommand(any(Bson.class));
    }

    @Test(timeout = 10_000)
    public void aWriteDoesNotWaitForAnIndexBuild() {
        when(collection.createIndex(any(Bson.class), any(IndexOptions.class))).thenAnswer(i -> pending());

        write(newAdapter());

        verify(collection).insertMany(any());
    }

    @Test
    public void openingACollectionIndexesEveryRetentionItWouldKeepLonger() {
        currentExpiry(TEN_YEARS);

        write(newAdapter());

        verify(collection).createIndex(any(Bson.class), argThat(indexNamed("ditto_retention_30d")));
        verify(collection).createIndex(any(Bson.class), argThat(indexNamed("ditto_retention_90d")));
        verify(collection, never()).createIndex(any(Bson.class), argThat(indexNamed("ditto_retention_3650d")));
    }

    @Test
    public void raisingTheExpiryFirstIndexesStoredLabelsItWouldKeepLonger() {
        currentExpiry(ONE_YEAR);
        storedLabels("365d", "30d", "3650d", "unlimited");

        write(newAdapter());

        final InOrder order = inOrder(collection, database);
        order.verify(collection).createIndex(any(Bson.class), argThat(indexNamed("ditto_retention_365d")));
        order.verify(database).runCommand(eq(collMod(TEN_YEARS)));
        verify(collection).createIndex(any(Bson.class), argThat(indexNamed("ditto_retention_30d")));
        verify(collection, never()).createIndex(any(Bson.class), argThat(indexNamed("ditto_retention_3650d")));
        verify(collection, never()).createIndex(any(Bson.class), argThat(indexNamed("ditto_retention_unlimited")));
    }

    @Test
    public void failedLabellingKeepsTheExpiry() {
        when(collection.updateMany(any(Bson.class), any(Bson.class)))
                .thenAnswer(i -> failing(new IllegalStateException("primary stepped down")));

        write(newAdapter());

        verify(database, never()).runCommand(any(Bson.class));
    }

    @Test
    public void aFailedMigrationIsRetriedByALaterWrite() throws InterruptedException {
        when(database.runCommand(any(Bson.class)))
                .thenAnswer(i -> failing(new IllegalStateException("not authorized to execute command collMod")))
                .thenAnswer(i -> emitting(new Document("ok", 1)));
        final MongoDbTimeseriesAdapter adapter = newAdapter();

        write(adapter);
        TimeUnit.MILLISECONDS.sleep(300);
        write(adapter);

        verify(database, times(2)).runCommand(eq(collMod(TEN_YEARS)));
    }

    @Test
    public void aRetryOnlyRepeatsTheStepsThatFailed() throws InterruptedException {
        when(database.runCommand(eq(collMod(TEN_YEARS))))
                .thenAnswer(i -> failing(new IllegalStateException("not authorized to execute command collMod")))
                .thenAnswer(i -> emitting(new Document("ok", 1)));
        final MongoDbTimeseriesAdapter adapter = newAdapter();

        write(adapter);
        TimeUnit.MILLISECONDS.sleep(300);
        write(adapter);

        verify(database, times(2)).runCommand(eq(collMod(TEN_YEARS)));
        verify(collection, times(1)).aggregate(anyList());
        verify(collection, times(1)).updateMany(any(Bson.class), any(Bson.class));
    }

    @Test
    public void aMigrationThatKeepsFailingIsRetriedLessOften() throws InterruptedException {
        when(database.runCommand(eq(collMod(TEN_YEARS))))
                .thenAnswer(i -> failing(new IllegalStateException("not authorized to execute command collMod")));
        final MongoDbTimeseriesAdapter adapter =
                MongoDbTimeseriesAdapter.forTesting(mock(MongoClient.class), database, config, Duration.ofMillis(200));

        write(adapter);
        TimeUnit.MILLISECONDS.sleep(300);
        write(adapter);
        TimeUnit.MILLISECONDS.sleep(300);
        write(adapter);

        verify(database, times(2)).runCommand(eq(collMod(TEN_YEARS)));
    }

    @Test
    public void theRetryDelayDoublesUpToAnHour() {
        final Duration first = Duration.ofMinutes(1);

        assertThat(MongoDbTimeseriesAdapter.migrationRetryDelay(first, 1)).isEqualTo(first);
        assertThat(MongoDbTimeseriesAdapter.migrationRetryDelay(first, 2)).isEqualTo(Duration.ofMinutes(2));
        assertThat(MongoDbTimeseriesAdapter.migrationRetryDelay(first, 6)).isEqualTo(Duration.ofMinutes(32));
        assertThat(MongoDbTimeseriesAdapter.migrationRetryDelay(first, 7)).isEqualTo(Duration.ofHours(1));
        assertThat(MongoDbTimeseriesAdapter.migrationRetryDelay(first, Integer.MAX_VALUE))
                .isEqualTo(Duration.ofHours(1));
    }

    @Test
    public void theAdapterIsDegradedUntilTheMigrationSucceeds() throws InterruptedException {
        when(database.runCommand(eq(collMod(TEN_YEARS))))
                .thenAnswer(i -> failing(new IllegalStateException("not authorized to execute command collMod")))
                .thenAnswer(i -> emitting(new Document("ok", 1)));
        final MongoDbTimeseriesAdapter adapter = newAdapter();

        write(adapter);
        assertThat(health(adapter)).isEqualTo(HealthStatus.DEGRADED);

        writeUntil(adapter, () -> health(adapter) == HealthStatus.UP);
    }

    @Test
    public void theAdapterIsDegradedUntilAFailedTierIndexIsCreated() throws InterruptedException {
        currentExpiry(TEN_YEARS);
        when(collection.createIndex(any(Bson.class), argThat(indexNamed("ditto_retention_30d"))))
                .thenAnswer(i -> failing(new IllegalStateException("index build failed")))
                .thenAnswer(i -> emitting("index"));
        final MongoDbTimeseriesAdapter adapter = newAdapter();

        write(adapter);
        assertThat(health(adapter)).isEqualTo(HealthStatus.DEGRADED);

        writeUntil(adapter, () -> health(adapter) == HealthStatus.UP);
    }

    @Test
    public void theAdapterStaysDegradedWhileAnotherTierIndexIsMissing() throws InterruptedException {
        currentExpiry(TEN_YEARS);
        when(collection.createIndex(any(Bson.class), argThat(indexNamed("ditto_retention_30d"))))
                .thenAnswer(i -> failing(new IllegalStateException("index build failed")))
                .thenAnswer(i -> emitting("index"));
        when(collection.createIndex(any(Bson.class), argThat(indexNamed("ditto_retention_90d"))))
                .thenAnswer(i -> failing(new IllegalStateException("index build failed")));
        final MongoDbTimeseriesAdapter adapter = newAdapter();

        writeUntil(adapter, () -> createIndexCalls("ditto_retention_30d") >= 2);

        assertThat(health(adapter)).isEqualTo(HealthStatus.DEGRADED);
    }

    @Test
    public void aSucceededMigrationRunsOnce() throws InterruptedException {
        final MongoDbTimeseriesAdapter adapter = newAdapter();

        write(adapter);
        TimeUnit.MILLISECONDS.sleep(300);
        write(adapter);

        verify(collection, times(1)).updateMany(any(Bson.class), any(Bson.class));
    }

    @Test
    public void aCollectionAlreadyAtTheTargetExpiryIsNotScannedAgain() {
        currentExpiry(TEN_YEARS);

        write(newAdapter());

        verify(collection, never()).updateMany(any(Bson.class), any(Bson.class));
        verify(database, never()).runCommand(any(Bson.class));
    }

    @Test
    public void aServerOlderThanSevenIsRefused() {
        final MongoDatabase old = mock(MongoDatabase.class);
        when(old.runCommand(any(Bson.class))).thenAnswer(i -> emitting(
                new Document("version", "6.0.14").append("versionArray", Arrays.asList(6, 0, 14, 0))));
        final MongoDatabase current = mock(MongoDatabase.class);
        when(current.runCommand(any(Bson.class))).thenAnswer(i -> emitting(
                new Document("version", "7.0.2").append("versionArray", Arrays.asList(7, 0, 2, 0))));

        assertThatThrownBy(() -> MongoDbTimeseriesAdapter.requirePartialTtlIndexSupport(old)
                .toCompletableFuture().join())
                .hasRootCauseInstanceOf(DittoConfigError.class)
                .hasMessageContaining("6.0.14");
        assertThat(MongoDbTimeseriesAdapter.requirePartialTtlIndexSupport(current).toCompletableFuture().join())
                .isNull();
    }

    private MongoDbTimeseriesAdapter newAdapter() {
        return MongoDbTimeseriesAdapter.forTesting(mock(MongoClient.class), database, config, Duration.ofMillis(50));
    }

    private static HealthStatus health(final MongoDbTimeseriesAdapter adapter) {
        return adapter.checkHealth().toCompletableFuture().join();
    }

    private static void writeUntil(final MongoDbTimeseriesAdapter adapter, final BooleanSupplier condition)
            throws InterruptedException {

        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        write(adapter);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition reached within 5s").isLessThan(deadline);
            TimeUnit.MILLISECONDS.sleep(20);
            write(adapter);
        }
    }

    private long createIndexCalls(final String indexName) {
        return Mockito.mockingDetails(collection).getInvocations().stream()
                .filter(invocation -> invocation.getMethod().getName().equals("createIndex"))
                .filter(invocation -> invocation.getArguments().length == 2 &&
                        invocation.getArguments()[1] instanceof IndexOptions options &&
                        indexName.equals(options.getName()))
                .count();
    }

    private static void write(final MongoDbTimeseriesAdapter adapter) {
        adapter.writeBatch(List.of(TimeseriesDataPoint.of(ThingId.of("org.eclipse.ditto", "sensor-1"),
                JsonPointer.of("/features/env/properties/temperature"), Instant.parse("2026-01-15T10:30:00Z"),
                JsonValue.of(23.5), 1L, Collections.emptyMap(), null))).toCompletableFuture().join();
    }

    private void currentExpiry(final long seconds) {
        final ListCollectionsPublisher<Document> infos = mock(ListCollectionsPublisher.class);
        when(infos.filter(any(Bson.class))).thenReturn(infos);
        stubPublisher(infos, new Document("name", COLLECTION)
                .append("options", new Document("expireAfterSeconds", seconds)));
        when(database.listCollections()).thenReturn(infos);
    }

    private void storedLabels(final String... labels) {
        @SuppressWarnings("unchecked")
        final AggregatePublisher<Document> groups = mock(AggregatePublisher.class);
        stubPublisher(groups, Arrays.stream(labels).map(label -> new Document("_id", label)).toArray(Document[]::new));
        when(collection.aggregate(anyList())).thenReturn(groups);
    }

    private static org.mockito.ArgumentMatcher<IndexOptions> indexNamed(final String name) {
        return options -> options != null && name.equals(options.getName());
    }

    private static Document collMod(final long seconds) {
        return new Document("collMod", COLLECTION).append("expireAfterSeconds", seconds);
    }

    @SafeVarargs
    private static <T> void stubPublisher(final Publisher<T> publisher, final T... items) {
        org.mockito.Mockito.doAnswer(invocation -> {
            emitting(items).subscribe(invocation.getArgument(0));
            return null;
        }).when(publisher).subscribe(any());
    }

    @SafeVarargs
    private static <T> Publisher<T> emitting(final T... items) {
        return subscriber -> subscriber.onSubscribe(new Subscription() {
            private boolean delivered;

            @Override
            public void request(final long n) {
                if (!delivered) {
                    delivered = true;
                    for (final T item : items) {
                        subscriber.onNext(item);
                    }
                    subscriber.onComplete();
                }
            }

            @Override
            public void cancel() {
            }
        });
    }

    private static <T> Publisher<T> pending() {
        return subscriber -> subscriber.onSubscribe(new Subscription() {
            @Override
            public void request(final long n) {
            }

            @Override
            public void cancel() {
            }
        });
    }

    private static <T> Publisher<T> failing(final Throwable error) {
        return subscriber -> subscriber.onSubscribe(new Subscription() {
            @Override
            public void request(final long n) {
                subscriber.onError(error);
            }

            @Override
            public void cancel() {
            }
        });
    }
}
