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

import static org.eclipse.ditto.base.model.common.ConditionChecker.checkNotNull;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.annotation.Nullable;
import javax.annotation.concurrent.ThreadSafe;

import org.apache.pekko.actor.ActorSystem;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;
import org.eclipse.ditto.internal.utils.config.DefaultScopedConfig;
import org.eclipse.ditto.internal.utils.config.DittoConfigError;
import org.eclipse.ditto.internal.utils.persistence.mongo.DittoMongoClient;
import org.eclipse.ditto.internal.utils.persistence.mongo.MongoClientWrapper;
import org.eclipse.ditto.internal.utils.persistence.mongo.config.DefaultMongoDbConfig;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.api.Capabilities;
import org.eclipse.ditto.timeseries.api.HealthStatus;
import org.eclipse.ditto.timeseries.api.RetentionTiers;
import org.eclipse.ditto.timeseries.api.SeriesRange;
import org.eclipse.ditto.timeseries.api.TimeseriesAdapter;
import org.eclipse.ditto.timeseries.api.compute.TimeseriesComputeKernel;
import org.eclipse.ditto.timeseries.model.AggregatedTimeseriesResult;
import org.eclipse.ditto.timeseries.model.Aggregation;
import org.eclipse.ditto.timeseries.model.CrossThingTimeseriesQuery;
import org.eclipse.ditto.timeseries.model.FillStrategy;
import org.eclipse.ditto.timeseries.model.GroupBy;
import org.eclipse.ditto.timeseries.model.SortOrder;
import org.eclipse.ditto.timeseries.model.TimeseriesCursor;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.eclipse.ditto.timeseries.model.TimeseriesDataValue;
import org.eclipse.ditto.timeseries.model.TimeseriesQuery;
import org.eclipse.ditto.timeseries.model.TimeseriesQueryInvalidException;
import org.eclipse.ditto.timeseries.model.TimeseriesQueryResult;
import org.eclipse.ditto.timeseries.model.TimeseriesResultMeta;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.BsonField;
import com.mongodb.client.model.CreateCollectionOptions;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.TimeSeriesGranularity;
import com.mongodb.client.model.TimeSeriesOptions;
import com.mongodb.client.model.Updates;
import com.mongodb.reactivestreams.client.FindPublisher;
import com.mongodb.reactivestreams.client.MongoClient;
import com.mongodb.reactivestreams.client.MongoCollection;
import com.mongodb.reactivestreams.client.MongoDatabase;

import com.typesafe.config.Config;

/**
 * Default Ditto-shipped {@link TimeseriesAdapter} backed by MongoDB Time Series collections.
 * <p>
 * Phase 1 implements the full lifecycle ({@link #initialize}, {@link #shutdown},
 * {@link #getHealth}), the ingestion paths ({@link #write}, {@link #writeBatch}) and the raw
 * read path ({@link #query}). Per-namespace collections are created on first use as native
 * MongoDB Time Series collections (i.e. {@code createCollection} with {@code TimeSeriesOptions})
 * — once a collection exists with that storage layout MongoDB applies bucketed columnar storage
 * which is what we actually want for timeseries reads. The granularity is configured globally
 * (see {@link MongoDbTimeseriesAdapterConfig#getGranularity}); a future phase will pick it
 * per-(namespace, cadence) once we have ingestion-side cadence detection.
 */
@ThreadSafe
public final class MongoDbTimeseriesAdapter implements TimeseriesAdapter {

    private static final Logger LOGGER = LoggerFactory.getLogger(MongoDbTimeseriesAdapter.class);

    private static final Duration RETENTION_RETRY_DELAY = Duration.ofMinutes(1);
    private static final Duration MIGRATION_MAX_RETRY_DELAY = Duration.ofHours(1);

    static final String SERIES_INDEX_NAME = "ditto_series";

    /**
     * MongoDB's error code for an index on the same keys under another name.
     */
    private static final int INDEX_OPTIONS_CONFLICT = 85;

    /**
     * MongoDB field name for the time-series timestamp axis. Stored as the {@code timeField} in the
     * collection's TimeSeriesOptions so MongoDB knows which field to bucket on. Mirrors the value
     * already in use by {@link TimeseriesBsonMapper#FIELD_TIMESTAMP}.
     */
    static final String TIME_FIELD = TimeseriesBsonMapper.FIELD_TIMESTAMP;
    private static final String ID_FIELD = "_id";

    /**
     * MongoDB field name for the meta document. Stored as the {@code metaField} in the
     * TimeSeriesOptions so MongoDB co-locates points with the same {@code thingId}/{@code path}
     * tuple in the same bucket — which is what makes per-thing reads fast.
     */
    static final String META_FIELD = "meta";

    /** {@code _id} sub-field holding the {@code $dateTrunc}ed bucket start of a cross-Thing group. */
    private static final String GROUP_FIELD_BUCKET = "b";

    /** {@code _id} sub-field holding the series path of a cross-Thing group. */
    private static final String GROUP_FIELD_PATH = "p";

    /** {@code _id} sub-field holding the Thing ID when grouping by {@code thingId}. */
    private static final String GROUP_FIELD_THING_ID = "t";

    /**
     * Prefix for {@code _id} sub-fields holding a tag dimension. Tag keys are sanitised into this
     * namespace because a raw Ditto tag key may contain {@code .} or {@code $}, neither of which is
     * legal in a Mongo {@code _id} sub-field name.
     */
    private static final String GROUP_FIELD_TAG_PREFIX = "g_";

    /** Applied when a cross-Thing query does not specify {@code maxGroups}. */
    private static final int DEFAULT_CROSS_THING_MAX_GROUPS =
            CrossThingTimeseriesQuery.DEFAULT_MAX_GROUPS;

    private static final int MAX_GROUPS_CEILING = CrossThingTimeseriesQuery.MAX_GROUPS_CEILING;

    /**
     * Config path of the adapter settings. Not the extension's {@code extension-config}: Ditto parses that as a map
     * whose keys are paths, which would split dotted namespaces in {@code retention-overrides}.
     */
    static final String CONFIG_PATH = "ditto.timeseries.adapter.mongodb";

    private final Duration retentionRetryDelay;
    private final MongoDbTimeseriesAdapterConfig config;

    private final AtomicReference<State> state = new AtomicReference<>(State.notInitialized());

    /**
     * Per-collection-name "ensured" cache. The first writer for a given namespace triggers an
     * idempotent {@code createCollection} with the appropriate {@link TimeSeriesOptions}; concurrent
     * writers attach to the same in-flight {@link CompletionStage}. Failed creates are evicted so
     * the next caller can retry.
     */
    private final ConcurrentHashMap<String, CompletionStage<Void>> ensuredCollections =
            new ConcurrentHashMap<>();

    /**
     * Per collection and retention label: the partial TTL index that expires the points with that label.
     */
    private final ConcurrentHashMap<String, CompletionStage<Void>> ensuredRetentionIndexes =
            new ConcurrentHashMap<>();

    /**
     * Per existing collection: labelling its points without a retention and then changing its expiry to
     * {@link RetentionLabels#collectionExpiry}, in the background.
     */
    private final ConcurrentHashMap<String, CompletionStage<Void>> migratedCollections = new ConcurrentHashMap<>();

    /**
     * Per collection whose migration failed: the failures in a row, which set the delay before the next attempt.
     */
    private final ConcurrentHashMap<String, Integer> migrationFailures = new ConcurrentHashMap<>();

    /**
     * Collections whose stored labels are indexed and whose points all carry a label, so a retried migration only
     * changes the expiry.
     */
    private final Set<String> labelledCollections = ConcurrentHashMap.newKeySet();

    /**
     * TTL indexes, as collection and label, whose last attempt failed.
     */
    private final Set<String> failedRetentionIndexes = ConcurrentHashMap.newKeySet();

    /**
     * Per collection: the TTL indexes of every tier and of the namespace retention, in the background.
     */
    private final ConcurrentHashMap<String, CompletionStage<Void>> tierIndexes = new ConcurrentHashMap<>();

    /**
     * Per collection: the index on Thing, path and time that reads of one Thing use. The {@code meta} index of a Time
     * Series collection only serves a match on the whole {@code meta} document.
     */
    private final ConcurrentHashMap<String, CompletionStage<Void>> seriesIndexes = new ConcurrentHashMap<>();

    /**
     * Creates the adapter as the {@code timeseries-adapter} extension, configured by {@code ditto.mongodb} and
     * {@value #CONFIG_PATH}.
     *
     * @param actorSystem the actor system.
     * @param extensionConfig the {@code extension-config} of the extension, unused.
     */
    public MongoDbTimeseriesAdapter(final ActorSystem actorSystem, final Config extensionConfig) {
        this(configOf(actorSystem.settings().config()));
    }

    /**
     * @param config the adapter configuration.
     */
    public MongoDbTimeseriesAdapter(final MongoDbTimeseriesAdapterConfig config) {
        this(config, RETENTION_RETRY_DELAY);
    }

    private MongoDbTimeseriesAdapter(final MongoDbTimeseriesAdapterConfig config, final Duration retentionRetryDelay) {
        this.config = checkNotNull(config, "config");
        this.retentionRetryDelay = retentionRetryDelay;
    }

    @Override
    public Optional<Duration> getRetention(final String namespace) {
        return config.getRetention(namespace);
    }

    @Override
    public boolean supportsPropertyRetention() {
        return true;
    }

    static MongoDbTimeseriesAdapterConfig configOf(final Config rootConfig) {
        return DefaultMongoDbTimeseriesAdapterConfig.of(
                DefaultMongoDbConfig.of(DefaultScopedConfig.dittoScoped(rootConfig)),
                rootConfig.getConfig(CONFIG_PATH),
                RetentionTiers.fromConfig(rootConfig));
    }

    @Override
    public Capabilities capabilities() {
        return config.getCapabilities();
    }

    @Override
    public CompletionStage<Void> initialize() {
        final MongoDbTimeseriesAdapterConfig mongoConfig = config;

        // MongoClientWrapper gives IAM auth, pool sizing and SSL from the same config the sibling
        // services use. The database name is the URI's path segment — there is no separate
        // `ditto.mongodb.database` key — and is exposed via getDefaultDatabase().
        final DittoMongoClient client;
        final MongoDatabase database;
        try {
            client = MongoClientWrapper.newInstance(mongoConfig.getMongoDbConfig());
            database = client.getDefaultDatabase();
        } catch (final RuntimeException e) {
            return failedStage(e);
        }
        // MongoClients construction is lazy, so without this probe an unreachable backend would
        // still report UP.
        return asVoidStage(database.runCommand(new Document("ping", 1)))
                .thenCompose(ignored -> mongoConfig.getRetentionTiers().isEnabled()
                        ? requirePartialTtlIndexSupport(database)
                        : CompletableFuture.completedFuture(null))
                .whenComplete((ignored, throwable) -> {
                    if (throwable == null) {
                        final State previous = state.getAndSet(State.initialized(mongoConfig, client, database));
                        if (previous.client != null) {
                            try {
                                previous.client.close();
                            } catch (final RuntimeException ignoredClose) {
                                // Best-effort close of the replaced connection.
                            }
                        }
                    } else {
                        try {
                            client.close();
                        } catch (final RuntimeException ignoredClose) {
                            // Best-effort close — the ping failure is the surfaceable error.
                        }
                    }
                });
    }

    static CompletionStage<Void> requirePartialTtlIndexSupport(final MongoDatabase database) {
        return collectAll(database.runCommand(new Document("buildInfo", 1)))
                .thenApply(results -> results.isEmpty() ? new Document() : results.get(0))
                .thenAccept(buildInfo -> {
                    final List<?> version = buildInfo.getList("versionArray", Object.class);
                    if (version == null || version.isEmpty() || ((Number) version.get(0)).intValue() < 7) {
                        throw new DittoConfigError("<" + RetentionTiers.TIERS_CONFIG_PATH + "> needs " +
                                "partial TTL indexes on time series collections, which MongoDB supports from 7.0, " +
                                "but the server is <" + buildInfo.getString("version") + ">.");
                    }
                });
    }

