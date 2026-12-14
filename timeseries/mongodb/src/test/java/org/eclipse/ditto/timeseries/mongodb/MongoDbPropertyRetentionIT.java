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

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import javax.annotation.Nullable;

import org.bson.Document;
import org.eclipse.ditto.internal.utils.config.DefaultScopedConfig;
import org.eclipse.ditto.internal.utils.persistence.mongo.config.DefaultMongoDbConfig;
import org.eclipse.ditto.internal.utils.test.docker.mongo.MongoDbResource;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.api.RetentionTiers;
import org.eclipse.ditto.timeseries.api.TimeseriesAdapter;
import org.eclipse.ditto.timeseries.api.testkit.AbstractPropertyRetentionAdapterIT;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TestRule;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import com.mongodb.reactivestreams.client.MongoClient;
import com.mongodb.reactivestreams.client.MongoClients;
import com.typesafe.config.ConfigFactory;

/**
 * Runs {@link AbstractPropertyRetentionAdapterIT} against MongoDB 7.0+, in a throwaway container or, with
 * {@code TIMESERIES_MONGODB_TEST_URI} set, an existing instance, in its own database dropped afterwards.
 */
public final class MongoDbPropertyRetentionIT extends AbstractPropertyRetentionAdapterIT {

    private static final String URI_OVERRIDE = System.getenv("TIMESERIES_MONGODB_TEST_URI");
    private static final String DATABASE = "ditto_ts_retention_it";

    @Nullable
    private static final MongoDbResource CONTAINER =
            URI_OVERRIDE == null || URI_OVERRIDE.isEmpty() ? new MongoDbResource("7.0") : null;

    @ClassRule
    public static final TestRule MONGO = CONTAINER == null ? (base, description) -> base : CONTAINER;

    private static String uri;

    @BeforeClass
    public static void resolveUri() throws Exception {
        if (CONTAINER == null) {
            uri = URI_OVERRIDE;
        } else {
            uri = "mongodb://" + CONTAINER.getBindIp() + ":" + CONTAINER.getPort();
            try (MongoClient client = MongoClients.create(uri)) {
                // Only in the throwaway container: the TTL monitor runs every 60s by default.
                await(client.getDatabase("admin").runCommand(new Document("setParameter", 1)
                        .append("ttlMonitorSleepSecs", 1)));
            }
        }
    }

    @AfterClass
    public static void dropDatabase() throws Exception {
        if (uri != null) {
            try (MongoClient client = MongoClients.create(uri)) {
                await(client.getDatabase(DATABASE).drop());
            }
        }
    }

