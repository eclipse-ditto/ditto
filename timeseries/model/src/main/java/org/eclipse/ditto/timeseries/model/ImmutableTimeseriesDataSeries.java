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
package org.eclipse.ditto.timeseries.model;

import static org.eclipse.ditto.base.model.common.ConditionChecker.checkNotNull;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import javax.annotation.Nullable;
import javax.annotation.concurrent.Immutable;

import org.eclipse.ditto.json.JsonArrayBuilder;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonField;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonObjectBuilder;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonPointerInvalidException;
import org.eclipse.ditto.json.JsonValue;

/**
 * Immutable implementation of {@link TimeseriesDataSeries}.
 */
@Immutable
final class ImmutableTimeseriesDataSeries implements TimeseriesDataSeries {

    private static final String FIELD_PATH = "path";
    private static final String FIELD_UNIT = "unit";
    private static final String FIELD_TAGS = "tags";
    private static final String FIELD_REVISION = "revision";
    private static final String FIELD_DATA = "data";
    private static final String FIELD_T = "t";
    private static final String FIELD_V = "v";

    private final JsonPointer path;
    private final List<TimeseriesDataValue> values;
    private final Map<String, JsonValue> tags;
    @Nullable private final String unit;
    private final long revision;

    private ImmutableTimeseriesDataSeries(final JsonPointer path,
            final List<TimeseriesDataValue> values,
            final Map<String, JsonValue> tags,
            @Nullable final String unit,
            final long revision) {

        this.path = path;
        this.values = values;
        this.tags = tags;
        this.unit = unit;
        this.revision = revision;
    }

    static TimeseriesDataSeries of(final JsonPointer path,
            final List<TimeseriesDataValue> values,
            final Map<String, JsonValue> tags,
            @Nullable final String unit,
            final long revision) {

        checkNotNull(path, "path");
        checkNotNull(values, "values");
        checkNotNull(tags, "tags");
        if (path.isEmpty()) {
            throw invalid("The path of a series must point at a property, not the Thing root.");
        }
        if (revision < 0) {
            throw invalid("The revision of series <" + path + "> must not be negative but was <" + revision + ">.");
        }
        if (values.isEmpty()) {
            throw invalid("Series <" + path + "> has no data points.");
        }
        final Set<Instant> timestamps = new HashSet<>();
        for (final TimeseriesDataValue value : values) {
            checkNotNull(value, "value");
            if (value.isGap() || !value.getValue().filter(TagValues::isTagValue).isPresent()) {
                throw invalid("The value of series <" + path + "> at <" + value.getTimestamp() +
                        "> must be a string, number or boolean.");
            }
            if (value.getTimestamp().isBefore(Instant.EPOCH)) {
                throw invalid("The timestamp <" + value.getTimestamp() + "> of series <" + path +
                        "> lies before 1970-01-01T00:00:00Z.");
            }
            if (!timestamps.add(value.getTimestamp())) {
                throw invalid("Series <" + path + "> repeats the timestamp <" + value.getTimestamp() + ">.");
            }
        }
        return new ImmutableTimeseriesDataSeries(path,
                Collections.unmodifiableList(new ArrayList<>(values)),
                normalizeTags(path, tags),
                unit,
                revision);
    }

