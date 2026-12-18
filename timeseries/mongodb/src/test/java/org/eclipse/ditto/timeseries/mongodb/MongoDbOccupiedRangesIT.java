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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import org.eclipse.ditto.timeseries.api.testkit.AbstractOccupiedRangesAdapterTest;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TestRule;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import com.mongodb.reactivestreams.client.MongoClient;
import com.mongodb.reactivestreams.client.MongoClients;
import com.typesafe.config.ConfigFactory;

/**
 * Runs {@link AbstractOccupiedRangesAdapterTest} against the single aggregation of
 * {@link MongoDbTimeseriesAdapter#occupiedRanges}, in a throwaway container or, with
 * {@code TIMESERIES_MONGODB_TEST_URI} set, an existing instance, in its own database dropped afterwards.
 */
public final class MongoDbOccupiedRangesIT extends AbstractOccupiedRangesAdapterTest {

    private static final String URI_OVERRIDE = System.getenv("TIMESERIES_MONGODB_TEST_URI");
    private static final String DATABASE = "ditto_ts_ranges_it";

    @Nullable
    private static final MongoDbResource CONTAINER =
            URI_OVERRIDE == null || URI_OVERRIDE.isEmpty() ? new MongoDbResource("7.0") : null;

    @ClassRule
    public static final TestRule MONGO = CONTAINER == null ? (base, description) -> base : CONTAINER;

    private static String uri;

    @BeforeClass
    public static void resolveUri() {
        uri = CONTAINER == null ? URI_OVERRIDE : "mongodb://" + CONTAINER.getBindIp() + ":" + CONTAINER.getPort();
    }

    @AfterClass
    public static void dropDatabase() throws Exception {
        if (uri == null) {
            return;
        }
        try (MongoClient client = MongoClients.create(uri)) {
            final CompletableFuture<Void> done = new CompletableFuture<>();
            client.getDatabase(DATABASE).drop().subscribe(new Subscriber<Void>() {
                @Override
                public void onSubscribe(final Subscription subscription) {
                    subscription.request(Long.MAX_VALUE);
                }

                @Override
                public void onNext(final Void item) {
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
    }

    @Test
    public void aWriteCreatesTheIndexOnThingPathAndTime() throws Exception {
        final TimeseriesAdapter adapter = createAdapter("it.ranges");
        adapter.initialize().toCompletableFuture().get(30, TimeUnit.SECONDS);
        try {
            adapter.writeBatch(List.of(TimeseriesDataPoint.of(ThingId.of("it.ranges", "indexed"),
                    JsonPointer.of("/features/env/properties/temperature"), Instant.now(), JsonValue.of(1), 1L,
                    Map.of(), null))).toCompletableFuture().get(30, TimeUnit.SECONDS);

            final long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            Optional<Document> index = seriesIndex();
            while (index.isEmpty() && System.nanoTime() < deadline) {
                TimeUnit.MILLISECONDS.sleep(200);
                index = seriesIndex();
            }

            assertThat(index).map(doc -> doc.get("key", Document.class)).hasValue(new Document("meta.thingId", 1)
                    .append("meta.path", 1).append("timestamp", 1));
        } finally {
            adapter.shutdown().toCompletableFuture().get(30, TimeUnit.SECONDS);
        }
    }

    private static Optional<Document> seriesIndex() throws Exception {
        try (MongoClient client = MongoClients.create(uri)) {
            final List<Document> indexes = new ArrayList<>();
            final CompletableFuture<Void> done = new CompletableFuture<>();
            client.getDatabase(DATABASE).getCollection("ts_it_ranges").listIndexes().subscribe(new Subscriber<>() {
                @Override
                public void onSubscribe(final Subscription subscription) {
                    subscription.request(Long.MAX_VALUE);
                }

                @Override
                public void onNext(final Document item) {
                    indexes.add(item);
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
            return indexes.stream()
                    .filter(index -> MongoDbTimeseriesAdapter.SERIES_INDEX_NAME.equals(index.getString("name")))
                    .findFirst();
        }
    }

    @Override
    protected TimeseriesAdapter createAdapter(final String namespace) {
        final var rootConfig = ConfigFactory.parseString(
                "ditto.mongodb.uri = \"" + MongoDbItUris.withDatabase(uri, DATABASE) + "\"");
        final var adapterConfig = ConfigFactory.parseString("collection-prefix = \"ts_\"\ngranularity = seconds");
        return new MongoDbTimeseriesAdapter(DefaultMongoDbTimeseriesAdapterConfig.of(
                DefaultMongoDbConfig.of(DefaultScopedConfig.dittoScoped(rootConfig)), adapterConfig,
                RetentionTiers.disabled()));
    }
}
