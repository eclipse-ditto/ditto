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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

import javax.annotation.Nullable;
import javax.annotation.concurrent.Immutable;

import org.eclipse.ditto.base.model.exceptions.DittoJsonException;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonField;
import org.eclipse.ditto.json.JsonKey;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonObjectBuilder;
import org.eclipse.ditto.json.JsonParseException;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;

/**
 * An immutable implementation of {@link WotTimeseriesAnnotation}.
 */
@Immutable
final class ImmutableWotTimeseriesAnnotation implements WotTimeseriesAnnotation {

    private static final String PARENT = "..";
    private static final Pattern FEATURE_ID_PLACEHOLDER = Pattern.compile("\\{\\{\\s*feature:id\\s*}}");
    private static final String ATTRIBUTES = "attributes";
    private static final String FEATURES = "features";
    private static final String PROPERTIES = "properties";

    private final Ingest ingest;
    private final Map<String, String> tags;
    @Nullable private final String time;

    private ImmutableWotTimeseriesAnnotation(final Ingest ingest, final Map<String, String> tags,
            @Nullable final String time) {
        this.ingest = ingest;
        this.tags = tags;
        this.time = time;
    }

    static WotTimeseriesAnnotation of(final Ingest ingest, final Map<String, String> tags,
            @Nullable final String time) {
        checkNotNull(ingest, "ingest");
        checkNotNull(tags, "tags");
        return new ImmutableWotTimeseriesAnnotation(
                ingest,
                Collections.unmodifiableMap(new LinkedHashMap<>(tags)),
                time == null ? null : checkTime(JsonValue.of(time)));
    }

    static WotTimeseriesAnnotation fromJson(final JsonObject jsonObject) {
        checkNotNull(jsonObject, "jsonObject");

        final String rawIngest = jsonObject.getValueOrThrow(JsonFields.INGEST);
        final Ingest ingest = Ingest.forName(rawIngest)
                .orElseThrow(() -> new DittoJsonException(JsonParseException.newBuilder()
                        .message("Field <" + JsonFields.INGEST.getPointer() +
                                "> has an unknown value: <" + rawIngest + ">.")
                        .description("Expected one of: ALL, NONE.")
                        .build()));

        final Map<String, String> tags = jsonObject.getValue(JsonFields.TAGS)
                .map(ImmutableWotTimeseriesAnnotation::tagsFromJson)
                .orElseGet(Collections::emptyMap);

        final String time = jsonObject.getValue(JsonFields.TIME.getPointer())
                .map(ImmutableWotTimeseriesAnnotation::checkTime)
                .orElse(null);

        return new ImmutableWotTimeseriesAnnotation(
                ingest, Collections.unmodifiableMap(new LinkedHashMap<>(tags)), time);
    }

    static Optional<WotTimeseriesAnnotation> findInProperty(final JsonObject propertySchema,
            final CharSequence extensionKey) {
        checkNotNull(propertySchema, "propertySchema");
        checkNotNull(extensionKey, "extensionKey");
        return propertySchema.getValue(extensionKey.toString())
                .filter(JsonValue::isObject)
                .map(JsonValue::asObject)
                .map(ImmutableWotTimeseriesAnnotation::fromJson);
    }

    private static String checkTime(final JsonValue time) {
        if (time.isString() && isValidTime(time.asString())) {
            return time.asString();
        }
        throw new DittoJsonException(JsonParseException.newBuilder()
                .message("Field <" + JsonFields.TIME.getPointer() + "> has an invalid value: <" + time + ">.")
                .description("Expected a path to a field below \"attributes\" or \"features/<id>/properties\", " +
                        "either from the Thing root, e.g. \"features/{{ feature:id }}/properties/status/updatedAt\", " +
                        "or relative to the annotated property, e.g. \"../updatedAt\".")
                .build());
    }

    private static boolean isValidTime(final String time) {
        final List<String> segments = segments(time);
        final int parents = parentCount(segments);
        if (parents == segments.size() || parents > 0 && time.startsWith("/") ||
                parents == 0 && !isTimeLocation(segments)) {
            return false;
        }
        for (final String segment : segments.subList(parents, segments.size())) {
            if (segment.isEmpty() || ".".equals(segment) || PARENT.equals(segment) ||
                    segment.contains("{") && !FEATURE_ID_PLACEHOLDER.matcher(segment).matches()) {
                return false;
            }
        }
        return true;
    }

