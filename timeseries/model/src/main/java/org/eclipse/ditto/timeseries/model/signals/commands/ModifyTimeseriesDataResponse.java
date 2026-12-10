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

import java.util.Objects;
import java.util.function.Predicate;

import javax.annotation.Nullable;
import javax.annotation.concurrent.Immutable;

import org.eclipse.ditto.base.model.common.HttpStatus;
import org.eclipse.ditto.base.model.entity.id.WithEntityId;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.json.JsonParsableCommandResponse;
import org.eclipse.ditto.base.model.json.JsonSchemaVersion;
import org.eclipse.ditto.base.model.signals.WithOptionalEntity;
import org.eclipse.ditto.base.model.signals.commands.AbstractCommandResponse;
import org.eclipse.ditto.json.JsonField;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonObjectBuilder;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.things.model.ThingId;

/**
 * Response to {@link ModifyTimeseriesData}: all data points were recorded.
 *
 * @since 4.0.0
 */
@Immutable
@JsonParsableCommandResponse(type = ModifyTimeseriesDataResponse.TYPE)
public final class ModifyTimeseriesDataResponse
        extends AbstractCommandResponse<ModifyTimeseriesDataResponse>
        implements TimeseriesCommandResponse<ModifyTimeseriesDataResponse>, WithEntityId,
        WithOptionalEntity<ModifyTimeseriesDataResponse> {

    /**
     * Type of this response.
     */
    public static final String TYPE = TimeseriesCommandResponse.TYPE_PREFIX + ModifyTimeseriesData.NAME;

    private final ThingId thingId;

    private ModifyTimeseriesDataResponse(final ThingId thingId, final DittoHeaders dittoHeaders) {
        super(TYPE, HttpStatus.NO_CONTENT, dittoHeaders);
        this.thingId = thingId;
    }

    /**
     * Returns a new {@code ModifyTimeseriesDataResponse}.
     *
     * @param thingId the Thing the data points were written for.
     * @param dittoHeaders the headers of the response.
     * @return the response.
     * @throws NullPointerException if any argument is {@code null}.
     */
    public static ModifyTimeseriesDataResponse of(final ThingId thingId, final DittoHeaders dittoHeaders) {
        checkNotNull(thingId, "thingId");
        checkNotNull(dittoHeaders, "dittoHeaders");
        return new ModifyTimeseriesDataResponse(thingId, dittoHeaders);
    }

    /**
     * Parses a {@code ModifyTimeseriesDataResponse} from JSON.
     *
     * @param jsonObject the JSON object.
     * @param dittoHeaders the headers of the response.
     * @return the parsed response.
     * @throws NullPointerException if any argument is {@code null}.
     * @throws org.eclipse.ditto.json.JsonMissingFieldException if the thing ID is missing.
     */
    public static ModifyTimeseriesDataResponse fromJson(final JsonObject jsonObject,
            final DittoHeaders dittoHeaders) {

        checkNotNull(jsonObject, "jsonObject");
        return of(ThingId.of(jsonObject.getValueOrThrow(TimeseriesCommand.JsonFields.JSON_THING_ID)), dittoHeaders);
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
    public ModifyTimeseriesDataResponse setEntity(final JsonValue entity) {
        return this;
    }

    @Override
    public ModifyTimeseriesDataResponse setDittoHeaders(final DittoHeaders dittoHeaders) {
        return of(thingId, dittoHeaders);
    }

    @Override
    protected void appendPayload(final JsonObjectBuilder jsonObjectBuilder,
            final JsonSchemaVersion schemaVersion,
            final Predicate<JsonField> thePredicate) {

        jsonObjectBuilder.set(TimeseriesCommand.JsonFields.JSON_THING_ID, thingId.toString(),
                schemaVersion.and(thePredicate));
    }

    @Override
    protected boolean canEqual(@Nullable final Object other) {
        return other instanceof ModifyTimeseriesDataResponse;
    }

    @Override
    public boolean equals(@Nullable final Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj == null || getClass() != obj.getClass()) {
            return false;
        }
        final ModifyTimeseriesDataResponse that = (ModifyTimeseriesDataResponse) obj;
        return that.canEqual(this) && Objects.equals(thingId, that.thingId) && super.equals(that);
    }

    @Override
    public int hashCode() {
        return Objects.hash(super.hashCode(), thingId);
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " [" + super.toString() + ", thingId=" + thingId + "]";
    }
}