    @Override
    public CompletionStage<Void> shutdown() {
        final State previous = state.getAndSet(State.shutDown());
        if (previous.client != null) {
            try {
                previous.client.close();
            } catch (final RuntimeException e) {
                return failedStage(e);
            }
        }
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public HealthStatus getHealth() {
        return state.get().health;
    }

    @Override
    public CompletionStage<HealthStatus> checkHealth() {
        final State current = state.get();
        if (current.health != HealthStatus.UP || current.database == null) {
            return CompletableFuture.completedFuture(current.health);
        }
        final long timeoutMillis = current.config.getQueryTimeout().toMillis();
        return collectAll(current.database.runCommand(new Document("ping", 1)))
                .toCompletableFuture()
                .orTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
                .handle((result, error) -> {
                    if (error != null) {
                        LOGGER.warn("MongoDB timeseries backend did not answer a ping: {}", error.toString());
                        return HealthStatus.DOWN;
                    }
                    if (!migrationFailures.isEmpty() || !failedRetentionIndexes.isEmpty()) {
                        LOGGER.warn("Timeseries collections still not migrated to retention tiers: {}; TTL indexes " +
                                "still missing: {}", migrationFailures.keySet(), failedRetentionIndexes);
                        return HealthStatus.DEGRADED;
                    }
                    return HealthStatus.UP;
                });
    }

    @Override
    public CompletionStage<Void> write(final TimeseriesDataPoint dataPoint) {
        checkNotNull(dataPoint, "dataPoint");
        final State current = state.get();
        if (current.health != HealthStatus.UP) {
            return failedStage(new IllegalStateException(
                    "MongoDbTimeseriesAdapter is not initialised."));
        }

        final String namespace = dataPoint.getThingId().getNamespace();
        final boolean tiered = current.config.getRetentionTiers().isEnabled();
        @Nullable final Duration retention =
                tiered ? RetentionLabels.retentionOf(current.config, namespace, null) : null;
        final Document document;
        try {
            document = TimeseriesBsonMapper.toDocument(dataPoint, tiered ? RetentionLabels.label(retention) : null);
        } catch (final RuntimeException e) {
            return failedStage(e);
        }

        return ensureCollection(current, dataPoint.getThingId())
                .thenCompose(collection -> {
                    if (retention != null) {
                        ensureRetentionIndexes(current, collection, collectionNameFor(current.config,
                                dataPoint.getThingId()), namespace, Set.of(retention));
                    }
                    return asVoidStage(collection.insertOne(document));
                });
    }

    @Override
    public CompletionStage<Void> writeBatch(final List<TimeseriesDataPoint> dataPoints) {
        return writeBatch(dataPoints, Map.of());
    }

    /**
     * {@inheritDoc}
     * <p>
     * With retention tiers, every point is labelled in {@code meta.ret} with the retention it is stored with: its
     * entry in {@code retentions}, else the retention of its namespace. Each label kept shorter than the collection
     * gets a partial TTL index, built in the background when the collection is first used and on the first point with
     * the label, without delaying the write; until it exists, those points are kept as long as the collection. Without
     * tiers, {@code retentions} is ignored.
     */
    @Override
    public CompletionStage<Void> writeBatch(final List<TimeseriesDataPoint> dataPoints,
            final Map<JsonPointer, Duration> retentions) {
        checkNotNull(dataPoints, "dataPoints");
        checkNotNull(retentions, "retentions");
        if (dataPoints.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }

        final State current = state.get();
        if (current.health != HealthStatus.UP) {
            return failedStage(new IllegalStateException(
                    "MongoDbTimeseriesAdapter is not initialised."));
        }

        // Group by collection (i.e. by Thing namespace) and issue one insertMany per collection.
        // For the MVP we expect callers to batch by Thing already; the loop preserves correctness
        // for mixed-namespace batches by walking once and grouping inline.
        final boolean tiered = current.config.getRetentionTiers().isEnabled();
        final java.util.LinkedHashMap<String, List<Document>> grouped = new java.util.LinkedHashMap<>();
        final java.util.LinkedHashMap<String, ThingId> firstThingIdByCollection = new java.util.LinkedHashMap<>();
        final Map<String, Set<Duration>> retentionsByCollection = new HashMap<>();
        for (final TimeseriesDataPoint dp : dataPoints) {
            checkNotNull(dp, "dataPoint in batch");
            final String name = collectionNameFor(current.config, dp.getThingId());
            @Nullable final Duration retention = tiered
                    ? RetentionLabels.retentionOf(current.config, dp.getThingId().getNamespace(),
                            retentions.get(dp.getPath()))
                    : null;
            final Document document;
            try {
                document = TimeseriesBsonMapper.toDocument(dp, tiered ? RetentionLabels.label(retention) : null);
            } catch (final RuntimeException e) {
                return failedStage(e);
            }
            grouped.computeIfAbsent(name, k -> new ArrayList<>()).add(document);
            firstThingIdByCollection.putIfAbsent(name, dp.getThingId());
            if (retention != null) {
                retentionsByCollection.computeIfAbsent(name, k -> new HashSet<>()).add(retention);
            }
        }

        CompletionStage<Void> chain = CompletableFuture.completedFuture(null);
        for (final java.util.Map.Entry<String, List<Document>> entry : grouped.entrySet()) {
            final ThingId firstThingId = firstThingIdByCollection.get(entry.getKey());
            final List<Document> docs = entry.getValue();
            final Set<Duration> labelled = retentionsByCollection.getOrDefault(entry.getKey(), Set.of());
            chain = chain.thenCompose(ignored -> ensureCollection(current, firstThingId)
                    .thenCompose(coll -> {
                        ensureRetentionIndexes(current, coll, entry.getKey(), firstThingId.getNamespace(), labelled);
                        return asVoidStage(coll.insertMany(docs));
                    }));
        }
        return chain;
    }

    /**
     * Ensures the TTL index of every retention the collection would keep longer; until one exists, its points are kept
     * as long as the collection.
     */
    private CompletionStage<Void> ensureRetentionIndexes(final State current,
            final MongoCollection<Document> collection, final String name, final String namespace,
            final Set<Duration> retentions) {

        @Nullable final Duration collectionExpiry =
                RetentionLabels.collectionExpiry(current.config, namespace).orElse(null);
        return allOf(retentions.stream()
                .filter(retention -> RetentionLabels.needsIndex(collectionExpiry, retention))
                .map(retention -> ensureRetentionIndex(collection, name, retention)));
    }

    /**
     * Ensures the TTL index of every label already stored in the collection that {@code collectionExpiry} would keep
     * longer, e.g. a label equal to the previous expiry, which needed no index of its own.
     */
    private CompletionStage<Void> ensureStoredLabelIndexes(final MongoCollection<Document> collection,
            final String name, @Nullable final Duration collectionExpiry) {

        final String retentionField = META_FIELD + "." + TimeseriesBsonMapper.META_RETENTION;
        return collectAll(collection.aggregate(List.of(Aggregates.group("$" + retentionField))))
                .thenCompose(groups -> allOf(groups.stream()
                        .map(group -> group.get("_id"))
                        .filter(String.class::isInstance)
                        .flatMap(label -> RetentionLabels.retentionOfLabel((String) label).stream())
                        .filter(retention -> RetentionLabels.needsIndex(collectionExpiry, retention))
                        .map(retention -> ensureRetentionIndex(collection, name, retention))));
    }

    /** Every retention a point of the namespace can be labelled with. */
    private static Set<Duration> tierRetentions(final MongoDbTimeseriesAdapterConfig config, final String namespace) {
        final Set<Duration> retentions = new HashSet<>(config.getRetentionTiers().getTiers());
        retentions.add(config.getRetentionTiers().getMaxPropertyRetention());
        config.getRetention(namespace).ifPresent(retentions::add);
        return retentions;
    }

    private static CompletionStage<Void> allOf(final Stream<CompletionStage<Void>> stages) {
        return CompletableFuture.allOf(stages.map(CompletionStage::toCompletableFuture)
                .toArray(CompletableFuture[]::new));
    }

    /**
     * Creates the partial TTL index expiring the points labelled with {@code retention}, at most once per JVM; a
     * failure is retried by a write after {@link #RETENTION_RETRY_DELAY}, and until then the adapter reports
     * {@link HealthStatus#DEGRADED}.
     */
    private CompletionStage<Void> ensureRetentionIndex(final MongoCollection<Document> collection,
            final String name, final Duration retention) {

        final String label = RetentionLabels.label(retention);
        final String key = name + "|" + label;
        return cachedWithRetry(ensuredRetentionIndexes, key, () -> {
            final IndexOptions options = new IndexOptions()
                    .name("ditto_retention_" + label)
                    .expireAfter(retention.toSeconds(), TimeUnit.SECONDS)
                    .partialFilterExpression(
                            Filters.eq(META_FIELD + "." + TimeseriesBsonMapper.META_RETENTION, label));
            LOGGER.info("Ensuring the TTL index expiring points with retention <{}> in timeseries collection <{}>.",
                    label, name);
            return asVoidStage(collection.createIndex(Indexes.ascending(TIME_FIELD), options))
                    .whenComplete((ignored, throwable) -> {
                        if (throwable == null) {
                            failedRetentionIndexes.remove(key);
                        } else {
                            failedRetentionIndexes.add(key);
                            LOGGER.warn("Failed to create the TTL index for retention <{}> in timeseries collection " +
                                            "<{}>, retrying in <{}>; until then its points are kept as long as the " +
                                            "collection. Cause: {}", label, name, retentionRetryDelay,
                                    unwrapCompletion(throwable).getMessage());
                        }
                    });
        });
    }

    /**
     * Creates the index on Thing, path and time, in the background of the write that triggers it; an index on the same
     * keys under another name counts as created. A failure is retried after {@link #RETENTION_RETRY_DELAY}.
     */
    private CompletionStage<Void> ensureSeriesIndex(final MongoCollection<Document> collection,
            final String name) {

        final IndexOptions options = new IndexOptions().name(SERIES_INDEX_NAME);
        return asVoidStage(collection.createIndex(Indexes.ascending(
                        META_FIELD + "." + TimeseriesBsonMapper.META_THING_ID,
                        META_FIELD + "." + TimeseriesBsonMapper.META_PATH,
                        TIME_FIELD), options))
                .handle((ignored, throwable) -> {
                    if (throwable == null) {
                        return CompletableFuture.<Void>completedFuture(null);
                    }
                    final Throwable cause = unwrapCompletion(throwable);
                    if (cause instanceof com.mongodb.MongoCommandException mce &&
                            mce.getErrorCode() == INDEX_OPTIONS_CONFLICT) {
                        return CompletableFuture.<Void>completedFuture(null);
                    }
                    LOGGER.warn("Failed to create the index <{}> in timeseries collection <{}>, retrying in <{}>; " +
                                    "until then reads of one thing look at the points of all things in their time " +
                                    "range. Cause: {}", SERIES_INDEX_NAME, name, retentionRetryDelay,
                            cause.getMessage());
                    return CompletableFuture.<Void>failedFuture(cause);
                })
                .thenCompose(stage -> stage);
    }

    private CompletionStage<Void> cachedWithRetry(final ConcurrentHashMap<String, CompletionStage<Void>> cache,
            final String key, final Supplier<CompletionStage<Void>> action) {

        return cache.computeIfAbsent(key, k -> {
            CompletionStage<Void> started;
            try {
                started = action.get();
            } catch (final RuntimeException e) {
                started = CompletableFuture.failedFuture(e);
            }
            final CompletionStage<Void> stage = started;
            stage.whenComplete((ignored, throwable) -> {
                if (throwable != null) {
                    CompletableFuture.delayedExecutor(retentionRetryDelay.toMillis(), TimeUnit.MILLISECONDS)
                            .execute(() -> cache.remove(k, stage));
                }
            });
            return stage;
        });
    }

    private static Throwable unwrapCompletion(final Throwable throwable) {
        return throwable instanceof CompletionException && throwable.getCause() != null
                ? throwable.getCause()
                : throwable;
    }

    @Override
    public CompletionStage<List<TimeseriesQueryResult>> query(final TimeseriesQuery query) {
        checkNotNull(query, "query");
        final State current = state.get();
        if (current.health != HealthStatus.UP) {
            return failedStage(new IllegalStateException(
                    "MongoDbTimeseriesAdapter is not initialised."));
        }

        final List<JsonPointer> paths = query.getPaths();
        if (paths.isEmpty()) {
            return CompletableFuture.completedFuture(Collections.emptyList());
        }

        // One query per path, run concurrently and collected in request order; each is bounded
        // independently by max-query-result-size.
        final List<CompletionStage<TimeseriesQueryResult>> perPath = new ArrayList<>(paths.size());
        for (final JsonPointer path : paths) {
            perPath.add(queryOnePath(current, query, path));
        }
        return collectInOrder(perPath);
    }

    @Override
    public CompletionStage<List<AggregatedTimeseriesResult>> queryCrossThing(
            final CrossThingTimeseriesQuery query,
            final Map<JsonPointer, Collection<ThingId>> permittedThingsPerPath) {

        checkNotNull(query, "query");
        // Required, never a sentinel for "unrestricted" — an absent allow-list would mean an
        // unfiltered namespace scan, the one failure mode this parameter exists to prevent.
        checkNotNull(permittedThingsPerPath, "permittedThingsPerPath");
        final State current = state.get();
        if (current.health != HealthStatus.UP) {
            return failedStage(new IllegalStateException(
                    "MongoDbTimeseriesAdapter is not initialised."));
        }
        // No path with any permitted Thing means the caller established that nothing is readable.
        // Treating that as "no filter" would leak the whole namespace, so short-circuit explicitly
        // rather than letting an empty match fall through to the pipeline.
        if (readablePaths(query, permittedThingsPerPath).isEmpty()) {
            return CompletableFuture.completedFuture(Collections.emptyList());
        }

        final int maxGroups = query.getMaxGroups().orElse(DEFAULT_CROSS_THING_MAX_GROUPS);
        final List<Bson> pipeline = crossThingPipeline(query, permittedThingsPerPath, maxGroups);
        final MongoCollection<Document> collection = current.database.getCollection(
                collectionNameForNamespace(current.config, query.getNamespace()), Document.class);

        // The request-shape line is logged by the calling actor, which has the correlation id in
        // scope; what only this layer knows is how long the backend actually took, so that is what
        // is reported here (same shape as the single-Thing "query cost" line).
        final long startNanos = System.nanoTime();
        return collectAll(collection.aggregate(pipeline)
                        .allowDiskUse(true)
                        .maxTime(current.config.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS))
                // Series assembly + gap fill is CPU work; keep it off the reactive driver thread.
                .thenApplyAsync(seriesDocs -> {
                    LOGGER.debug("Cross-Thing query cost: namespace=<{}> paths={} step=<{}> agg=<{}> " +
                                    "groupBy={} tagFilters={} access=<{}> series=<{}> elapsedMs=<{}>",
                            query.getNamespace(), query.getPaths(), query.getStep(),
                            query.getAggregation().getName(), query.getGroupBy(),
                            query.getFilter().orElse("-"),
                            describePerPathAccess(query, permittedThingsPerPath),
                            seriesDocs.size(), (System.nanoTime() - startNanos) / 1_000_000L);
                    return buildCrossThingResults(query, seriesDocs, maxGroups,
                            current.config.getMaxQueryResultSize());
                });
    }

    @Override
    public CompletionStage<Map<JsonPointer, List<ThingId>>> discoverContributors(
            final CrossThingTimeseriesQuery query, final int limit) {

        checkNotNull(query, "query");
        final State current = state.get();
        if (current.health != HealthStatus.UP) {
            return failedStage(new IllegalStateException(
                    "MongoDbTimeseriesAdapter is not initialised."));
        }

        // Same filter as the aggregation but namespace-wide: this call runs BEFORE authorization and
        // its whole purpose is to discover what the decision has to be taken about.
        final List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(discoveryFilter(query)));
        // Group by (path, thingId) so the caller learns which combinations actually carry data, and
        // can therefore report exactly which were withheld rather than counting a Thing against a
        // path it would have contributed nothing to.
        pipeline.add(Aggregates.group(new Document(GROUP_FIELD_PATH,
                        "$" + TimeseriesBsonMapper.FIELD_META + "." + TimeseriesBsonMapper.META_PATH)
                .append(GROUP_FIELD_THING_ID,
                        "$" + TimeseriesBsonMapper.FIELD_META + "." + TimeseriesBsonMapper.META_THING_ID)));
        // Thing-major, NOT path-major. The bound below is on rows, but the contract is on distinct
        // Things; sorting by path first would let the row limit cut off entire paths, hiding Things
        // that only carry data on a later one.
        pipeline.add(Aggregates.sort(Sorts.ascending(
                "_id." + GROUP_FIELD_THING_ID, "_id." + GROUP_FIELD_PATH)));
        // Bound server-side, or a large namespace exhausts heap before the ceiling is checked.
        // Rows are Thing-major and a Thing yields at most one row per path, so (limit + 1) * paths
        // rows contain limit + 1 distinct Things if they exist.
        final long rowBound = ((long) limit + 1) * Math.max(1, query.getPaths().size());
        pipeline.add(Aggregates.limit((int) Math.min(Integer.MAX_VALUE, rowBound)));

        final MongoCollection<Document> collection = current.database.getCollection(
                collectionNameForNamespace(current.config, query.getNamespace()), Document.class);

        final long startNanos = System.nanoTime();
        return collectAll(collection.aggregate(pipeline)
                        .allowDiskUse(true)
                        .maxTime(current.config.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS))
                .thenApply(docs -> {
                    final Map<JsonPointer, List<ThingId>> perPath = new LinkedHashMap<>();
                    final java.util.Set<ThingId> distinct = new java.util.LinkedHashSet<>();
                    for (final Document doc : docs) {
                        final Document id = doc.get("_id", Document.class);
                        final Object rawPath = id == null ? null : id.get(GROUP_FIELD_PATH);
                        final Object rawThing = id == null ? null : id.get(GROUP_FIELD_THING_ID);
                        if (rawPath == null || rawThing == null) {
                            continue;
                        }
                        final ThingId thingId = ThingId.of(String.valueOf(rawThing));
                        // Bound on DISTINCT Things, not on rows: one Thing spanning five paths is one
                        // Thing to authorize. Allow limit + 1 through so the caller can tell "at the
                        // ceiling" from "over it". The pipeline's $limit above bounds the rows that
                        // reach this loop; this bounds the Things that reach the allow-list.
                        if (!distinct.contains(thingId) && distinct.size() > limit) {
                            continue;
                        }
                        distinct.add(thingId);
                        perPath.computeIfAbsent(JsonPointer.of(String.valueOf(rawPath)),
                                k -> new ArrayList<>()).add(thingId);
                    }
                    LOGGER.debug("Cross-Thing discovery cost: namespace=<{}> paths={} " +
                                    "distinctThings=<{}> combinations=<{}> elapsedMs=<{}>",
                            query.getNamespace(), query.getPaths(), distinct.size(), docs.size(),
                            (System.nanoTime() - startNanos) / 1_000_000L);
                    return perPath;
                });
    }

