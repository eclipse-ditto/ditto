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

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

import javax.annotation.Nullable;

import org.eclipse.ditto.base.model.json.FieldType;
import org.eclipse.ditto.base.model.json.JsonSchemaVersion;
import org.eclipse.ditto.base.model.json.Jsonifiable;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonFieldDefinition;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;

/**
 * Parsed representation of a {@code ditto:timeseries} extension annotation declared on a WoT
 * property in a ThingModel.
 * <p>
 * Tag values are stored verbatim as declared in the WoT model — placeholder expressions like
 * {@code "{{ thing-json:attributes/building }}"} are not resolved here; that happens at ingestion
 * time, on the Things-service side, against the live Thing JSON.
 *
 * @since 4.0.0
 */
public interface WotTimeseriesAnnotation extends Jsonifiable<JsonObject> {

    /**
     * The local (un-prefixed) name of the WoT extension term under which this annotation lives in
     * a property schema. The actual key is {@code <prefix>:timeseries}, where {@code <prefix>} is
     * whatever the ThingModel's {@code @context} binds the Ditto WoT extension IRI to.
     */
    String EXTENSION_LOCAL_NAME = "timeseries";

    /**
     * The WoT extension key under the conventional {@code ditto} prefix. Use
     * {@link #findInProperty(org.eclipse.ditto.json.JsonObject, CharSequence)} with a prefix
     * resolved from the model's {@code @context} when the prefix may differ.
     */
    String EXTENSION_KEY = "ditto:" + EXTENSION_LOCAL_NAME;

    /**
     * Returns a new {@code WotTimeseriesAnnotation}.
     *
     * @param ingest the ingestion mode.
     * @param tags the declared tag map (keys to placeholder or constant string values). Must not
     * be {@code null}; may be empty.
     * @return the new annotation.
     * @throws NullPointerException if any argument is {@code null}.
     */
    static WotTimeseriesAnnotation of(final Ingest ingest, final Map<String, String> tags) {
        return ImmutableWotTimeseriesAnnotation.of(ingest, null, null, tags, null);
    }

    /**
     * Returns a new {@code WotTimeseriesAnnotation} whose data points take their time from a field of the Thing.
     *
     * @param ingest the ingestion mode.
     * @param tags the declared tag map. Must not be {@code null}; may be empty.
     * @param time the path of the field holding the measurement time, see {@link #getTime()}, or {@code null} to
     * timestamp data points with the time of the event.
     * @return the new annotation.
     * @throws NullPointerException if {@code ingest} or {@code tags} is {@code null}.
     * @throws org.eclipse.ditto.base.model.exceptions.DittoJsonException if {@code time} is no valid path.
     */
    static WotTimeseriesAnnotation of(final Ingest ingest, final Map<String, String> tags,
            @Nullable final String time) {
        return ImmutableWotTimeseriesAnnotation.of(ingest, null, null, tags, time);
    }

    /**
     * Returns a new {@code WotTimeseriesAnnotation}.
     *
     * @param ingest the ingestion mode.
     * @param ingestInterval the interval, see {@link #getIngestInterval()}, or {@code null} to store every value.
     * Only allowed with {@link Ingest#ALL}.
     * @param retention how long the data points are kept, see {@link #getRetention()}, or {@code null} for the
     * retention of the namespace.
     * @param tags the declared tag map. Must not be {@code null}; may be empty.
     * @param time the path of the field holding the measurement time, see {@link #getTime()}, or {@code null} to
     * timestamp data points with the time of the event.
     * @return the new annotation.
     * @throws NullPointerException if {@code ingest} or {@code tags} is {@code null}.
     * @throws IllegalArgumentException if {@code ingestInterval} or {@code retention} is not a positive number of
     * whole seconds, or {@code ingestInterval} is given with {@link Ingest#NONE}.
     * @throws org.eclipse.ditto.base.model.exceptions.DittoJsonException if {@code time} is no valid path.
     */
    static WotTimeseriesAnnotation of(final Ingest ingest, @Nullable final Duration ingestInterval,
            @Nullable final Duration retention, final Map<String, String> tags, @Nullable final String time) {
        return ImmutableWotTimeseriesAnnotation.of(ingest, ingestInterval, retention, tags, time);
    }

    /**
     * Parses a {@code WotTimeseriesAnnotation} from the JSON object value of a {@code
     * ditto:timeseries} extension entry.
     *
     * @param jsonObject the JSON object that is the value of {@code ditto:timeseries}.
     * @return the parsed annotation.
     * @throws NullPointerException if {@code jsonObject} is {@code null}.
     * @throws org.eclipse.ditto.json.JsonMissingFieldException if {@code ingest} is missing.
     * @throws org.eclipse.ditto.json.JsonParseException if {@code ingest} is neither {@code ALL}, {@code NONE} nor an
     * interval such as {@code 6h}, a tag value is not a JSON string, or {@code time} is no valid path.
     */
    static WotTimeseriesAnnotation fromJson(final JsonObject jsonObject) {
        return ImmutableWotTimeseriesAnnotation.fromJson(jsonObject);
    }

