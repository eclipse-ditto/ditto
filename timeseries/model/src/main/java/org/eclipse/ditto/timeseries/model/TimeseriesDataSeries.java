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

import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.annotation.Nullable;

import org.eclipse.ditto.base.model.json.FieldType;
import org.eclipse.ditto.base.model.json.JsonSchemaVersion;
import org.eclipse.ditto.base.model.json.Jsonifiable;
import org.eclipse.ditto.json.JsonArray;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonFieldDefinition;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;

/**
 * Data points of one property of a Thing, sent to be recorded with their own timestamps.
 * <p>
 * Its JSON form is the one of a series in a timeseries read response:
 * {@code {"path": "...", "unit": "...", "tags": {...}, "revision": 0, "data": [{"t": "...", "v": ...}]}}.
 *
 * @since 4.0.0
 */
public interface TimeseriesDataSeries extends Jsonifiable<JsonObject> {

    /**
     * Returns a new series.
     *
     * @param path the JSON pointer of the property, relative to the Thing root; not the root itself.
     * @param values the data points, at least one, each with a string, number or boolean value and a distinct
     * timestamp not before 1970-01-01T00:00:00Z.
     * @param tags the tags recorded with every data point, keyed by the Thing path of the field they record; a
     * leading slash of a key is removed.
     * @param unit the unit recorded with every data point, or {@code null}.
     * @param revision the revision recorded with every data point, not negative.
     * @return the series.
     * @throws NullPointerException if any argument but {@code unit} is {@code null}.
     * @throws TimeseriesDataInvalidException if an argument violates the constraints above.
     */
    static TimeseriesDataSeries of(final JsonPointer path,
            final List<TimeseriesDataValue> values,
            final Map<String, JsonValue> tags,
            @Nullable final String unit,
            final long revision) {

        return ImmutableTimeseriesDataSeries.of(path, values, tags, unit, revision);
    }

    /**
     * Parses a series from its JSON form.
     *
     * @param jsonObject the JSON object.
     * @return the series.
     * @throws NullPointerException if {@code jsonObject} is {@code null}.
     * @throws TimeseriesDataInvalidException if a field is missing, has the wrong type or violates the
     * constraints of {@link #of(JsonPointer, List, Map, String, long)}.
     */
    static TimeseriesDataSeries fromJson(final JsonObject jsonObject) {
        return ImmutableTimeseriesDataSeries.fromJson(jsonObject);
    }

    /**
     * @return the JSON pointer of the property.
     */
    JsonPointer getPath();

    /**
     * @return the data points in the order given; the list is unmodifiable.
     */
    List<TimeseriesDataValue> getValues();

    /**
     * @return the tags recorded with every data point; the map is unmodifiable.
     */
    Map<String, JsonValue> getTags();

    /**
     * @return the unit recorded with every data point, if any.
     */
    Optional<String> getUnit();

    /**
     * @return the revision recorded with every data point.
     */
    long getRevision();

    /**
     * JSON fields of a {@code TimeseriesDataSeries}.
     */
    final class JsonFields {

        /**
         * The JSON pointer of the property.
         */
        public static final JsonFieldDefinition<String> PATH =
                JsonFactory.newStringFieldDefinition("path", FieldType.REGULAR, JsonSchemaVersion.V_2);

        /**
         * The unit recorded with every data point.
         */
        public static final JsonFieldDefinition<String> UNIT =
                JsonFactory.newStringFieldDefinition("unit", FieldType.REGULAR, JsonSchemaVersion.V_2);

        /**
         * The tags recorded with every data point.
         */
        public static final JsonFieldDefinition<JsonObject> TAGS =
                JsonFactory.newJsonObjectFieldDefinition("tags", FieldType.REGULAR, JsonSchemaVersion.V_2);

        /**
         * The revision recorded with every data point.
         */
        public static final JsonFieldDefinition<Long> REVISION =
                JsonFactory.newLongFieldDefinition("revision", FieldType.REGULAR, JsonSchemaVersion.V_2);

        /**
         * The data points, each with {@code t} and {@code v}.
         */
        public static final JsonFieldDefinition<JsonArray> DATA =
                JsonFactory.newJsonArrayFieldDefinition("data", FieldType.REGULAR, JsonSchemaVersion.V_2);

        private JsonFields() {
            throw new AssertionError();
        }
    }
}
