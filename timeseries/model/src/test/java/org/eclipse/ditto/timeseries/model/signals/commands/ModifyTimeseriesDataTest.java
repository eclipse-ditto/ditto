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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.signals.commands.Command;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonMissingFieldException;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.model.TimeseriesDataInvalidException;
import org.eclipse.ditto.timeseries.model.TimeseriesDataSeries;
import org.eclipse.ditto.timeseries.model.TimeseriesDataValue;
import org.junit.Test;

import nl.jqno.equalsverifier.EqualsVerifier;

/**
 * Unit tests for {@link ModifyTimeseriesData}.
 */
public final class ModifyTimeseriesDataTest {

    private static final ThingId THING_ID = ThingId.of("org.eclipse.ditto", "meter-1");
    private static final JsonPointer PATH = JsonPointer.of("/features/meter/properties/actual");
    private static final JsonPointer OTHER_PATH = JsonPointer.of("/features/meter/properties/lastMonth");
    private static final DittoHeaders HEADERS = DittoHeaders.newBuilder().correlationId("cid").build();

    private static TimeseriesDataSeries series(final JsonPointer path, final String... times) {
        final List<TimeseriesDataValue> values = new ArrayList<>();
        for (int i = 0; i < times.length; i++) {
            values.add(TimeseriesDataValue.of(Instant.parse(times[i]), JsonValue.of(i)));
        }
        return TimeseriesDataSeries.of(path, values, Collections.<String, JsonValue>emptyMap(), null, 0L);
    }

    @Test
    public void testHashCodeAndEquals() {
        EqualsVerifier.forClass(ModifyTimeseriesData.class)
                .withRedefinedSuperclass()
                .verify();
    }

    @Test
    public void typeAndCategory() {
        final ModifyTimeseriesData underTest = ModifyTimeseriesData.of(THING_ID,
                Collections.singletonList(series(PATH, "2026-10-31T23:59:59Z")), HEADERS);

        assertThat(ModifyTimeseriesData.TYPE).isEqualTo("timeseries.commands:modifyTimeseriesData");
        assertThat(underTest.getCategory()).isEqualTo(Command.Category.MODIFY);
        assertThat(underTest.getResourceType()).isEqualTo("thing");
        assertThat((Object) underTest.getResourcePath()).isEqualTo(JsonPointer.empty());
        assertThat((Object) underTest.getEntityId()).isEqualTo(THING_ID);
    }

    @Test
    public void jsonRoundTripPreservesSeries() {
        final ModifyTimeseriesData original = ModifyTimeseriesData.of(THING_ID,
                Arrays.asList(series(PATH, "2026-10-31T23:59:59Z", "2026-11-30T23:59:59Z"),
                        series(OTHER_PATH, "2026-11-30T23:59:59Z")),
                HEADERS);

        final ModifyTimeseriesData parsed = ModifyTimeseriesData.fromJson(original.toJson(), HEADERS);

        assertThat(parsed).isEqualTo(original);
        assertThat(parsed.getSeries()).hasSize(2);
    }

    @Test
    public void setDittoHeadersKeepsSeries() {
        final ModifyTimeseriesData underTest = ModifyTimeseriesData.of(THING_ID,
                Collections.singletonList(series(PATH, "2026-10-31T23:59:59Z")), HEADERS);
        final DittoHeaders other = DittoHeaders.newBuilder().correlationId("other").build();

        final ModifyTimeseriesData swapped = underTest.setDittoHeaders(other);

        assertThat(swapped.getDittoHeaders().getCorrelationId()).contains("other");
        assertThat(swapped.getSeries()).isEqualTo(underTest.getSeries());
    }

    @Test
    public void rejectsEmptySeries() {
        assertThatExceptionOfType(TimeseriesDataInvalidException.class).isThrownBy(() ->
                ModifyTimeseriesData.of(THING_ID, Collections.<TimeseriesDataSeries>emptyList(), HEADERS));
    }