    private static void await(final Publisher<?> publisher) throws Exception {
        final CompletableFuture<Void> done = new CompletableFuture<>();
        publisher.subscribe(new Subscriber<Object>() {
            @Override
            public void onSubscribe(final Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(final Object item) {
            }

            @Override
            public void onError(final Throwable throwable) {
                done.completeExceptionally(throwable);
            }

            @Override
            public void onComplete() {
                done.complete(null);
            }
        });
        done.get(30, TimeUnit.SECONDS);
    }

    @Override
    protected TimeseriesAdapter createAdapter(final RetentionTiers tiers, final String namespace) {
        return adapter(tiers, "ts_");
    }

    @Test
    public void anExistingCollectionIsLabelledBeforeItsExpiryIsRaised() throws Exception {
        final String prefix = "ts_migration_" + UUID.randomUUID().toString().substring(0, 8) + "_";
        final ThingId thingId = ThingId.of("it.retention", "sensor-migration");
        final JsonPointer path = JsonPointer.of("/features/s/properties/temperature");
        final Instant old = Instant.now().minus(Duration.ofDays(40)).truncatedTo(ChronoUnit.SECONDS);

        final MongoDbTimeseriesAdapter withoutTiers = adapter(RetentionTiers.disabled(), prefix);
        withoutTiers.initialize().toCompletableFuture().get(30, TimeUnit.SECONDS);
        withoutTiers.writeBatch(List.of(TimeseriesDataPoint.of(thingId, path, old, JsonValue.of(1), 1L, Map.of(),
                null))).toCompletableFuture().get(30, TimeUnit.SECONDS);
        withoutTiers.shutdown().toCompletableFuture().get(30, TimeUnit.SECONDS);

        final MongoDbTimeseriesAdapter withTiers = adapter(TIERS, prefix);
        withTiers.initialize().toCompletableFuture().get(30, TimeUnit.SECONDS);
        try {
            withTiers.writeBatch(List.of(TimeseriesDataPoint.of(thingId, path, old.plusSeconds(1), JsonValue.of(2), 1L,
                    Map.of(), null))).toCompletableFuture().get(30, TimeUnit.SECONDS);

            final String collection = prefix + "it_retention";
            final long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            Document options = collectionOptions(collection);
            while (!Long.valueOf(3650L * 86400).equals(expireAfterSeconds(options)) && System.nanoTime() < deadline) {
                TimeUnit.MILLISECONDS.sleep(200);
                options = collectionOptions(collection);
            }

            assertThat(expireAfterSeconds(options)).as("collection expiry raised").isEqualTo(3650L * 86400);
            assertThat(count(collection, new Document("meta.ret", new Document("$exists", false))))
                    .as("unlabelled points").isZero();
            assertThat(count(collection, new Document("meta.ret", "90d"))).isEqualTo(2);
            assertThat(indexNames(collection)).contains("ditto_retention_90d");
        } finally {
            withTiers.shutdown().toCompletableFuture().get(30, TimeUnit.SECONDS);
        }
    }

    private static MongoDbTimeseriesAdapter adapter(final RetentionTiers tiers, final String prefix) {
        final var rootConfig = ConfigFactory.parseString(
                "ditto.mongodb.uri = \"" + MongoDbItUris.withDatabase(uri, DATABASE) + "\"");
        final var adapterConfig = ConfigFactory.parseString("collection-prefix = \"" + prefix + "\"\n" +
                "granularity = seconds\n" +
                "retention = " + NAMESPACE_RETENTION.toDays() + "d");
        return new MongoDbTimeseriesAdapter(DefaultMongoDbTimeseriesAdapterConfig.of(
                DefaultMongoDbConfig.of(DefaultScopedConfig.dittoScoped(rootConfig)), adapterConfig, tiers));
    }

    @Nullable
    private static Long expireAfterSeconds(final Document options) {
        final Object seconds = options.get("expireAfterSeconds");
        return seconds instanceof Number number ? number.longValue() : null;
    }

    private static Document collectionOptions(final String collection) throws Exception {
        try (MongoClient client = MongoClients.create(uri)) {
            return first(client.getDatabase(DATABASE).listCollections()
                    .filter(new Document("name", collection))).get("options", Document.class);
        }
    }

    private static long count(final String collection, final Document filter) throws Exception {
        try (MongoClient client = MongoClients.create(uri)) {
            return first(client.getDatabase(DATABASE).getCollection(collection).countDocuments(filter));
        }
    }

    private static List<String> indexNames(final String collection) throws Exception {
        try (MongoClient client = MongoClients.create(uri)) {
            final List<String> names = new ArrayList<>();
            final CompletableFuture<Void> done = new CompletableFuture<>();
            client.getDatabase(DATABASE).getCollection(collection).listIndexes().subscribe(new Subscriber<>() {
                @Override
                public void onSubscribe(final Subscription subscription) {
                    subscription.request(Long.MAX_VALUE);
                }

                @Override
                public void onNext(final Document index) {
                    names.add(index.getString("name"));
                }

                @Override
                public void onError(final Throwable throwable) {
                    done.completeExceptionally(throwable);
                }

                @Override
                public void onComplete() {
                    done.complete(null);
                }
            });
            done.get(30, TimeUnit.SECONDS);
            return names;
        }
    }

    private static <T> T first(final Publisher<T> publisher) throws Exception {
        final CompletableFuture<T> result = new CompletableFuture<>();
        publisher.subscribe(new Subscriber<T>() {
            @Override
            public void onSubscribe(final Subscription subscription) {
                subscription.request(1);
            }

            @Override
            public void onNext(final T item) {
                result.complete(item);
            }

            @Override
            public void onError(final Throwable throwable) {
                result.completeExceptionally(throwable);
            }

            @Override
            public void onComplete() {
                result.completeExceptionally(new IllegalStateException("no result"));
            }
        });
        return result.get(30, TimeUnit.SECONDS);
    }
}