    private static Map<String, JsonValue> normalizeTags(final JsonPointer path, final Map<String, JsonValue> tags) {
        final Map<String, JsonValue> result = new LinkedHashMap<>(tags.size());
        for (final Map.Entry<String, JsonValue> tag : tags.entrySet()) {
            checkNotNull(tag.getKey(), "tag key");
            // Reads match tag keys without a leading slash, and the key becomes a MongoDB field name.
            final String key = tag.getKey().startsWith("/") ? tag.getKey().substring(1) : tag.getKey();
            if (key.isEmpty() || key.contains(".") || key.contains("$") || !isPointer("/" + key)) {
                throw invalid("Tag key <" + tag.getKey() + "> of series <" + path +
                        "> must be a Thing path without '.', '$' or empty segments.");
            }
            if (tag.getValue() == null || !TagValues.isTagValue(tag.getValue())) {
                throw invalid("Tag <" + key + "> of series <" + path + "> must be a string, number or boolean.");
            }
            if (result.put(key, tag.getValue()) != null) {
                throw invalid("Series <" + path + "> repeats the tag <" + key + ">.");
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static boolean isPointer(final String candidate) {
        try {
            JsonPointer.of(candidate);
            return true;
        } catch (final JsonPointerInvalidException e) {
            return false;
        }
    }

    static TimeseriesDataSeries fromJson(final JsonObject jsonObject) {
        checkNotNull(jsonObject, "jsonObject");
        final String rawPath = requireString(jsonObject, FIELD_PATH, "a series");
        if (!isPointer(rawPath)) {
            throw invalid("The path <" + rawPath + "> of a series is not a valid JSON pointer.");
        }
        final JsonPointer path = JsonPointer.of(rawPath);
        final String unit = jsonObject.getValue(FIELD_UNIT)
                .map(value -> {
                    if (!value.isString()) {
                        throw invalid("Expected <unit> of series <" + path + "> to be a string.");
                    }
                    return value.asString();
                })
                .orElse(null);
        final Map<String, JsonValue> tags = new LinkedHashMap<>();
        jsonObject.getValue(FIELD_TAGS).ifPresent(value -> {
            if (!value.isObject() || value.isNull()) {
                throw invalid("Expected <tags> of series <" + path + "> to be a JSON object.");
            }
            for (final JsonField tag : value.asObject()) {
                tags.put(tag.getKeyName(), tag.getValue());
            }
        });
        final long revision = jsonObject.getValue(FIELD_REVISION)
                .map(value -> {
                    if (!value.isLong()) {
                        throw invalid("Expected <revision> of series <" + path + "> to be an integer.");
                    }
                    return value.asLong();
                })
                .orElse(0L);
        final JsonValue data = jsonObject.getValue(FIELD_DATA).orElse(JsonFactory.nullLiteral());
        if (!data.isArray() || data.isNull()) {
            throw invalid("Expected <data> of series <" + path + "> to be a JSON array.");
        }
        final List<TimeseriesDataValue> values = new ArrayList<>(data.asArray().getSize());
        for (final JsonValue entry : data.asArray()) {
            if (!entry.isObject() || entry.isNull()) {
                throw invalid("Expected each data point of series <" + path + "> to be a JSON object.");
            }
            final String t = requireString(entry.asObject(), FIELD_T, "a data point of series <" + path + ">");
            final Instant timestamp;
            try {
                timestamp = Instant.parse(t);
            } catch (final DateTimeParseException e) {
                throw invalid("The timestamp <" + t + "> of series <" + path + "> is not an ISO-8601 instant.");
            }
            final JsonValue v = entry.asObject().getValue(FIELD_V).orElse(JsonFactory.nullLiteral());
            if (!TagValues.isTagValue(v)) {
                throw invalid("The value of series <" + path + "> at <" + timestamp +
                        "> must be a string, number or boolean.");
            }
            values.add(TimeseriesDataValue.of(timestamp, v));
        }
        return of(path, values, tags, unit, revision);
    }

    private static String requireString(final JsonObject jsonObject, final String key, final String owner) {
        final Optional<JsonValue> value = jsonObject.getValue(key);
        if (!value.isPresent()) {
            throw invalid("Missing field <" + key + "> of " + owner + ".");
        }
        if (!value.get().isString()) {
            throw invalid("Expected <" + key + "> of " + owner + " to be a string.");
        }
        return value.get().asString();
    }

    private static TimeseriesDataInvalidException invalid(final String message) {
        return TimeseriesDataInvalidException.newBuilder(message).build();
    }

    @Override
    public JsonPointer getPath() {
        return path;
    }

    @Override
    public List<TimeseriesDataValue> getValues() {
        return values;
    }

    @Override
    public Map<String, JsonValue> getTags() {
        return tags;
    }

    @Override
    public Optional<String> getUnit() {
        return Optional.ofNullable(unit);
    }

    @Override
    public long getRevision() {
        return revision;
    }

    @Override
    public JsonObject toJson() {
        final JsonObjectBuilder builder = JsonFactory.newObjectBuilder()
                .set(TimeseriesDataSeries.JsonFields.PATH, path.toString());
        if (unit != null) {
            builder.set(TimeseriesDataSeries.JsonFields.UNIT, unit);
        }
        if (!tags.isEmpty()) {
            builder.set(TimeseriesDataSeries.JsonFields.TAGS, TagValues.toJson(tags));
        }
        builder.set(TimeseriesDataSeries.JsonFields.REVISION, revision);
        final JsonArrayBuilder data = JsonFactory.newArrayBuilder();
        for (final TimeseriesDataValue value : values) {
            data.add(JsonFactory.newObjectBuilder()
                    .set(FIELD_T, value.getTimestamp().toString())
                    .set(FIELD_V, value.getValue().orElse(JsonFactory.nullLiteral()))
                    .build());
        }
        return builder.set(TimeseriesDataSeries.JsonFields.DATA, data.build()).build();
    }

    @Override
    public boolean equals(@Nullable final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final ImmutableTimeseriesDataSeries that = (ImmutableTimeseriesDataSeries) o;
        return revision == that.revision &&
                Objects.equals(path, that.path) &&
                Objects.equals(values, that.values) &&
                Objects.equals(tags, that.tags) &&
                Objects.equals(unit, that.unit);
    }

    @Override
    public int hashCode() {
        return Objects.hash(path, values, tags, unit, revision);
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " [path=" + path + ", values=" + values + ", tags=" + tags +
                ", unit=" + unit + ", revision=" + revision + "]";
    }
}