    private static boolean isTimeLocation(final List<String> segments) {
        final int size = segments.size();
        return ATTRIBUTES.equals(segments.get(0)) && size > 1 ||
                FEATURES.equals(segments.get(0)) && size > 3 && PROPERTIES.equals(segments.get(2));
    }

    private static List<String> segments(final String time) {
        return Arrays.asList((time.startsWith("/") ? time.substring(1) : time).split("/", -1));
    }

    private static int parentCount(final List<String> segments) {
        int parents = 0;
        while (parents < segments.size() && PARENT.equals(segments.get(parents))) {
            parents++;
        }
        return parents;
    }

    private static Map<String, String> tagsFromJson(final JsonObject tagsJson) {
        final Map<String, String> result = new LinkedHashMap<>(tagsJson.getSize());
        for (final JsonField field : tagsJson) {
            final JsonValue value = field.getValue();
            if (!value.isString()) {
                throw new DittoJsonException(JsonParseException.newBuilder()
                        .message("Tag value for key <" + field.getKeyName() +
                                "> must be a JSON string.")
                        .build());
            }
            result.put(field.getKeyName(), value.asString());
        }
        return result;
    }

    @Override
    public Ingest getIngest() {
        return ingest;
    }

    @Override
    public Map<String, String> getTags() {
        return tags;
    }

    @Override
    public Optional<String> getTime() {
        return Optional.ofNullable(time);
    }

    @Override
    public Optional<JsonPointer> resolveTimePath(final CharSequence featureId,
            final JsonPointer annotatedPropertyPath) {

        checkNotNull(featureId, "featureId");
        checkNotNull(annotatedPropertyPath, "annotatedPropertyPath");
        if (time == null) {
            return Optional.empty();
        }
        final List<String> segments = segments(time);
        final int parents = parentCount(segments);
        if (parents > annotatedPropertyPath.getLevelCount()) {
            throw new IllegalArgumentException("The time <" + time + "> leads above the Thing from <" +
                    annotatedPropertyPath + ">.");
        }
        JsonPointer path = parents == 0 ? JsonPointer.empty() : annotatedPropertyPath;
        for (int i = 0; i < parents; i++) {
            path = path.cutLeaf();
        }
        for (final String segment : segments.subList(parents, segments.size())) {
            path = path.addLeaf(JsonKey.of(FEATURE_ID_PLACEHOLDER.matcher(segment).matches()
                    ? featureId.toString() : segment));
        }
        final List<String> resolved = new ArrayList<>(path.getLevelCount());
        path.forEach(key -> resolved.add(key.toString()));
        if (!isTimeLocation(resolved)) {
            throw new IllegalArgumentException("The time <" + time + "> resolves to <" + path + "> from <" +
                    annotatedPropertyPath + ">, which is not below \"attributes\" or \"features/<id>/properties\".");
        }
        return Optional.of(path);
    }

    @Override
    public JsonObject toJson() {
        final JsonObjectBuilder builder = JsonFactory.newObjectBuilder()
                .set(JsonFields.INGEST, ingest.getName());

        if (!tags.isEmpty()) {
            final JsonObjectBuilder tagsBuilder = JsonFactory.newObjectBuilder();
            for (final Map.Entry<String, String> entry : tags.entrySet()) {
                tagsBuilder.set(JsonKey.of(entry.getKey()), entry.getValue());
            }
            builder.set(JsonFields.TAGS, tagsBuilder.build());
        }
        if (time != null) {
            builder.set(JsonFields.TIME, time);
        }

        return builder.build();
    }

    @Override
    public boolean equals(@Nullable final Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ImmutableWotTimeseriesAnnotation)) {
            return false;
        }
        final ImmutableWotTimeseriesAnnotation that = (ImmutableWotTimeseriesAnnotation) o;
        return ingest == that.ingest && Objects.equals(tags, that.tags) && Objects.equals(time, that.time);
    }

    @Override
    public int hashCode() {
        return Objects.hash(ingest, tags, time);
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " [" +
                "ingest=" + ingest +
                ", tags=" + tags +
                ", time=" + time +
                "]";
    }
}