    /**
     * Builds the two-stage aggregation: bucket-and-aggregate per {@code (group, bucket)}, then fold
     * each group's buckets into one document per series. Doing the fold in MongoDB means the driver
     * returns one document per series rather than one per bucket, and lets the {@code $limit} below
     * detect a group-cap overflow without materialising the overflowing series.
     */
    // Package-private so the pipeline shape can be asserted without a live MongoDB.
    static List<Bson> crossThingPipeline(final CrossThingTimeseriesQuery query,
            final Map<JsonPointer, Collection<ThingId>> permittedThingsPerPath,
            final int maxGroups) {

        final Document bucketKey = new Document(GROUP_FIELD_BUCKET,
                dateTruncSpec(query.getStep(), query.getTimezone().map(Object::toString).orElse(null)));
        // Results are always reported per path, so the path is part of the series key regardless of
        // whether the caller declared `groupBy=path` explicitly.
        bucketKey.append(GROUP_FIELD_PATH, "$" + TimeseriesBsonMapper.FIELD_META + "." +
                TimeseriesBsonMapper.META_PATH);
        for (final GroupBy dimension : query.getGroupBy()) {
            if (dimension.getKind() != GroupBy.Kind.PATH) {
                bucketKey.append(groupFieldFor(dimension), groupExpressionFor(dimension));
            }
        }

        final List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(crossThingFilter(query, permittedThingsPerPath)));
        // Pre-sort so $first/$last reflect chronological order rather than storage order.
        pipeline.add(Aggregates.sort(Sorts.ascending(TimeseriesBsonMapper.FIELD_TIMESTAMP)));
        pipeline.add(Aggregates.group(bucketKey,
                accumulatorFor(query.getAggregation(), "v", "$" + TimeseriesBsonMapper.FIELD_VALUE),
                Accumulators.first("unit", "$" + TimeseriesBsonMapper.FIELD_META + "." +
                        TimeseriesBsonMapper.META_UNIT)));
        // Ascending buckets before the fold so each series' pushed points come out chronological.
        pipeline.add(Aggregates.sort(Sorts.ascending("_id." + GROUP_FIELD_BUCKET)));