    @Test
    public void rejectsSamePathAndTimeInTwoSeries() {
        final TimeseriesDataInvalidException e = org.assertj.core.api.Assertions.catchThrowableOfType(() ->
                ModifyTimeseriesData.of(THING_ID, Arrays.asList(series(PATH, "2026-10-31T23:59:59Z"),
                        series(PATH, "2026-10-31T23:59:59Z")), HEADERS), TimeseriesDataInvalidException.class);

        assertThat(e).isNotNull();
        assertThat(e.getDittoHeaders().getCorrelationId()).contains("cid");
    }

    @Test
    public void acceptsMaximumDataPointsAndRejectsOneMore() {
        final Instant start = Instant.parse("2026-01-01T00:00:00Z");
        final List<TimeseriesDataValue> values = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            values.add(TimeseriesDataValue.of(start.plusSeconds(i), JsonValue.of(i)));
        }
        final TimeseriesDataSeries full = TimeseriesDataSeries.of(PATH, values,
                Collections.<String, JsonValue>emptyMap(), null, 0L);
        assertThat(ModifyTimeseriesData.of(THING_ID, Collections.singletonList(full), HEADERS).getSeries())
                .hasSize(1);

        assertThatExceptionOfType(TimeseriesDataInvalidException.class).isThrownBy(() ->
                ModifyTimeseriesData.of(THING_ID, Arrays.asList(full, series(OTHER_PATH, "2026-01-01T00:00:00Z")),
                        HEADERS));
    }

    @Test
    public void seriesFromJsonAttachesHeadersToErrors() {
        final TimeseriesDataInvalidException e = org.assertj.core.api.Assertions.catchThrowableOfType(() ->
                        ModifyTimeseriesData.seriesFromJson(JsonFactory.newArrayBuilder().add(1).build(), HEADERS),
                TimeseriesDataInvalidException.class);
        final TimeseriesDataInvalidException nested = org.assertj.core.api.Assertions.catchThrowableOfType(() ->
                        ModifyTimeseriesData.seriesFromJson(JsonFactory.newArrayBuilder()
                                .add(JsonFactory.newObjectBuilder().set("path", "").build()).build(), HEADERS),
                TimeseriesDataInvalidException.class);

        assertThat(e.getDittoHeaders().getCorrelationId()).contains("cid");
        assertThat(nested.getDittoHeaders().getCorrelationId()).contains("cid");
    }

    @Test
    public void fromJsonRejectsMissingFields() {
        final JsonObject withoutSeries = JsonFactory.newObjectBuilder()
                .set("type", ModifyTimeseriesData.TYPE)
                .set("thingId", THING_ID.toString())
                .build();
        final JsonObject withoutThingId = JsonFactory.newObjectBuilder()
                .set("type", ModifyTimeseriesData.TYPE)
                .set("series", JsonFactory.newArray())
                .build();

        assertThatExceptionOfType(JsonMissingFieldException.class)
                .isThrownBy(() -> ModifyTimeseriesData.fromJson(withoutSeries, HEADERS));
        assertThatExceptionOfType(JsonMissingFieldException.class)
                .isThrownBy(() -> ModifyTimeseriesData.fromJson(withoutThingId, HEADERS));
    }

    @Test
    public void rejectsNullArguments() {
        final List<TimeseriesDataSeries> series = Collections.singletonList(series(PATH, "2026-10-31T23:59:59Z"));
        assertThatNullPointerException().isThrownBy(() -> ModifyTimeseriesData.of(null, series, HEADERS));
        assertThatNullPointerException().isThrownBy(() -> ModifyTimeseriesData.of(THING_ID, null, HEADERS));
        assertThatNullPointerException().isThrownBy(() -> ModifyTimeseriesData.of(THING_ID, series, null));
    }

    @Test
    public void seriesAreUnmodifiable() {
        final List<TimeseriesDataSeries> input = new ArrayList<>();
        input.add(series(PATH, "2026-10-31T23:59:59Z"));
        final ModifyTimeseriesData underTest = ModifyTimeseriesData.of(THING_ID, input, HEADERS);
        input.clear();

        assertThat(underTest.getSeries()).hasSize(1).isUnmodifiable();
    }

}
