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
package org.eclipse.ditto.timeseries.model.signals.commands;

import static org.eclipse.ditto.base.model.common.ConditionChecker.checkNotNull;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

import javax.annotation.Nullable;
import javax.annotation.concurrent.Immutable;

import org.eclipse.ditto.base.model.entity.id.WithEntityId;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.json.FieldType;
import org.eclipse.ditto.base.model.json.JsonParsableCommand;
import org.eclipse.ditto.base.model.json.JsonSchemaVersion;
import org.eclipse.ditto.base.model.signals.FeatureToggle;
import org.eclipse.ditto.base.model.signals.commands.AbstractCommand;
import org.eclipse.ditto.base.model.signals.commands.CommandJsonDeserializer;
import org.eclipse.ditto.json.JsonArray;
import org.eclipse.ditto.json.JsonArrayBuilder;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonField;
import org.eclipse.ditto.json.JsonFieldDefinition;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonObjectBuilder;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.model.TimeseriesDataInvalidException;
import org.eclipse.ditto.timeseries.model.TimeseriesDataSeries;
import org.eclipse.ditto.timeseries.model.TimeseriesDataValue;

/**
 * Command to record data points of one Thing with their own timestamps, independent of the Thing's current
 * state, for example late measurements. The data points are added: a point already recorded for the same path
 * and time is not replaced, both are stored.
 *
 * @since 4.0.0
 */