        // Fold: series key = the bucket key minus the bucket itself.
        final Document seriesKey = new Document(GROUP_FIELD_PATH, "$_id." + GROUP_FIELD_PATH);
        for (final GroupBy dimension : query.getGroupBy()) {
            if (dimension.getKind() != GroupBy.Kind.PATH) {
                final String field = groupFieldFor(dimension);
                seriesKey.append(field, "$_id." + field);
            }
        }
        pipeline.add(Aggregates.group(seriesKey,
                Accumulators.push("points", new Document("t", "$_id." + GROUP_FIELD_BUCKET)
                        .append("v", "$v")),
                Accumulators.first("unit", "$unit")));
        pipeline.add(Aggregates.sort(Sorts.ascending("_id")));
        // +1 so an overflow is detectable and can be reported instead of silently truncated.
        pipeline.add(Aggregates.limit(maxGroups + 1));
        return pipeline;
    }

    /**
     * The discovery-phase filter: time range, requested paths, tag predicate — but <b>no</b> Thing
     * restriction, because this runs before authorization and its whole purpose is to find out which
     * Things a decision has to be taken about.
     * <p>
     * A separate method rather than a {@code null} allow-list. "Pre-authorization discovery" and
     * "authorized query" are different operations, and expressing the difference as a nullable
     * parameter made an unfiltered namespace scan reachable from the query path by passing
     * {@code null} — which is exactly the bypass {@link #queryCrossThing} must not have.
     */
    private static Bson discoveryFilter(final CrossThingTimeseriesQuery query) {
        return crossThingFilter(query, allPathsUnrestricted(query));
    }

    /** Every requested path, no Thing restriction. Only for {@link #discoveryFilter}. */
    private static Bson allPathsUnrestricted(final CrossThingTimeseriesQuery query) {
        return Filters.in(TimeseriesBsonMapper.FIELD_META + "." + TimeseriesBsonMapper.META_PATH,
                query.getPaths().stream().map(JsonPointer::toString).collect(Collectors.toList()));
    }

    private static Bson crossThingFilter(final CrossThingTimeseriesQuery query,
            final Map<JsonPointer, Collection<ThingId>> permittedThingsPerPath) {

        return crossThingFilter(query, pathAccessFilter(query, permittedThingsPerPath));
    }

    private static Bson crossThingFilter(final CrossThingTimeseriesQuery query,
            final Bson pathAccessFilter) {

        final List<Bson> filters = new ArrayList<>();
        filters.add(Filters.gte(TimeseriesBsonMapper.FIELD_TIMESTAMP, query.getFrom()));
        filters.add(Filters.lt(TimeseriesBsonMapper.FIELD_TIMESTAMP, query.getTo()));
        filters.add(pathAccessFilter);
        // Tag predicates live in the Time Series collection's metaField, so they are index-supported.
        // The filter is RQL — Ditto's query language — translated to a filter over meta.tags only, so
        // it cannot reach meta.thingId / meta.path and sidestep the per-path allow-list above.
        query.getFilter().ifPresent(rql -> filters.add(TimeseriesRqlTranslator.translate(rql)));
        filters.add(numericValueFilter());
        return Filters.and(filters);
    }

    /**
     * Restricts the scan to the {@code (path, Thing)} combinations the caller may read.
     * <p>
     * Permission is path-granular, so this is an {@code $or} of one clause per readable path rather
     * than a single Thing-level {@code $in}: a Thing withheld from one property must still contribute
     * to another it is entitled to. Both {@code meta.path} and {@code meta.thingId} live in the Time
     * Series {@code metaField}, so every clause stays index-supported.
     */
    private static Bson pathAccessFilter(final CrossThingTimeseriesQuery query,
            final Map<JsonPointer, Collection<ThingId>> permittedThingsPerPath) {

        final String metaPath = TimeseriesBsonMapper.FIELD_META + "." + TimeseriesBsonMapper.META_PATH;
        final String metaThing = TimeseriesBsonMapper.FIELD_META + "." + TimeseriesBsonMapper.META_THING_ID;

        final List<Bson> perPath = new ArrayList<>();
        for (final JsonPointer path : readablePaths(query, permittedThingsPerPath)) {
            // getOrDefault, never get(): an absent entry means "nothing permitted", never
            // "unrestricted". Reading it the other way round would be a data leak.
            final Collection<ThingId> permitted =
                    permittedThingsPerPath.getOrDefault(path, Collections.emptyList());
            perPath.add(Filters.and(
                    Filters.eq(metaPath, path.toString()),
                    Filters.in(metaThing, permitted.stream()
                            .map(ThingId::toString)
                            .collect(Collectors.toList()))));
        }
        // Callers short-circuit before reaching here when nothing is readable; this stays defensive so
        // an empty $or can never degenerate into "match everything".
        return perPath.isEmpty() ? Filters.expr(new Document("$eq", Arrays.asList(1, 0)))
                : Filters.or(perPath);
    }

    /** The requested paths that have at least one permitted Thing, in request order. */
    private static List<JsonPointer> readablePaths(final CrossThingTimeseriesQuery query,
            final Map<JsonPointer, Collection<ThingId>> permittedThingsPerPath) {

        final List<JsonPointer> readable = new ArrayList<>();
        for (final JsonPointer path : query.getPaths()) {
            final Collection<ThingId> permitted = permittedThingsPerPath.get(path);
            if (permitted != null && !permitted.isEmpty()) {
                readable.add(path);
            }
        }
        return readable;
    }

    /** Compact per-path access summary for the cost log, e.g. {@code flowTemperature=4,return=3}. */
    private static String describePerPathAccess(final CrossThingTimeseriesQuery query,
            final Map<JsonPointer, Collection<ThingId>> permittedThingsPerPath) {

        final List<String> parts = new ArrayList<>();
        for (final JsonPointer path : query.getPaths()) {
            parts.add(path + "=" +
                    permittedThingsPerPath.getOrDefault(path, Collections.emptyList()).size());
        }
        return String.join(",", parts);
    }


    /** Mongo-safe field name for a grouping dimension inside the {@code _id} sub-document. */
    private static String groupFieldFor(final GroupBy dimension) {
        if (dimension.getKind() == GroupBy.Kind.THING_ID) {
            return GROUP_FIELD_THING_ID;
        }
        // A tag key may contain dots (they are legal Ditto pointers) which are not legal as a
        // Mongo _id sub-field name, so index tag dimensions positionally and map back afterwards.
        return GROUP_FIELD_TAG_PREFIX + dimension.getTagKey().orElseThrow().replace('.', '_')
                .replace('$', '_');
    }

    private static String groupExpressionFor(final GroupBy dimension) {
        if (dimension.getKind() == GroupBy.Kind.THING_ID) {
            return "$" + TimeseriesBsonMapper.FIELD_META + "." + TimeseriesBsonMapper.META_THING_ID;
        }
        // A tag key is a Thing path (e.g. "attributes/floor"): it contains '/' and never '.', so it
        // cannot be misread as a nested field reference. Tolerate a leading slash for symmetry with
        // the RQL filter, which accepts both "/attributes/floor" and "attributes/floor".
        final String tagKey = dimension.getTagKey().orElseThrow();
        final String normalised = tagKey.startsWith("/") ? tagKey.substring(1) : tagKey;
        return "$" + TimeseriesBsonMapper.FIELD_META + "." + TimeseriesBsonMapper.META_TAGS + "." +
                normalised;
    }


    /**
     * Turns the folded series documents into {@link AggregatedTimeseriesResult}s, applying gap fill
     * per series in the shared compute kernel so a cross-Thing result fills identically to a
     * single-Thing one.
     */
    // Package-private so the fold, group cap and gap fill can be unit-tested without a live MongoDB
    // (mirrors buildAggregatedResult above).
    static List<AggregatedTimeseriesResult> buildCrossThingResults(
            final CrossThingTimeseriesQuery query,
            final List<Document> seriesDocs,
            final int maxGroups,
            final int maxPoints) {

        if (seriesDocs.size() > maxGroups) {
            // Fail loudly. Silently returning the first N series would look like a complete answer
            // and quietly misreport any aggregate the caller computes on top of it.
            throw TimeseriesQueryInvalidException.newBuilder("The query matches more than " +
                            maxGroups + " distinct groups. Narrow it with 'filter', fewer " +
                            "'groupBy' dimensions or a smaller namespace, or raise 'maxGroups' " +
                            "(ceiling " + MAX_GROUPS_CEILING + ").")
                    .build();
        }

        final ZoneId zone = query.getTimezone().orElse(null);
        final FillStrategy fill = query.getFillStrategy().orElse(null);
        final List<AggregatedTimeseriesResult> results = new ArrayList<>(seriesDocs.size());

        for (final Document seriesDoc : seriesDocs) {
            final Document id = seriesDoc.get("_id", Document.class);
            final JsonPointer path = JsonPointer.of(id.getString(GROUP_FIELD_PATH));

            final LinkedHashMap<Instant, JsonValue> byBucket = new LinkedHashMap<>();
            final List<Document> points = seriesDoc.getList("points", Document.class,
                    Collections.emptyList());
            // The pipeline sorts buckets before pushing, but $group output order is not contractual,
            // so sort defensively here — the fill grid depends on ascending order being real.
            final List<Document> sorted = new ArrayList<>(points);
            sorted.sort(Comparator.comparing(doc -> toInstant(doc.get("t"))));
            for (final Document point : sorted) {
                byBucket.put(toInstant(point.get("t")), toJsonValue(point.get("v")));
            }

            if (fill != null) {
                // Same ceiling the single-Thing path applies: fill materialises the entire interior
                // grid in memory, so a tiny step over a broad span would otherwise exhaust the heap —
                // and here it would do so once per series, up to maxGroups times.
                ensureFillGridWithinCeiling(byBucket, query.getStep(), maxPoints, path);
            }
            final List<TimeseriesDataValue> data =
                    TimeseriesComputeKernel.fillBuckets(byBucket, query.getStep(), fill, zone);
            final TimeseriesResultMeta meta = TimeseriesResultMeta.of(data.size(),
                    seriesDoc.getString("unit"), inferAggregatedDataType(data));
            results.add(AggregatedTimeseriesResult.of(
                    groupIdentityFrom(query, id), path, meta, data));
        }
        return results;
    }

    /**
     * Reconstructs the caller-facing group identity from the Mongo {@code _id}: keys are the original
     * {@link GroupBy#getGroupKey()} values, not the sanitised Mongo field names.
     */
    private static Map<String, JsonValue> groupIdentityFrom(final CrossThingTimeseriesQuery query,
            final Document id) {

        final Map<String, JsonValue> group = new LinkedHashMap<>();
        for (final GroupBy dimension : query.getGroupBy()) {
            if (dimension.getKind() == GroupBy.Kind.PATH) {
                group.put(dimension.getGroupKey(), JsonValue.of(id.getString(GROUP_FIELD_PATH)));
            } else {
                // A point that carries no such tag groups under JSON null, so every series has the same keys.
                group.put(dimension.getGroupKey(),
                        TimeseriesBsonMapper.bsonValueToJsonValue(id.get(groupFieldFor(dimension))));
            }
        }
        return group;
    }

    private static Instant toInstant(@Nullable final Object raw) {
        if (raw instanceof Instant instant) {
            return instant;
        }
        if (raw instanceof java.util.Date date) {
            return date.toInstant();
        }
        throw new IllegalStateException("Unexpected bucket timestamp type: " + raw);
    }

    private static JsonValue toJsonValue(@Nullable final Object raw) {
        if (raw == null) {
            return JsonValue.nullLiteral();
        }
        if (raw instanceof Integer i) {
            return JsonValue.of(i);
        }
        if (raw instanceof Long l) {
            return JsonValue.of(l);
        }
        if (raw instanceof Number n) {
            return JsonValue.of(n.doubleValue());
        }
        return JsonValue.of(String.valueOf(raw));
    }

    @Override
    public CompletionStage<List<TimeseriesDataValue>> scan(final ThingId thingId,
            final JsonPointer path, final Instant from, final Instant to, final int limit) {

        checkNotNull(thingId, "thingId");
        checkNotNull(path, "path");
        checkNotNull(from, "from");
        checkNotNull(to, "to");
        final State current = state.get();
        if (current.health != HealthStatus.UP) {
            return failedStage(new IllegalStateException(
                    "MongoDbTimeseriesAdapter is not initialised."));
        }

        // Same heap-guard semantics as the raw read path: cap at the smaller of the caller's limit
        // and the configured ceiling; a non-positive limit means "the ceiling". getCollection (not
        // ensureCollection) so a scan never provisions a collection — a find on a missing collection
        // yields an empty cursor, which is the desired "no data yet".
        final int maxPoints = current.config.getMaxQueryResultSize();
        final int effectiveLimit = (limit <= 0) ? maxPoints : Math.min(limit, maxPoints);
        final Bson filter = rangeFilter(thingId, path, from, to);
        final FindPublisher<Document> find = getCollection(current, thingId).find(filter)
                .sort(Sorts.ascending(TimeseriesBsonMapper.FIELD_TIMESTAMP))
                .maxTime(current.config.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .limit(effectiveLimit);
        return collectAll(find).thenApply(docs -> {
            final List<TimeseriesDataValue> out = new ArrayList<>(docs.size());
            for (final Document doc : docs) {
                out.add(TimeseriesBsonMapper.toDataValue(doc));
            }
            return Collections.unmodifiableList(out);
        });
    }

    /**
     * One aggregation for all ranges: a {@code $match} on any of them, grouped by the index of the range each point
     * falls into, so a range full of points still yields one document.
     */
    @Override
    public CompletionStage<Set<SeriesRange>> occupiedRanges(final ThingId thingId,
            final Collection<SeriesRange> ranges) {

        checkNotNull(thingId, "thingId");
        checkNotNull(ranges, "ranges");
        if (ranges.isEmpty()) {
            return CompletableFuture.completedFuture(Set.of());
        }
        final State current = state.get();
        if (current.health != HealthStatus.UP) {
            return failedStage(new IllegalStateException("MongoDbTimeseriesAdapter is not initialised."));
        }
        final List<SeriesRange> distinct = List.copyOf(new LinkedHashSet<>(ranges));
        final String pathField = "meta." + TimeseriesBsonMapper.META_PATH;
        final String timeField = TimeseriesBsonMapper.FIELD_TIMESTAMP;
        final List<Bson> matches = new ArrayList<>(distinct.size());
        final List<Document> branches = new ArrayList<>(distinct.size());
        for (int i = 0; i < distinct.size(); i++) {
            final SeriesRange range = distinct.get(i);
            final String path = range.path().toString();
            final Date from = Date.from(range.from());
            final Date to = Date.from(range.to());
            matches.add(Filters.and(Filters.eq(pathField, path), Filters.gte(timeField, from),
                    Filters.lt(timeField, to)));
            branches.add(new Document("case", new Document("$and", List.of(
                    new Document("$eq", List.of("$" + pathField, path)),
                    new Document("$gte", List.of("$" + timeField, from)),
                    new Document("$lt", List.of("$" + timeField, to)))))
                    .append("then", i));
        }
        final List<Bson> pipeline = List.of(
                Aggregates.match(Filters.and(
                        Filters.eq("meta." + TimeseriesBsonMapper.META_THING_ID, thingId.toString()),
                        Filters.or(matches))),
                new Document("$group", new Document("_id",
                        new Document("$switch", new Document("branches", branches).append("default", -1)))));
        return collectAll(getCollection(current, thingId).aggregate(pipeline)
                .maxTime(current.config.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS))
                .thenApply(docs -> {
                    final Set<SeriesRange> occupied = new HashSet<>();
                    for (final Document doc : docs) {
                        if (doc.get("_id") instanceof Integer index && index >= 0 && index < distinct.size()) {
                            occupied.add(distinct.get(index));
                        }
                    }
                    return Collections.unmodifiableSet(occupied);
                });
    }

    private static Bson pathFilter(final ThingId thingId, final JsonPointer path,
            final TimeseriesQuery query) {
        final Bson range = rangeFilter(thingId, path, query.getFrom(), query.getTo());
        final Map<String, JsonValue> tagFilters = query.getTagFilters();
        if (tagFilters.isEmpty()) {
            return range;
        }
        // AND each tag filter as a match on the stored meta.tags sub-field. meta.tags is part of the
        // Time Series collection's metaField, so these predicates are index-supported.
        final List<Bson> filters = new ArrayList<>(tagFilters.size() + 1);
        filters.add(range);
        tagFilters.forEach((key, value) -> filters.add(tagFilter(key, value)));
        return Filters.and(filters);
    }

    /**
     * A number or boolean also matches the same value stored as a string: constant tags are always strings, and a
     * {@code thing-json} tag is a string when the Thing field holds one.
     */
    private static Bson tagFilter(final String key, final JsonValue value) {
        final String field = "meta." + TimeseriesBsonMapper.META_TAGS + "." + key;
        final Object typed = TimeseriesBsonMapper.convertScalarValue(value);
        if (value.isString()) {
            return Filters.eq(field, typed);
        }
        return Filters.in(field, typed, value.toString());
    }

    private static Bson rangeFilter(final ThingId thingId, final JsonPointer path,
            final Instant from, final Instant to) {
        return Filters.and(
                Filters.eq("meta." + TimeseriesBsonMapper.META_THING_ID, thingId.toString()),
                Filters.eq("meta." + TimeseriesBsonMapper.META_PATH, path.toString()),
                Filters.gte(TimeseriesBsonMapper.FIELD_TIMESTAMP, Date.from(from)),
                Filters.lt(TimeseriesBsonMapper.FIELD_TIMESTAMP, Date.from(to)));
    }

    private CompletionStage<TimeseriesQueryResult> queryOnePath(final State current,
            final TimeseriesQuery query,
            final JsonPointer path) {

        final long startNanos = System.nanoTime();
        return runQueryStrategy(current, query, path)
                .whenComplete((result, error) -> logQueryCost(query, path, result, error, startNanos));
    }

    /**
     * Picks and runs the read strategy for a single path: a raw {@code find()} when no
     * step/aggregation is set, the {@code $dateTrunc}/{@code $group} downsampling pipeline for a
     * bucketed aggregation, or a point-derived window aggregation
     * ({@code derivative}/{@code rate}/{@code integral}/{@code percentile}).
     */
    private CompletionStage<TimeseriesQueryResult> runQueryStrategy(final State current,
            final TimeseriesQuery query,
            final JsonPointer path) {

        final Optional<Duration> stepOpt = query.getStep();
        final Optional<Aggregation> aggOpt = query.getAggregation();
        if (aggOpt.isPresent()) {
            final Aggregation agg = aggOpt.get();
            // group-aggregation-requires-step is enforced at the model layer (TimeseriesQuery.of);
            // by the time a command reaches here the invariant holds, so stepOpt is present.
            if (agg.requiresStep() && stepOpt.isPresent()) {
                return aggregateOnePath(current, query, path, stepOpt.get(), agg);
            }
            // derivative / rate / integral / percentile — computed from fetched points.
            return aggregateAdvancedOnePath(current, query, path, agg);
        }
        return queryOnePathRaw(current, query, path);
    }

    /**
     * Emits a per-path query-cost line at DEBUG: the read strategy, query shape (range, step,
     * aggregation, fill), the result size and the wall-clock latency. This is the evidence base for
     * spotting expensive reads (broad ranges, tiny steps, heavy window aggregations) without
     * guessing, and it feeds the push-down/planner decisions of later phases. It is gated on DEBUG
     * so it adds no overhead in production unless explicitly enabled; the scan <em>volume</em> of
     * the memory-bound window aggregations is logged separately in {@link #fetchRawTimedValues}.
     */
    private static void logQueryCost(final TimeseriesQuery query, final JsonPointer path,
            @Nullable final TimeseriesQueryResult result, @Nullable final Throwable error,
            final long startNanos) {

        if (!LOGGER.isDebugEnabled()) {
            return;
        }
        final long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        final long rangeSeconds = Duration.between(query.getFrom(), query.getTo()).getSeconds();
        final String strategy = query.getAggregation()
                .map(agg -> agg.requiresStep() && query.getStep().isPresent()
                        ? "group-agg" : "advanced-agg")
                .orElse("raw");
        final String agg = query.getAggregation().map(Aggregation::getName).orElse("none");
        final String step = query.getStep().map(Duration::toString).orElse("none");
        final String fill = query.getFillStrategy().map(FillStrategy::getName).orElse("none");
        if (error != null) {
            LOGGER.debug("Timeseries query cost: thing=<{}> path=<{}> strategy=<{}> agg=<{}> " +
                            "step=<{}> fill=<{}> rangeSeconds=<{}> elapsedMs=<{}> outcome=<error:{}>",
                    query.getThingId(), path, strategy, agg, step, fill, rangeSeconds, elapsedMs,
                    error.getClass().getSimpleName());
        } else {
            final long resultPoints = result != null ? result.getMeta().getCount() : 0L;
            LOGGER.debug("Timeseries query cost: thing=<{}> path=<{}> strategy=<{}> agg=<{}> " +
                            "step=<{}> fill=<{}> rangeSeconds=<{}> resultPoints=<{}> elapsedMs=<{}> " +
                            "outcome=<ok>",
                    query.getThingId(), path, strategy, agg, step, fill, rangeSeconds, resultPoints,
                    elapsedMs);
        }
    }

    private CompletionStage<TimeseriesQueryResult> queryOnePathRaw(final State current,
            final TimeseriesQuery query,
            final JsonPointer path) {

        final ThingId thingId = query.getThingId();
        final boolean descending = query.getOrder().orElse(SortOrder.ASC) == SortOrder.DESC;

        // Cursor pagination is keyset-based: when a cursor is present, restrict to points that sort
        // strictly after it under the query's order. The model layer has already validated that a
        // cursor only reaches here for a single-path raw read, and rejects a malformed one; only a
        // tie-breaker that is no ObjectId is rejected here, by keysetFilter.
        final Optional<TimeseriesCursor> cursorOpt = query.getCursor().map(TimeseriesCursor::decode);
        final Bson filter = cursorOpt
                .map(cursor -> Filters.and(pathFilter(thingId, path, query),
                        keysetFilter(cursor, descending)))
                .orElseGet(() -> pathFilter(thingId, path, query));
        final Optional<Integer> limitOpt = query.getLimit();

        // getCollection(), never ensureCollection(): a read of a never-written namespace must not
        // provision a collection. find() on a missing collection yields an empty cursor, which is
        // the semantics wanted here. Page size is the lesser of the caller's limit and the ceiling.
        final int maxPoints = current.config.getMaxQueryResultSize();
        final int pageSize = limitOpt.map(l -> Math.min(l, maxPoints)).orElse(maxPoints);
        final MongoCollection<Document> collection = getCollection(current, thingId);
        final FindPublisher<Document> findPublisher = collection.find(filter)
                // Deterministic total order (timestamp, revision, _id) so a keyset cursor resumes exactly
                // after the last returned point. Descending flips every key.
                .sort(orderSort(descending))
                .maxTime(current.config.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS)
                // Fetch one extra row to detect a further page (standard keyset technique); pageSize
                // is capped at maxPoints so pageSize + 1 stays within a safe int range.
                .limit(pageSize + 1);
        return collectAll(findPublisher)
                .thenApply(documents -> {
                    final boolean hasMore = documents.size() > pageSize;
                    final List<Document> page = hasMore ? documents.subList(0, pageSize) : documents;
                    // When the page is capped (by the caller's limit or the ceiling) and more data
                    // matches, emit a cursor so the truncation is explicit and resumable rather than
                    // a silent drop of the remaining points.
                    final String nextCursor = hasMore ? nextCursorFrom(page).encode() : null;
                    return buildResult(thingId, path, query, page, hasMore, nextCursor);
                });
    }

    /** The {@code (timestamp, revision, _id)} sort in the requested direction. */
    private static Bson orderSort(final boolean descending) {
        return descending
                ? Sorts.descending(TimeseriesBsonMapper.FIELD_TIMESTAMP, TimeseriesBsonMapper.FIELD_REVISION, ID_FIELD)
                : Sorts.ascending(TimeseriesBsonMapper.FIELD_TIMESTAMP, TimeseriesBsonMapper.FIELD_REVISION, ID_FIELD);
    }

    /**
     * A keyset predicate keeping only points that sort strictly after {@code cursor} under the
     * {@code (timestamp, revision, _id)} total order used by the raw read: greater-than for ascending
     * reads, less-than for descending ones. A cursor without an {@code _id} compares only timestamp and revision.
     */
    private static Bson keysetFilter(final TimeseriesCursor cursor, final boolean descending) {
        final Date timestamp = Date.from(cursor.getTimestamp());
        final BiFunction<String, Object, Bson> after = descending ? Filters::lt : Filters::gt;
        final Bson sameTimestamp = Filters.eq(TimeseriesBsonMapper.FIELD_TIMESTAMP, timestamp);
        final Bson laterRevision = after.apply(TimeseriesBsonMapper.FIELD_REVISION, cursor.getRevision());
        final Optional<ObjectId> id = cursor.getTieBreaker().map(MongoDbTimeseriesAdapter::toObjectId);
        final Bson sameTimestampAfter = id
                .map(objectId -> Filters.or(laterRevision, Filters.and(
                        Filters.eq(TimeseriesBsonMapper.FIELD_REVISION, cursor.getRevision()),
                        after.apply(ID_FIELD, objectId))))
                .orElse(laterRevision);
        return Filters.or(after.apply(TimeseriesBsonMapper.FIELD_TIMESTAMP, timestamp),
                Filters.and(sameTimestamp, sameTimestampAfter));
    }

    private static ObjectId toObjectId(final String tieBreaker) {
        if (!ObjectId.isValid(tieBreaker)) {
            throw TimeseriesQueryInvalidException.newBuilder(
                            "The <cursor> value is not a valid pagination cursor.")
                    .description("Pass back the opaque 'nextCursor' value from a previous response " +
                            "unchanged, or omit it to start from the beginning of the range.")
                    .build();
        }
        return new ObjectId(tieBreaker);
    }

    /** Builds the cursor pointing just past the last point of a (non-empty) page. */
    private static TimeseriesCursor nextCursorFrom(final List<Document> page) {
        final Document last = page.get(page.size() - 1);
        final Instant timestamp = ((Date) last.get(TimeseriesBsonMapper.FIELD_TIMESTAMP)).toInstant();
        final long revision = ((Number) last.get(TimeseriesBsonMapper.FIELD_REVISION)).longValue();
        final Object id = last.get(ID_FIELD);
        return TimeseriesCursor.of(timestamp, revision,
                id instanceof ObjectId objectId ? objectId.toHexString() : null);
    }

    /**
     * Downsamples one path into {@code step}-sized buckets using a {@code $dateTrunc} + {@code $group}
     * aggregation pipeline, then applies the requested {@link FillStrategy} to interior gaps.
     */
    private CompletionStage<TimeseriesQueryResult> aggregateOnePath(final State current,
            final TimeseriesQuery query,
            final JsonPointer path,
            final Duration step,
            final Aggregation agg) {

        final ThingId thingId = query.getThingId();
        final Bson filter = pathFilter(thingId, path, query);
        final Document dateTrunc =
                dateTruncSpec(step, query.getTimezone().map(Object::toString).orElse(null));
        final BsonField valueAccumulator =
                accumulatorFor(agg, "v", "$" + TimeseriesBsonMapper.FIELD_VALUE);
        final BsonField unitAccumulator =
                Accumulators.first("unit", "$meta." + TimeseriesBsonMapper.META_UNIT);

        final List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(filter));
        // Pre-sort so $first/$last reflect chronological order rather than storage order.
        pipeline.add(Aggregates.sort(Sorts.ascending(TimeseriesBsonMapper.FIELD_TIMESTAMP)));
        pipeline.add(Aggregates.group(dateTrunc, valueAccumulator, unitAccumulator));
        pipeline.add(Aggregates.sort(Sorts.ascending("_id")));

        final int maxPoints = current.config.getMaxQueryResultSize();
        final MongoCollection<Document> collection = getCollection(current, thingId);
        if (usesNativeFill(current, query)) {
            appendNativeFillStages(pipeline, step, query.getFillStrategy().orElseThrow(), maxPoints);
            return collectAll(collection.aggregate(pipeline)
                            .allowDiskUse(true)
                            .maxTime(current.config.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS))
                    .thenApplyAsync(buckets -> {
                        // A tiny step over a broad range densifies a huge grid server-side; bound the
                        // rows pulled into service heap (mirrors the raw/derivative scan ceiling).
                        if (buckets.size() > maxPoints) {
                            throw fillGridExceeded(maxPoints, path);
                        }
                        return buildNativelyFilledResult(thingId, path, query, buckets);
                    });
        }
        return collectAll(collection.aggregate(pipeline)
                        .allowDiskUse(true)
                        .maxTime(current.config.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS))
                // Bucket assembly + gap fill is CPU work — keep it off the reactive driver thread.
                .thenApplyAsync(buckets -> buildAggregatedResult(thingId, path, query, step, buckets, maxPoints));
    }

    /**
     * Whether gap-fill should be pushed to MongoDB ({@code $densify}+{@code $fill}) rather than the
     * kernel. Only {@code LINEAR} (&rarr; {@code $fill} method {@code linear}) and {@code PREVIOUS}
     * (&rarr; {@code locf}) map to native methods, and only when the capabilities declare the
     * strategy native. Timezone-aligned queries stay in the kernel because {@code $densify} steps by
     * a fixed duration with no timezone parameter, so a calendar (DST-aware) day grid could diverge;
     * the kernel's {@code nextBucket} handles that correctly. A genuinely-null aggregate value (e.g.
     * single-point {@code STDDEV}) is preserved as a gap via the {@code _wasNull} marker, so no
     * aggregation needs to be excluded.
     */
    private static boolean usesNativeFill(final State current, final TimeseriesQuery query) {

        final FillStrategy fill = query.getFillStrategy().orElse(null);
        return fill != null
                && query.getTimezone().isEmpty()
                && (fill == FillStrategy.LINEAR || fill == FillStrategy.PREVIOUS)
                && current.config.getCapabilities().canFillNatively(fill);
    }

    /**
     * Appends the native gap-fill stages: tag the real buckets with {@code _real}, {@code $densify}
     * the interior grid at {@code step} (bounds {@code "full"} = data min&ndash;max, so only interior
     * gaps are created — matching the kernel), mark rows that were null before filling
     * ({@code _wasNull}), then {@code $fill} the value. A trailing {@code $sort} makes the order
     * deterministic and {@code $limit} bounds the rows transferred to the service heap. Densified
     * rows lack {@code _real} (rendered as gaps); a real row with {@code _wasNull} is a genuine-null
     * bucket and is also a gap — see {@link #buildNativelyFilledResult}.
     */
    private static void appendNativeFillStages(final List<Bson> pipeline, final Duration step,
            final FillStrategy fill, final int maxPoints) {

        final TimeseriesComputeKernel.StepUnit stepUnit = TimeseriesComputeKernel.stepUnitFor(step);
        pipeline.add(new Document("$addFields", new Document("_real", true)));
        pipeline.add(new Document("$densify", new Document("field", "_id")
                .append("range", new Document("step", stepUnit.binSize())
                        .append("unit", stepUnit.unit())
                        .append("bounds", "full"))));
        if (fill == FillStrategy.LINEAR) {
            // $fill linear raises a TypeMismatch on a non-numeric value; coerce non-numeric (or
            // missing) to null so it is filled/treated as a gap — matching the kernel's linearFill,
            // which returns a null gap for non-numeric endpoints rather than erroring.
            pipeline.add(new Document("$addFields", new Document(TimeseriesBsonMapper.FIELD_VALUE,
                    new Document("$cond", Arrays.asList(
                            new Document("$isNumber", "$" + TimeseriesBsonMapper.FIELD_VALUE),
                            "$" + TimeseriesBsonMapper.FIELD_VALUE, null)))));
        }
        // Capture null-ness BEFORE $fill: densified rows and any genuine-null real bucket (e.g. a
        // single-point STDDEV or an all-null AVG). $fill would otherwise fabricate a value for them.
        pipeline.add(new Document("$addFields",
                new Document("_wasNull", new Document("$eq", Arrays.asList("$v", null)))));
        final String method = fill == FillStrategy.LINEAR ? "linear" : "locf";
        pipeline.add(new Document("$fill", new Document("sortBy", new Document("_id", 1))
                .append("output", new Document("v", new Document("method", method)))));
        pipeline.add(Aggregates.sort(Sorts.ascending("_id")));
        pipeline.add(Aggregates.limit(maxPoints + 1));
    }

    /**
     * A filter keeping only numeric-valued points, mirroring the kernel's {@code isNumber} filter so
     * the native window operators ({@code $derivative}/{@code $integral}) do not raise a
     * {@code TypeMismatch} on a string/boolean series (they would surface as HTTP 500).
     */
    private static Bson numericValueFilter() {
        return new Document("$expr",
                new Document("$isNumber", "$" + TimeseriesBsonMapper.FIELD_VALUE));
    }

    /**
     * Builds the result from buckets that MongoDB already gap-filled via {@code $densify}+{@code
     * $fill}. Rows carrying {@code _real=true} are real aggregated buckets; the rest were densified
     * (filled) and are flagged as gaps, so the output matches the kernel's fill exactly.
     */
    // Package-private for unit testing the _real-marker gap reconstruction without a live MongoDB.
    static TimeseriesQueryResult buildNativelyFilledResult(final ThingId thingId,
            final JsonPointer path, final TimeseriesQuery query, final List<Document> buckets) {

        final List<TimeseriesDataValue> data = new ArrayList<>(buckets.size());
        String unit = null;
        for (final Document bucket : buckets) {
            final Object id = bucket.get("_id");
            if (!(id instanceof Date)) {
                continue;
            }
            final Instant t = ((Date) id).toInstant();
            final Document shaped = new Document(TimeseriesBsonMapper.FIELD_TIMESTAMP, id)
                    .append(TimeseriesBsonMapper.FIELD_VALUE, bucket.get("v"));
            // A JSON-null value counts as "no value" (a gap), matching the kernel's toValue: a real
            // bucket with a null aggregate is a gap, not a fabricated null data point.
            final JsonValue value = TimeseriesBsonMapper.toDataValue(shaped).getValue()
                    .filter(jsonValue -> !jsonValue.isNull())
                    .orElse(null);
            if (Boolean.TRUE.equals(bucket.get("_real"))) {
                // A real bucket that was null before $fill (_wasNull) is a gap, not the value $fill
                // fabricated from its neighbours; a real bucket with a value is a real data point.
                final boolean wasNull = Boolean.TRUE.equals(bucket.get("_wasNull"));
                data.add(wasNull || value == null
                        ? TimeseriesDataValue.gap(t, null)
                        : TimeseriesDataValue.of(t, value));
                if (unit == null) {
                    unit = bucket.getString("unit");
                }
            } else {
                data.add(TimeseriesDataValue.gap(t, value)); // densified -> flagged as a gap
            }
        }
        final TimeseriesResultMeta meta =
                TimeseriesResultMeta.of(data.size(), unit, inferAggregatedDataType(data));
        return TimeseriesQueryResult.of(thingId, path, query, meta, data);
    }

    /**
     * Builds the {@code $dateTrunc} expression for a step. The {@code (unit, binSize)} pair is derived
     * from the step duration; {@code timezone} (when set) aligns bucket boundaries to that zone.
     */
    private static Document dateTruncSpec(final Duration step, @Nullable final String timezone) {
        final TimeseriesComputeKernel.StepUnit stepUnit = TimeseriesComputeKernel.stepUnitFor(step);
        final Document spec = new Document("date", "$" + TimeseriesBsonMapper.FIELD_TIMESTAMP)
                .append("unit", stepUnit.unit())
                .append("binSize", stepUnit.binSize());
        if (timezone != null) {
            spec.append("timezone", timezone);
        }
        return new Document("$dateTrunc", spec);
    }

    private static BsonField accumulatorFor(final Aggregation agg, final String field,
            final String valueExpr) {
        return switch (agg) {
            case AVG -> Accumulators.avg(field, valueExpr);
            case MIN -> Accumulators.min(field, valueExpr);
            case MAX -> Accumulators.max(field, valueExpr);
            case SUM -> Accumulators.sum(field, valueExpr);
            case COUNT -> Accumulators.sum(field, 1);
            case FIRST -> Accumulators.first(field, valueExpr);
            case LAST -> Accumulators.last(field, valueExpr);
            case STDDEV -> Accumulators.stdDevSamp(field, valueExpr);
            default -> throw new IllegalStateException("Unsupported group aggregation: " + agg);
        };
    }

    private static TimeseriesQueryResult buildAggregatedResult(final ThingId thingId,
            final JsonPointer path,
            final TimeseriesQuery query,
            final Duration step,
            final List<Document> buckets,
            final int maxPoints) {

        // Bucket-start -> aggregated value, preserving Mongo's $dateTrunc alignment (incl. timezone).
        final LinkedHashMap<Instant, JsonValue> byBucket = new LinkedHashMap<>();
        String unit = null;
        for (final Document bucket : buckets) {
            final Object id = bucket.get("_id");
            if (!(id instanceof Date)) {
                continue;
            }
            final Document shaped = new Document(TimeseriesBsonMapper.FIELD_TIMESTAMP, id)
                    .append(TimeseriesBsonMapper.FIELD_VALUE, bucket.get("v"));
            // A JSON-null aggregate (e.g. single-point STDDEV) is "no value" -> a gap, matching the
            // kernel. Without the filter, toDataValue yields a present JSON-null which fillBuckets
            // would render as a non-gap value — the round-2 divergence this closes.
            final JsonValue value = TimeseriesBsonMapper.toDataValue(shaped).getValue()
                    .filter(jsonValue -> !jsonValue.isNull())
                    .orElse(null);
            byBucket.put(((Date) id).toInstant(), value);
            if (unit == null) {
                unit = bucket.getString("unit");
            }
        }

        final FillStrategy fill = query.getFillStrategy().orElse(null);
        final ZoneId zone = query.getTimezone().orElse(null);
        if (fill != null) {
            // Fill materialises the entire interior grid in memory; bound it so a tiny step over a
            // broad data span cannot exhaust the heap.
            ensureFillGridWithinCeiling(byBucket, step, maxPoints, path);
        }
        final List<TimeseriesDataValue> data =
                TimeseriesComputeKernel.fillBuckets(byBucket, step, fill, zone);
        final TimeseriesResultMeta meta =
                TimeseriesResultMeta.of(data.size(), unit, inferAggregatedDataType(data));
        return TimeseriesQueryResult.of(thingId, path, query, meta, data);
    }

    /**
     * Refuses (HTTP 400) when a {@code fill} would materialise more than {@code maxPoints} buckets —
     * the populated buckets' span divided by the step (an upper bound on the interior grid).
     */
    private static void ensureFillGridWithinCeiling(final LinkedHashMap<Instant, JsonValue> byBucket,
            final Duration step, final int maxPoints, final JsonPointer path) {

        if (byBucket.isEmpty()) {
            return;
        }
        final List<Instant> keys = new ArrayList<>(byBucket.keySet());
        final long spanSeconds =
                keys.get(keys.size() - 1).getEpochSecond() - keys.get(0).getEpochSecond();
        final long stepSeconds = Math.max(1L, step.getSeconds());
        if (spanSeconds / stepSeconds > maxPoints) {
            throw fillGridExceeded(maxPoints, path);
        }
    }

    private static TimeseriesQueryInvalidException fillGridExceeded(final int maxPoints,
            final JsonPointer path) {

        return TimeseriesQueryInvalidException
                .newBuilder("The gap-filled result for <" + path + "> would exceed the maximum of " +
                        maxPoints + " data points.")
                .description("Increase the 'step', narrow the time range (from/to), or omit 'fill'.")
                .build();
    }

    private static String inferAggregatedDataType(final List<TimeseriesDataValue> data) {
        for (final TimeseriesDataValue v : data) {
            final Optional<String> type = inferDataType(v);
            if (type.isPresent()) {
                return type.get();
            }
        }
        return "number";
    }

    /**
     * Dispatches the window-function-style aggregations that are computed from fetched points rather
     * than a single {@code $group} accumulator: {@code derivative}, {@code rate}, {@code integral},
     * {@code percentile}. Semantics follow the design doc (§7.3).
     */
    private CompletionStage<TimeseriesQueryResult> aggregateAdvancedOnePath(final State current,
            final TimeseriesQuery query,
            final JsonPointer path,
            final Aggregation agg) {

        return switch (agg) {
            case DERIVATIVE -> derivativeOnePath(current, query, path, false);
            case RATE -> derivativeOnePath(current, query, path, true);
            case INTEGRAL -> integralOnePath(current, query, path);
            case PERCENTILE -> percentileOnePath(current, query, path);
            default -> failedStage(new UnsupportedOperationException(
                    "Aggregation <" + agg.getName() + "> is not supported."));
        };
    }

    /**
     * {@code derivative} = (v[n]-v[n-1])/dt (seconds); {@code rate} is the non-negative variant that
     * treats a value decrease as a counter reset ({@code v[n]/dt}). When {@code step} is present the
     * series is first downsampled to the {@code last} value per bucket, then differenced between
     * buckets; otherwise consecutive raw points are differenced. The first point has no predecessor,
     * so the result has one fewer point than the source.
     */
    private CompletionStage<TimeseriesQueryResult> derivativeOnePath(final State current,
            final TimeseriesQuery query,
            final JsonPointer path,
            final boolean rate) {

        final ThingId thingId = query.getThingId();
        // Only the plain derivative over raw points is pushed down: `rate` has no native operator
        // and the stepped variant stays in the kernel.
        if (!rate && query.getStep().isEmpty()
                && current.config.getCapabilities().canPushDown(Aggregation.DERIVATIVE)) {
            return nativeDerivativeOnePath(current, query, path);
        }
        final CompletionStage<List<TimeseriesComputeKernel.TimePoint>> pointsStage =
                query.getStep().isPresent()
                        ? fetchBucketLast(current, query, path, query.getStep().get())
                        : fetchRawTimedValues(current, query, path, rate ? "rate" : "derivative");
        // Differencing is CPU work over the fetched points — keep it off the reactive driver thread.
        return pointsStage.thenApplyAsync(points -> {
            final List<TimeseriesDataValue> data = TimeseriesComputeKernel.derivative(points, rate);
            final TimeseriesResultMeta meta = TimeseriesResultMeta.of(data.size(), null, "number");
            return TimeseriesQueryResult.of(thingId, path, query, meta, data);
        });
    }

    /**
     * Native {@code derivative}: a {@code $setWindowFields} pipeline with the {@code $derivative}
     * window operator (per-second) over a 2-point trailing window. The first point has no
     * predecessor and gets a {@code null} derivative, which is filtered out so the shape matches the
     * kernel (one fewer point than the source), each stamped at the later observation.
     */
    private CompletionStage<TimeseriesQueryResult> nativeDerivativeOnePath(final State current,
            final TimeseriesQuery query, final JsonPointer path) {

        final ThingId thingId = query.getThingId();
        final Bson filter = pathFilter(thingId, path, query);
        // ~One row per input point, so the same ceiling as the kernel path applies; hitting it is a
        // 400, because a derivative over a truncated series silently drops its tail.
        final int maxPoints = current.config.getMaxQueryResultSize();
        final List<Bson> pipeline = List.of(
                Aggregates.match(filter),
                // Keep only numeric points, mirroring the kernel's toTimePoints filter — $derivative
                // raises a TypeMismatch on a non-numeric value (a string series would 500 otherwise).
                Aggregates.match(numericValueFilter()),
                new Document("$setWindowFields", new Document("sortBy",
                        new Document(TimeseriesBsonMapper.FIELD_TIMESTAMP, 1))
                        .append("output", new Document("d", new Document("$derivative",
                                new Document("input", "$" + TimeseriesBsonMapper.FIELD_VALUE)
                                        .append("unit", "second"))
                                .append("window", new Document("documents", List.of(-1, 0)))))),
                Aggregates.match(Filters.ne("d", null)),
                Aggregates.sort(Sorts.ascending(TimeseriesBsonMapper.FIELD_TIMESTAMP)),
                Aggregates.limit(maxPoints + 1));
        return collectAll(getCollection(current, thingId).aggregate(pipeline)
                        .allowDiskUse(true)
                        .maxTime(current.config.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS))
                .thenApply(docs -> {
                    if (docs.size() > maxPoints) {
                        throw scanCeilingExceeded("derivative", maxPoints, path);
                    }
                    final List<TimeseriesDataValue> data = new ArrayList<>(docs.size());
                    for (final Document doc : docs) {
                        final Object t = doc.get(TimeseriesBsonMapper.FIELD_TIMESTAMP);
                        final Object d = doc.get("d");
                        if (t instanceof Date && d instanceof Number number) {
                            data.add(TimeseriesDataValue.of(((Date) t).toInstant(),
                                    JsonValue.of(number.doubleValue())));
                        }
                    }
                    final TimeseriesResultMeta meta = TimeseriesResultMeta.of(data.size(), null, "number");
                    return TimeseriesQueryResult.of(thingId, path, query, meta, data);
                });
    }

    /**
     * {@code integral} = trapezoidal area under the curve over consecutive raw points, in
     * value-seconds. A single whole-range result is emitted, stamped at the last observation.
     * (The design doc reports it as {@code result.integral}; here it is the single data point.)
     */
    private CompletionStage<TimeseriesQueryResult> integralOnePath(final State current,
            final TimeseriesQuery query,
            final JsonPointer path) {

        final ThingId thingId = query.getThingId();
        if (current.config.getCapabilities().canPushDown(Aggregation.INTEGRAL)) {
            return nativeIntegralOnePath(current, query, path);
        }
        return fetchRawTimedValues(current, query, path, "integral").thenApplyAsync(points -> {
            final List<TimeseriesDataValue> data = TimeseriesComputeKernel.integral(points);
            final TimeseriesResultMeta meta = TimeseriesResultMeta.of(data.size(), null, "number");
            return TimeseriesQueryResult.of(thingId, path, query, meta, data);
        });
    }

    /**
     * Native {@code integral}: a {@code $setWindowFields} pipeline with the {@code $integral} window
     * operator (value-seconds) accumulated over the whole series; the last document's running total
     * is the result, stamped at the last observation — matching the kernel's trapezoidal integral.
     */
    private CompletionStage<TimeseriesQueryResult> nativeIntegralOnePath(final State current,
            final TimeseriesQuery query, final JsonPointer path) {

        final ThingId thingId = query.getThingId();
        final Bson filter = pathFilter(thingId, path, query);
        final List<Bson> pipeline = List.of(
                Aggregates.match(filter),
                // Keep only numeric points (matches the kernel); $integral TypeMismatches otherwise.
                Aggregates.match(numericValueFilter()),
                new Document("$setWindowFields", new Document("sortBy",
                        new Document(TimeseriesBsonMapper.FIELD_TIMESTAMP, 1))
                        .append("output", new Document("ig", new Document("$integral",
                                new Document("input", "$" + TimeseriesBsonMapper.FIELD_VALUE)
                                        .append("unit", "second"))
                                .append("window", new Document("documents",
                                        List.of("unbounded", "unbounded")))))),
                Aggregates.sort(Sorts.ascending(TimeseriesBsonMapper.FIELD_TIMESTAMP)),
                Aggregates.group(null,
                        new BsonField("ig", new Document("$last", "$ig")),
                        new BsonField("t", new Document("$last",
                                "$" + TimeseriesBsonMapper.FIELD_TIMESTAMP))));
        return collectAll(getCollection(current, thingId).aggregate(pipeline)
                        .allowDiskUse(true)
                        .maxTime(current.config.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS))
                .thenApply(docs -> {
                    final List<TimeseriesDataValue> data = new ArrayList<>(1);
                    if (!docs.isEmpty()) {
                        final Document doc = docs.get(0);
                        final Object t = doc.get("t");
                        final Object ig = doc.get("ig");
                        if (t instanceof Date && ig instanceof Number number) {
                            data.add(TimeseriesDataValue.of(((Date) t).toInstant(),
                                    JsonValue.of(number.doubleValue())));
                        }
                    }
                    final TimeseriesResultMeta meta = TimeseriesResultMeta.of(data.size(), null, "number");
                    return TimeseriesQueryResult.of(thingId, path, query, meta, data);
                });
    }

    /**
     * {@code percentile} = the Nth percentile of values per {@code step} bucket (or the whole range
     * when no {@code step} is given). Values are gathered per bucket with {@code $push}; the
     * percentile is computed in memory via linear interpolation, which is portable across MongoDB
     * versions (the {@code $percentile} accumulator is only available on 7.0+).
     */
    private CompletionStage<TimeseriesQueryResult> percentileOnePath(final State current,
            final TimeseriesQuery query,
            final JsonPointer path) {

        final ThingId thingId = query.getThingId();
        // Defensive: the model layer (TimeseriesQuery.of) already guarantees a percentile is present
        // for the percentile aggregation, so this maps to a 400 rather than ever surfacing a 500.
        final double p = query.getPercentile().orElseThrow(() -> TimeseriesQueryInvalidException.newBuilder(
                "The percentile aggregation requires a percentile value (0-100).").build());
        final Bson filter = pathFilter(thingId, path, query);
        final Object groupId = query.getStep()
                .map(step -> (Object) dateTruncSpec(step,
                        query.getTimezone().map(Object::toString).orElse(null)))
                .orElse(null);

        // $percentile (MongoDB 7.0+) is t-digest approximate, so it can differ slightly from the
        // kernel's exact interpolation; otherwise gather with $push and compute exactly.
        final boolean nativePercentile =
                current.config.getCapabilities().canPushDown(Aggregation.PERCENTILE);
        final BsonField accumulator = nativePercentile
                ? new BsonField("p", new Document("$percentile",
                        new Document("input", "$" + TimeseriesBsonMapper.FIELD_VALUE)
                                .append("p", List.of(p / 100.0))
                                .append("method", "approximate")))
                : Accumulators.push("vals", "$" + TimeseriesBsonMapper.FIELD_VALUE);

        final List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(filter));
        pipeline.add(Aggregates.group(groupId, accumulator));
        pipeline.add(Aggregates.sort(Sorts.ascending("_id")));

        // allowDiskUse lifts the 100 MB pipeline memory limit for the $push/$group; the per-bucket
        // value array can still hit the 16 MB BSON document cap for an enormous single bucket — a
        // step bounds it. Percentile sorting runs off the driver thread via thenApplyAsync.
        return collectAll(getCollection(current, thingId).aggregate(pipeline)
                        .allowDiskUse(true)
                        .maxTime(current.config.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS)).thenApplyAsync(buckets -> {
            final Optional<Duration> stepOpt = query.getStep();
            if (stepOpt.isPresent()) {
                // Bucketed percentile: assemble bucket-start -> value, then apply the fill strategy —
                // same as the other bucketed aggregations and the kernel reference path, so gap
                // interpolation is not silently dropped.
                final LinkedHashMap<Instant, JsonValue> byBucket = new LinkedHashMap<>();
                for (final Document bucket : buckets) {
                    final Object id = bucket.get("_id");
                    if (!(id instanceof Date)) {
                        continue;
                    }
                    final Double value = nativePercentile
                            ? nativePercentileValue(bucket)
                            : kernelPercentileValue(bucket, p);
                    byBucket.put(((Date) id).toInstant(), value == null ? null : JsonValue.of(value));
                }
                final List<TimeseriesDataValue> data = TimeseriesComputeKernel.fillBuckets(byBucket,
                        stepOpt.get(), query.getFillStrategy().orElse(null),
                        query.getTimezone().orElse(null));
                final TimeseriesResultMeta meta =
                        TimeseriesResultMeta.of(data.size(), null, inferAggregatedDataType(data));
                return TimeseriesQueryResult.of(thingId, path, query, meta, data);
            }
            // Whole-range percentile: a single value stamped at the range start; fill does not apply.
            final List<TimeseriesDataValue> data = new ArrayList<>(1);
            for (final Document bucket : buckets) {
                final Double value = nativePercentile
                        ? nativePercentileValue(bucket)
                        : kernelPercentileValue(bucket, p);
                if (value != null) {
                    data.add(TimeseriesDataValue.of(query.getFrom(), JsonValue.of(value)));
                }
            }
            final TimeseriesResultMeta meta = TimeseriesResultMeta.of(data.size(), null, "number");
            return TimeseriesQueryResult.of(thingId, path, query, meta, data);
        });
    }

    /** Reads the value from a native {@code $percentile} bucket (an array with one element). */
    @Nullable
    private static Double nativePercentileValue(final Document bucket) {
        final List<?> percentiles = bucket.get("p", List.class);
        if (percentiles != null && !percentiles.isEmpty() && percentiles.get(0) instanceof Number number) {
            return number.doubleValue();
        }
        return null;
    }

    /** Computes the exact percentile in the kernel from a bucket's {@code $push}ed values. */
    @Nullable
    private static Double kernelPercentileValue(final Document bucket, final double p) {
        final List<?> rawVals = bucket.get("vals", List.class);
        final List<Double> nums = new ArrayList<>();
        if (rawVals != null) {
            for (final Object o : rawVals) {
                if (o instanceof Number number) {
                    nums.add(number.doubleValue());
                }
            }
        }
        return nums.isEmpty() ? null : TimeseriesComputeKernel.percentile(nums, p);
    }

    /**
     * Fetches the raw numeric points for a path (ascending by timestamp) to feed a point-derived
     * aggregation named {@code aggregationLabel} (e.g. {@code "integral"}, {@code "derivative"}).
     * <p>
     * Unlike the raw read path — which may legitimately return a partial, truncated series — an
     * aggregation computed over a <em>truncated</em> series would return a confidently wrong scalar
     * (a clipped {@code integral}, a {@code derivative}/{@code rate} missing its tail) under an
     * HTTP 200. So when the scan reaches the {@code max-query-result-size} ceiling this
     * <em>refuses</em> with a {@link TimeseriesQueryInvalidException} (HTTP 400) instructing the
     * caller to narrow the range or downsample with a {@code step}, rather than silently computing
     * over incomplete data. Detection is conservative (a result of exactly the ceiling is treated as
     * truncated) so an inaccurate answer is never returned; the memory footprint is unchanged from
     * the previous bounded scan.
     */
    private CompletionStage<List<TimeseriesComputeKernel.TimePoint>> fetchRawTimedValues(
            final State current,
            final TimeseriesQuery query,
            final JsonPointer path,
            final String aggregationLabel) {

        final ThingId thingId = query.getThingId();
        final int maxPoints = current.config.getMaxQueryResultSize();
        final Bson filter = pathFilter(thingId, path, query);
        final FindPublisher<Document> find = getCollection(current, thingId).find(filter)
                .sort(Sorts.ascending(TimeseriesBsonMapper.FIELD_TIMESTAMP))
                .maxTime(current.config.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .limit(maxPoints);
        return collectAll(find).thenApplyAsync(docs -> {
            if (docs.size() >= maxPoints) {
                throw scanCeilingExceeded(aggregationLabel, maxPoints, path);
            }
            final List<TimeseriesComputeKernel.TimePoint> out = new ArrayList<>(docs.size());
            for (final Document d : docs) {
                final Object ts = d.get(TimeseriesBsonMapper.FIELD_TIMESTAMP);
                final Object v = d.get(TimeseriesBsonMapper.FIELD_VALUE);
                if (ts instanceof Date && v instanceof Number) {
                    out.add(new TimeseriesComputeKernel.TimePoint(((Date) ts).toInstant(),
                            ((Number) v).doubleValue()));
                }
            }
            if (out.size() < docs.size()) {
                LOGGER.debug("Skipped {} non-numeric point(s) computing the {} aggregation for " +
                        "thing <{}> path <{}>.", docs.size() - out.size(), aggregationLabel, thingId, path);
            }
            // Scan-volume signal for the memory-bound window aggregations: the number of raw points
            // pulled into the service (which the small result size hides). Pairs with the per-query
            // cost line from logQueryCost to reveal a cheap-looking result that scanned a lot.
            LOGGER.debug("Timeseries {} aggregation scanned {} raw point(s) for thing <{}> path <{}>.",
                    aggregationLabel, docs.size(), thingId, path);
            return out;
        });
    }

    /**
     * Builds the HTTP 400 raised when a point-derived aggregation would have to run over a series
     * that reached the {@code max-query-result-size} scan ceiling — i.e. would be computed over
     * truncated, incomplete data.
     */
    private static TimeseriesQueryInvalidException scanCeilingExceeded(final String aggregationLabel,
            final int maxPoints, final JsonPointer path) {

        return TimeseriesQueryInvalidException
                .newBuilder("The '" + aggregationLabel + "' aggregation for <" + path + "> reached " +
                        "the maximum of " + maxPoints + " scanned data points and cannot be computed " +
                        "accurately over a truncated series.")
                .description("Narrow the time range (from/to), or add a 'step' to downsample the " +
                        "series before aggregating.")
                .build();
    }

    /** Downsamples a path to the {@code last} numeric value per {@code step} bucket, ascending. */
    private CompletionStage<List<TimeseriesComputeKernel.TimePoint>> fetchBucketLast(
            final State current,
            final TimeseriesQuery query,
            final JsonPointer path,
            final Duration step) {

        final Bson filter = pathFilter(query.getThingId(), path, query);
        final Document dateTrunc =
                dateTruncSpec(step, query.getTimezone().map(Object::toString).orElse(null));
        final List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(filter));
        pipeline.add(Aggregates.sort(Sorts.ascending(TimeseriesBsonMapper.FIELD_TIMESTAMP)));
        pipeline.add(Aggregates.group(dateTrunc,
                Accumulators.last("v", "$" + TimeseriesBsonMapper.FIELD_VALUE)));
        pipeline.add(Aggregates.sort(Sorts.ascending("_id")));
        return collectAll(getCollection(current, query.getThingId()).aggregate(pipeline)
                        .allowDiskUse(true)
                        .maxTime(current.config.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS))
                .thenApplyAsync(docs -> {
                    final List<TimeseriesComputeKernel.TimePoint> out = new ArrayList<>();
                    for (final Document d : docs) {
                        final Object id = d.get("_id");
                        final Object v = d.get("v");
                        if (id instanceof Date && v instanceof Number) {
                            out.add(new TimeseriesComputeKernel.TimePoint(((Date) id).toInstant(),
                                    ((Number) v).doubleValue()));
                        }
                    }
                    return out;
                });
    }

    private static TimeseriesQueryResult buildResult(final ThingId thingId,
            final JsonPointer path,
            final TimeseriesQuery query,
            final List<Document> documents,
            final boolean hasMore,
            @Nullable final String nextCursor) {

        final List<TimeseriesDataValue> data = new ArrayList<>(documents.size());
        String unit = null;
        String dataType = null;
        for (final Document doc : documents) {
            final TimeseriesDataValue value = TimeseriesBsonMapper.toDataValue(doc);
            data.add(value);
            if (unit == null) {
                unit = TimeseriesBsonMapper.getStoredUnit(doc).orElse(null);
            }
            if (dataType == null) {
                dataType = inferDataType(value).orElse(null);
            }
        }
        if (dataType == null) {
            dataType = "null";
        }

        // Surface the series' tags (representative: the first point's), mirroring how unit is taken.
        final Map<String, JsonValue> tags = documents.isEmpty()
                ? Map.of()
                : TimeseriesBsonMapper.getStoredTags(documents.get(0));

        final TimeseriesResultMeta meta =
                TimeseriesResultMeta.of(documents.size(), unit, dataType, tags, hasMore, nextCursor);
        return TimeseriesQueryResult.of(thingId, path, query, meta, data);
    }

    private static Optional<String> inferDataType(final TimeseriesDataValue value) {
        return value.getValue().map(MongoDbTimeseriesAdapter::dataTypeOf);
    }

    private static String dataTypeOf(final JsonValue value) {
        if (value.isNumber()) {
            return "number";
        }
        if (value.isString()) {
            return "string";
        }
        if (value.isBoolean()) {
            return "boolean";
        }
        if (value.isNull()) {
            return "null";
        }
        // Object / array values cannot be ingested (write path rejects them); this branch is a
        // defensive fallback.
        return "object";
    }

    /**
     * Returns the MongoDB collection name used for the Thing's namespace. Collection names are
     * derived as {@code <collection-prefix><sanitized-namespace>} where dots in the namespace are
     * replaced with underscores (MongoDB collection-name compatibility).
     * <p>
     * <b>Operator constraint:</b> two namespaces that differ only in {@code .} versus {@code _}
     * (e.g. {@code foo.bar} and {@code foo_bar}) collide on the same MongoDB collection name. Ditto
     * namespaces in practice use dotted reverse-DNS, so this collision is pathological — keep the
     * naming convention dotted-only and the path is unambiguous.
     */
    static String collectionNameFor(final MongoDbTimeseriesAdapterConfig config,
            final ThingId thingId) {

        return collectionNameForNamespace(config, thingId.getNamespace());
    }

    /**
     * Namespace-keyed variant of {@link #collectionNameFor}. Cross-Thing queries know only the
     * namespace, never a Thing, so they resolve their collection directly from it — which is exactly
     * what makes a within-namespace cross-Thing aggregation a single-collection operation.
     */
    static String collectionNameForNamespace(final MongoDbTimeseriesAdapterConfig config,
            final String namespace) {

        return config.getCollectionPrefix() + namespace.replace('.', '_');
    }

    private MongoCollection<Document> getCollection(final State current, final ThingId thingId) {
        final String name = collectionNameFor(current.config, thingId);
        return current.database.getCollection(name, Document.class);
    }

    /**
     * Returns the MongoDB collection for the given Thing, creating it as a native MongoDB
     * Time Series collection on first access. Concurrent callers for the same name share one
     * in-flight create; failed creates are evicted from the cache so a subsequent call can retry.
     * <p>
     * Idempotency note: {@code createCollection} will fail with NamespaceExists if the collection
     * already exists from a previous JVM. We treat that error as success since it just means the
     * collection is already configured the way we want — we still cache the "ensured" state so
     * the listing/check happens at most once per name per JVM.
     */
    private CompletionStage<MongoCollection<Document>> ensureCollection(final State current,
            final ThingId thingId) {

        final String name = collectionNameFor(current.config, thingId);
        final String namespace = thingId.getNamespace();
        final MongoCollection<Document> coll = current.database.getCollection(name, Document.class);
        final CompletionStage<Void> ensure = ensuredCollections.computeIfAbsent(name, n ->
                ensureCollectionConfigured(current, n, namespace)
                        .whenComplete((v, ex) -> {
                            if (ex != null) {
                                ensuredCollections.remove(n);
                            }
                        }));
        return ensure.thenApply(ignored -> {
            cachedWithRetry(seriesIndexes, name, () -> ensureSeriesIndex(coll, name));
            if (current.config.getRetentionTiers().isEnabled()) {
                cachedWithRetry(tierIndexes, name, () -> ensureRetentionIndexes(current, coll, name, namespace,
                        tierRetentions(current.config, namespace)));
                migrateWithBackoff(name, () -> migrateToTiers(current, name, namespace,
                        RetentionLabels.collectionExpiry(current.config, namespace).orElse(null)));
            }
            return coll;
        });
    }

    /**
     * Ensures the per-namespace collection exists and its retention matches the configured
     * (per-namespace, else default) value. A missing collection is created with the right
     * {@code expireAfter}; an existing one is reconciled via {@code collMod} so a changed retention
     * config takes effect without a manual migration. Both branches are idempotent and run at most
     * once per collection per JVM (gated by the {@code ensuredCollections} cache).
     * <p>
     * With retention tiers the collection keeps its data as long as {@code max-property-retention}, or the namespace
     * retention if longer, see
     * {@link RetentionLabels#collectionExpiry}. An existing collection is migrated to that in the background, see
     * {@link #migrateToTiers}.
     */
    private CompletionStage<Void> ensureCollectionConfigured(final State current,
            final String name, final String namespace) {

        final Optional<Duration> retention = RetentionLabels.collectionExpiry(current.config, namespace);
        return collectAllNames(current.database).thenCompose(existing -> {
            final boolean tiered = current.config.getRetentionTiers().isEnabled();
            if (existing.contains(name)) {
                return tiered ? CompletableFuture.completedFuture(null) : reconcileRetention(current, name, retention);
            }
            final TimeSeriesOptions tsOptions = new TimeSeriesOptions(TIME_FIELD)
                    .metaField(META_FIELD)
                    .granularity(toDriverGranularity(current.config.getGranularity()));
            final CreateCollectionOptions opts = new CreateCollectionOptions().timeSeriesOptions(tsOptions);
            retention.map(Duration::toSeconds)
                    .ifPresent(seconds -> opts.expireAfter(seconds, java.util.concurrent.TimeUnit.SECONDS));
            return asVoidStage(current.database.createCollection(name, opts))
                    // Tolerate the "another writer beat us to it" race — the collection now exists.
                    // Reconcile its retention so the loser still converges to the configured value;
                    // other errors propagate so the cache entry is evicted and the caller can retry.
                    .handle((ignored, throwable) -> throwable)
                    .thenCompose(throwable -> {
                        if (throwable == null) {
                            if (tiered) {
                                migratedCollections.put(name, CompletableFuture.completedFuture(null));
                            }
                            return CompletableFuture.completedFuture(null);
                        }
                        final Throwable cause = throwable instanceof java.util.concurrent.CompletionException
                                && throwable.getCause() != null ? throwable.getCause() : throwable;
                        if (cause instanceof com.mongodb.MongoCommandException mce
                                && (mce.getErrorCode() == 48 || mce.getErrorCode() == 17399)) {
                            return tiered
                                    ? CompletableFuture.completedFuture(null)
                                    : reconcileRetention(current, name, retention);
                        }
                        return CompletableFuture.failedFuture(cause);
                    });
        });
    }

    /**
     * Aligns an existing collection's {@code expireAfter} with {@code retention} via {@code collMod}.
     * A present duration sets {@code expireAfterSeconds}; an empty one passes {@code "off"} to remove
     * any TTL. Idempotent — re-applying the same value is a no-op on the server.
     * <p>
     * Best-effort: retention reconciliation is maintenance, never a precondition for reading or
     * writing data. A failure (e.g. the DB user lacks the {@code collMod} privilege) leaves the
     * existing retention untouched, is logged at WARN, and resolves to success so it cannot fail —
     * or worse, retry-storm — the ingest/read path that triggered the ensure. The next process
     * restart retries it once the cause is fixed.
     */
    private static CompletionStage<Void> reconcileRetention(final State current, final String name,
            final Optional<Duration> retention) {

        final Object expireAfterSeconds = expireAfterSecondsOf(retention.orElse(null));
        return setExpiry(current, name, retention.orElse(null))
                .exceptionally(throwable -> {
                    final Throwable cause =
                            throwable instanceof java.util.concurrent.CompletionException
                                    && throwable.getCause() != null ? throwable.getCause() : throwable;
                    LOGGER.warn("Failed to reconcile retention for timeseries collection <{}> to " +
                            "expireAfterSeconds=<{}>; leaving the existing retention unchanged and " +
                            "continuing (data flow is unaffected). Cause: {}",
                            name, expireAfterSeconds, cause.getMessage());
                    return null;
                });
    }

    private static Object expireAfterSecondsOf(@Nullable final Duration retention) {
        return retention == null ? "off" : retention.toSeconds();
    }

    private static CompletionStage<Void> setExpiry(final State current, final String name,
            @Nullable final Duration retention) {

        final Object expireAfterSeconds = expireAfterSecondsOf(retention);
        LOGGER.info("Reconciling timeseries collection <{}> retention to expireAfterSeconds=<{}>.",
                name, expireAfterSeconds);
        return asVoidStage(current.database.runCommand(
                new Document("collMod", name).append("expireAfterSeconds", expireAfterSeconds)));
    }

    private static CompletionStage<Optional<Long>> currentExpirySeconds(final State current, final String name) {
        return collectAll(current.database.listCollections().filter(Filters.eq("name", name)))
                .thenApply(infos -> infos.stream()
                        .findFirst()
                        .map(info -> info.get("options", Document.class))
                        .map(options -> options.get("expireAfterSeconds"))
                        .filter(Number.class::isInstance)
                        .map(seconds -> ((Number) seconds).longValue()));
    }

    /**
     * Labels the points of an existing collection that have no retention with the namespace retention, ensures the TTL
     * index of that label and of every stored label the new expiry would keep longer, and only then changes the
     * collection's expiry, so those points keep expiring as before. A collection whose expiry already is the target
     * was migrated before and is left alone. A failure leaves the expiry unchanged, see {@link #migrateWithBackoff}.
     */
    private CompletionStage<Void> migrateToTiers(final State current, final String name, final String namespace,
            @Nullable final Duration collectionExpiry) {

        @Nullable final Duration namespaceRetention = current.config.getRetention(namespace).orElse(null);
        final String label = RetentionLabels.label(namespaceRetention);
        final MongoCollection<Document> collection = current.database.getCollection(name, Document.class);
        final String retentionField = META_FIELD + "." + TimeseriesBsonMapper.META_RETENTION;
        final CompletionStage<Void> index = namespaceRetention != null &&
                RetentionLabels.needsIndex(collectionExpiry, namespaceRetention)
                ? ensureRetentionIndex(collection, name, namespaceRetention)
                : CompletableFuture.completedFuture(null);
        final Optional<Long> target = Optional.ofNullable(collectionExpiry).map(Duration::toSeconds);
        return currentExpirySeconds(current, name)
                .thenCompose(currentExpiry -> currentExpiry.equals(target)
                        ? index
                        : index.thenCompose(ignored -> labelledCollections.contains(name)
                                        ? CompletableFuture.<Void>completedFuture(null)
                                        : ensureStoredLabelIndexes(collection, name, collectionExpiry)
                                                .thenCompose(indexed -> asVoidStage(collection.updateMany(
                                                        Filters.exists(retentionField, false),
                                                        Updates.set(retentionField, label))))
                                                .thenRun(() -> labelledCollections.add(name)))
                                .thenCompose(ignored -> setExpiry(current, name, collectionExpiry)));
    }

    /**
     * Runs the migration of a collection once. After a failure the next write retries it, once a delay has passed that
     * starts at the retention retry delay and doubles with each failure in a row, up to an hour; until it succeeds the
     * adapter reports {@link HealthStatus#DEGRADED}.
     */
    private void migrateWithBackoff(final String name, final Supplier<CompletionStage<Void>> migration) {
        migratedCollections.computeIfAbsent(name, k -> {
            CompletionStage<Void> started;
            try {
                started = migration.get();
            } catch (final RuntimeException e) {
                started = CompletableFuture.failedFuture(e);
            }
            final CompletionStage<Void> stage = started;
            stage.whenComplete((ignored, throwable) -> {
                if (throwable == null) {
                    migrationFailures.remove(k);
                    return;
                }
                final int failures = migrationFailures.merge(k, 1, Integer::sum);
                final Duration delay = migrationRetryDelay(retentionRetryDelay, failures);
                LOGGER.warn("Failed to migrate timeseries collection <{}> to retention tiers ({} time(s) in a row); " +
                                "keeping its expiry and retrying with the next write after <{}>. Cause: {}", k,
                        failures, delay, unwrapCompletion(throwable).getMessage());
                CompletableFuture.delayedExecutor(delay.toMillis(), TimeUnit.MILLISECONDS)
                        .execute(() -> migratedCollections.remove(k, stage));
            });
            return stage;
        });
    }

    static Duration migrationRetryDelay(final Duration firstDelay, final int failures) {
        final Duration delay = firstDelay.multipliedBy(1L << Math.min(Math.max(failures - 1, 0), 20));
        return delay.compareTo(MIGRATION_MAX_RETRY_DELAY) > 0 ? MIGRATION_MAX_RETRY_DELAY : delay;
    }

    private static CompletionStage<List<String>> collectAllNames(final MongoDatabase database) {
        return collectAll(database.listCollectionNames());
    }

    private static TimeSeriesGranularity toDriverGranularity(final Granularity granularity) {
        return switch (granularity) {
            case SECONDS -> TimeSeriesGranularity.SECONDS;
            case MINUTES -> TimeSeriesGranularity.MINUTES;
            case HOURS -> TimeSeriesGranularity.HOURS;
        };
    }

    /**
     * Visible for tests — allows injecting a mock MongoClient + MongoDatabase, bypassing the real
     * connection setup performed in {@link #initialize}.
     */
    static MongoDbTimeseriesAdapter forTesting(final MongoClient client,
            final MongoDatabase database,
            final MongoDbTimeseriesAdapterConfig config) {

        return forTesting(client, database, config, RETENTION_RETRY_DELAY);
    }

    static MongoDbTimeseriesAdapter forTesting(final MongoClient client, final MongoDatabase database,
            final MongoDbTimeseriesAdapterConfig config, final Duration retentionRetryDelay) {

        final MongoDbTimeseriesAdapter adapter = new MongoDbTimeseriesAdapter(config, retentionRetryDelay);
        adapter.state.set(State.initialized(config, client, database));
        return adapter;
    }

    /**
     * Visible for tests — exposes the loaded configuration once {@link #initialize} has completed.
     *
     * @return the active config, or {@code null} if not initialised.
     */
    @Nullable
    MongoDbTimeseriesAdapterConfig getConfigOrNull() {
        return state.get().config;
    }

    /**
     * Drains a {@link Publisher} into a {@link CompletionStage} that completes with the list of
     * emitted items on {@code onComplete} or exceptionally on {@code onError}.
     */
    private static <T> CompletionStage<List<T>> collectAll(final Publisher<T> publisher) {
        final CompletableFuture<List<T>> future = new CompletableFuture<>();
        final List<T> collected = new ArrayList<>();
        publisher.subscribe(new Subscriber<T>() {

            @Override
            public void onSubscribe(final Subscription s) {
                s.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(final T item) {
                collected.add(item);
            }

            @Override
            public void onError(final Throwable t) {
                future.completeExceptionally(t);
            }

            @Override
            public void onComplete() {
                future.complete(Collections.unmodifiableList(collected));
            }
        });
        return future;
    }

    /**
     * Combines a list of {@link CompletionStage}s into a single stage that completes with the
     * results in input order. Failure of any input stage fails the combined stage with the same
     * cause.
     */
    private static <T> CompletionStage<List<T>> collectInOrder(
            final List<CompletionStage<T>> stages) {

        if (stages.isEmpty()) {
            return CompletableFuture.completedFuture(Collections.emptyList());
        }
        final CompletableFuture<?>[] array = stages.stream()
                .map(CompletionStage::toCompletableFuture)
                .toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(array).thenApply(ignored -> {
            final List<T> ordered = new ArrayList<>(stages.size());
            for (final CompletionStage<T> stage : stages) {
                ordered.add(stage.toCompletableFuture().join());
            }
            return Collections.unmodifiableList(ordered);
        });
    }

    /**
     * Drains a single-completion {@link Publisher} into a {@link CompletionStage} that completes
     * with {@code null} on {@code onComplete} or exceptionally on {@code onError}.
     */
    private static CompletionStage<Void> asVoidStage(final Publisher<?> publisher) {
        final CompletableFuture<Void> future = new CompletableFuture<>();
        publisher.subscribe(new Subscriber<Object>() {

            @Override
            public void onSubscribe(final Subscription s) {
                s.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(final Object item) {
                // discard — the operation is fire-and-forget.
            }

            @Override
            public void onError(final Throwable t) {
                future.completeExceptionally(t);
            }

            @Override
            public void onComplete() {
                future.complete(null);
            }
        });
        return future;
    }

    private static <T> CompletionStage<T> failedStage(final Throwable throwable) {
        final CompletableFuture<T> future = new CompletableFuture<>();
        future.completeExceptionally(throwable);
        return future;
    }

    /**
     * Snapshot of the adapter's lifecycle state.
     */
    private static final class State {

        private final HealthStatus health;
        @Nullable private final MongoDbTimeseriesAdapterConfig config;
        @Nullable private final MongoClient client;
        @Nullable private final MongoDatabase database;

        private State(final HealthStatus health,
                @Nullable final MongoDbTimeseriesAdapterConfig config,
                @Nullable final MongoClient client,
                @Nullable final MongoDatabase database) {

            this.health = health;
            this.config = config;
            this.client = client;
            this.database = database;
        }

        static State notInitialized() {
            return new State(HealthStatus.DOWN, null, null, null);
        }

        static State initialized(final MongoDbTimeseriesAdapterConfig config,
                final MongoClient client,
                final MongoDatabase database) {

            return new State(HealthStatus.UP, config, client, database);
        }

        static State shutDown() {
            return new State(HealthStatus.DOWN, null, null, null);
        }
    }
}