    /**
     * Convenience: extract the {@code ditto:timeseries} annotation from the JSON of a WoT property
     * (i.e. the value at {@code properties.<name>}). Returns empty when the property has no
     * {@code ditto:timeseries} declaration.
     *
     * @param propertySchema the WoT property schema JSON.
     * @return the parsed annotation, or empty.
     * @throws NullPointerException if {@code propertySchema} is {@code null}.
     */
    static Optional<WotTimeseriesAnnotation> findInProperty(final JsonObject propertySchema) {
        return ImmutableWotTimeseriesAnnotation.findInProperty(propertySchema, EXTENSION_KEY);
    }

    /**
     * Like {@link #findInProperty(JsonObject)}, but reads the annotation under an explicit
     * extension key. Use this with a key built from the prefix the ThingModel's {@code @context}
     * binds the Ditto WoT extension to (e.g. {@code "ditto:timeseries"}), so models that alias the
     * extension to a non-default prefix still resolve.
     *
     * @param propertySchema the WoT property schema JSON.
     * @param extensionKey the fully-qualified extension key to look up.
     * @return the parsed annotation, or empty.
     * @throws NullPointerException if any argument is {@code null}.
     */
    static Optional<WotTimeseriesAnnotation> findInProperty(final JsonObject propertySchema,
            final CharSequence extensionKey) {
        return ImmutableWotTimeseriesAnnotation.findInProperty(propertySchema, extensionKey);
    }

    /**
     * @return the ingestion mode declared by this annotation; {@link Ingest#ALL} when {@code ingest} declares an
     * interval.
     */
    Ingest getIngest();

    /**
     * @return the interval declared as {@code ingest}, e.g. {@code 6h}: of all values whose time falls into one
     * window of this length, aligned like the buckets of a read with that step in UTC, only the first stored one is
     * kept. Empty when every value is stored.
     */
    Optional<Duration> getIngestInterval();

    /**
     * @return how long the data points of the property are kept, e.g. {@code 3650d}; empty to keep them as long as
     * the retention of their namespace. The storage may round it up to one of its retention tiers.
     */
    Optional<Duration> getRetention();

    /**
     * @return the declared tag map, keyed by tag name. Always non-null; may be empty. The returned
     * map is unmodifiable.
     */
    Map<String, String> getTags();

    /**
     * @return the declared path of the field holding the measurement time of the data points; empty when they take
     * the time of the event. The field lies below {@code attributes} or {@code features/<id>/properties}. The path
     * is either from the Thing root, where a segment {@code {{ feature:id }}} stands for the feature holding the
     * value, e.g. {@code features/{{ feature:id }}/properties/status/updatedAt}, or relative to the annotated
     * property, starting with {@code ../}, e.g. {@code ../updatedAt} for a sibling of the annotated property.
     */
    Optional<String> getTime();

    /**
     * Resolves {@link #getTime()} for one Thing.
     *
     * @param featureId the ID of the feature holding the value, replacing {@code {{ feature:id }}}.
     * @param annotatedPropertyPath the path of the annotated property from the Thing root, e.g.
     * {@code /features/env/properties/status/temperature}, which a relative time is resolved against.
     * @return the path of the field holding the measurement time from the Thing root; empty without a declared time.
     * @throws NullPointerException if any argument is {@code null}.
     * @throws IllegalArgumentException if a relative time leads above the Thing root or to a field not below
     * {@code attributes} or {@code features/<id>/properties}.
     */
    Optional<JsonPointer> resolveTimePath(CharSequence featureId, JsonPointer annotatedPropertyPath);

    /**
     * @return {@code true} when {@link #getIngest()} is {@link Ingest#ALL}; {@code false}
     * otherwise (i.e. {@link Ingest#NONE}).
     */
    default boolean isIngestEnabled() {
        return getIngest() == Ingest.ALL;
    }

    @Override
    default JsonSchemaVersion[] getSupportedSchemaVersions() {
        return new JsonSchemaVersion[] {JsonSchemaVersion.V_2};
    }

    /**
     * JSON field definitions for {@link WotTimeseriesAnnotation}.
     */
    final class JsonFields {

        /**
         * The ingest-mode token ({@code "ALL"}, {@code "NONE"}) or an interval such as {@code "6h"}.
         */
        public static final JsonFieldDefinition<String> INGEST =
                JsonFactory.newStringFieldDefinition("ingest", FieldType.REGULAR, JsonSchemaVersion.V_2);

        /**
         * The tag map. Optional; absent or empty means no declared tags.
         */
        public static final JsonFieldDefinition<JsonObject> TAGS =
                JsonFactory.newJsonObjectFieldDefinition("tags", FieldType.REGULAR, JsonSchemaVersion.V_2);

        /**
         * How long the data points are kept, see {@link #getRetention()}. Optional; absent means the retention of
         * the namespace.
         */
        public static final JsonFieldDefinition<String> RETENTION =
                JsonFactory.newStringFieldDefinition("retention", FieldType.REGULAR, JsonSchemaVersion.V_2);

        /**
         * The path of the field holding the measurement time, see {@link #getTime()}.
         * Optional; absent means the time of the event.
         */
        public static final JsonFieldDefinition<String> TIME =
                JsonFactory.newStringFieldDefinition("time", FieldType.REGULAR, JsonSchemaVersion.V_2);

        private JsonFields() {
            throw new AssertionError();
        }
    }
}