@Immutable
@JsonParsableCommand(typePrefix = TimeseriesCommand.TYPE_PREFIX, name = ModifyTimeseriesData.NAME)
public final class ModifyTimeseriesData extends AbstractCommand<ModifyTimeseriesData>
        implements TimeseriesCommand<ModifyTimeseriesData>, WithEntityId {

    /**
     * Name of the {@code ModifyTimeseriesData} command.
     */
    public static final String NAME = "modifyTimeseriesData";

    /**
     * Type of this command.
     */
    public static final String TYPE = TYPE_PREFIX + NAME;

    private static final int MAX_DATA_POINTS = 1000;

    private static final JsonFieldDefinition<JsonArray> JSON_SERIES =
            JsonFactory.newJsonArrayFieldDefinition("series", FieldType.REGULAR, JsonSchemaVersion.V_2);

    private final ThingId thingId;
    private final List<TimeseriesDataSeries> series;

    private ModifyTimeseriesData(final ThingId thingId, final List<TimeseriesDataSeries> series,
            final DittoHeaders dittoHeaders) {

        super(TYPE, FeatureToggle.checkTimeseriesFeatureEnabled(TYPE, dittoHeaders));
        this.thingId = thingId;
        this.series = series;
    }

    /**
     * Returns a new {@code ModifyTimeseriesData} command.
     *
     * @param thingId the Thing the data belongs to.
     * @param series the series, at least one, with at most 1000 data points in total and no timestamp repeated
     * for the same path.
     * @param dittoHeaders the headers of the command.
     * @return the command.
     * @throws NullPointerException if any argument is {@code null}.
     * @throws TimeseriesDataInvalidException if {@code series} violates the constraints above.
     */
    public static ModifyTimeseriesData of(final ThingId thingId, final List<TimeseriesDataSeries> series,
            final DittoHeaders dittoHeaders) {

        checkNotNull(thingId, "thingId");
        checkNotNull(series, "series");
        checkNotNull(dittoHeaders, "dittoHeaders");
        if (series.isEmpty()) {
            throw invalid("No series to record.", dittoHeaders);
        }
        int dataPoints = 0;
        final Set<String> pathsAndTimes = new HashSet<>();
        for (final TimeseriesDataSeries oneSeries : series) {
            checkNotNull(oneSeries, "series entry");
            dataPoints += oneSeries.getValues().size();
            for (final TimeseriesDataValue value : oneSeries.getValues()) {
                final Instant timestamp = value.getTimestamp();
                if (!pathsAndTimes.add(oneSeries.getPath() + "@" + timestamp)) {
                    throw invalid("The path <" + oneSeries.getPath() + "> repeats the timestamp <" + timestamp + ">.",
                            dittoHeaders);
                }
            }
        }
        if (dataPoints > MAX_DATA_POINTS) {
            throw invalid("<" + dataPoints + "> data points exceed the maximum of <" + MAX_DATA_POINTS +
                    "> per request.", dittoHeaders);
        }
        return new ModifyTimeseriesData(thingId, Collections.unmodifiableList(new ArrayList<>(series)),
                dittoHeaders);
    }

    /**
     * Creates a {@code ModifyTimeseriesData} from its JSON representation.
     *
     * @param jsonObject the JSON object.
     * @param dittoHeaders the headers of the command.
     * @return the parsed command.
     * @throws NullPointerException if any argument is {@code null}.
     * @throws org.eclipse.ditto.json.JsonMissingFieldException if a required field is missing.
     * @throws TimeseriesDataInvalidException if the series are invalid.
     */
    public static ModifyTimeseriesData fromJson(final JsonObject jsonObject, final DittoHeaders dittoHeaders) {
        return new CommandJsonDeserializer<ModifyTimeseriesData>(TYPE, jsonObject).deserialize(() -> {
            final ThingId thingId = ThingId.of(jsonObject.getValueOrThrow(TimeseriesCommand.JsonFields.JSON_THING_ID));
            return of(thingId, seriesFromJson(jsonObject.getValueOrThrow(JSON_SERIES), dittoHeaders), dittoHeaders);
        });
    }

    /**
     * Parses the series of a {@code ModifyTimeseriesData} from their JSON form, the body of the HTTP request.
     *
     * @param jsonArray the JSON array of series.
     * @param dittoHeaders the headers to attach to a thrown exception.
     * @return the series.
     * @throws NullPointerException if any argument is {@code null}.
     * @throws TimeseriesDataInvalidException if an entry is not a valid series.
     */
    public static List<TimeseriesDataSeries> seriesFromJson(final JsonArray jsonArray,
            final DittoHeaders dittoHeaders) {

        checkNotNull(jsonArray, "jsonArray");
        checkNotNull(dittoHeaders, "dittoHeaders");
        final List<TimeseriesDataSeries> result = new ArrayList<>(jsonArray.getSize());
        for (final JsonValue entry : jsonArray) {
            if (!entry.isObject() || entry.isNull()) {
                throw invalid("Expected each series to be a JSON object.", dittoHeaders);
            }
            try {
                result.add(TimeseriesDataSeries.fromJson(entry.asObject()));
            } catch (final TimeseriesDataInvalidException e) {
                throw e.setDittoHeaders(dittoHeaders);
            }
        }
        return result;
    }

    private static TimeseriesDataInvalidException invalid(final String message, final DittoHeaders dittoHeaders) {
        return TimeseriesDataInvalidException.newBuilder(message).dittoHeaders(dittoHeaders).build();
    }

    /**
     * @return the series to record; the list is unmodifiable.
     */
    public List<TimeseriesDataSeries> getSeries() {
        return series;
    }

    @Override
    public String getTypePrefix() {
        return TYPE_PREFIX;
    }

    @Override
    public ThingId getEntityId() {
        return thingId;
    }

    @Override
    public JsonPointer getResourcePath() {
        return JsonPointer.empty();
    }

    @Override
    public Category getCategory() {
        return Category.MODIFY;
    }

    @Override
    public ModifyTimeseriesData setDittoHeaders(final DittoHeaders dittoHeaders) {
        return new ModifyTimeseriesData(thingId, series, dittoHeaders);
    }

    @Override
    protected void appendPayload(final JsonObjectBuilder jsonObjectBuilder,
            final JsonSchemaVersion schemaVersion,
            final Predicate<JsonField> thePredicate) {

        final Predicate<JsonField> predicate = schemaVersion.and(thePredicate);
        jsonObjectBuilder.set(TimeseriesCommand.JsonFields.JSON_THING_ID, thingId.toString(), predicate);
        final JsonArrayBuilder seriesBuilder = JsonFactory.newArrayBuilder();
        for (final TimeseriesDataSeries oneSeries : series) {
            seriesBuilder.add(oneSeries.toJson());
        }
        jsonObjectBuilder.set(JSON_SERIES, seriesBuilder.build(), predicate);
    }

    @Override
    protected boolean canEqual(@Nullable final Object other) {
        return other instanceof ModifyTimeseriesData;
    }

    @Override
    public boolean equals(@Nullable final Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj == null || getClass() != obj.getClass()) {
            return false;
        }
        final ModifyTimeseriesData that = (ModifyTimeseriesData) obj;
        return that.canEqual(this) &&
                Objects.equals(thingId, that.thingId) &&
                Objects.equals(series, that.series) &&
                super.equals(that);
    }

    @Override
    public int hashCode() {
        return Objects.hash(super.hashCode(), thingId, series);
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " [" + super.toString() + ", thingId=" + thingId +
                ", series=" + series + "]";
    }
}
