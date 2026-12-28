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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonParseException;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.junit.Test;

import nl.jqno.equalsverifier.EqualsVerifier;

/**
 * Unit tests for {@link ImmutableTimeseriesDataSeries}.
 */
public final class ImmutableTimeseriesDataSeriesTest {

    private static final JsonPointer PATH = JsonPointer.of("/features/meter/properties/actual");
    private static final Instant T1 = Instant.parse("2026-10-31T23:59:59Z");
    private static final Instant T2 = Instant.parse("2026-11-30T23:59:59Z");

    private static List<TimeseriesDataValue> values() {
        return Arrays.asList(TimeseriesDataValue.of(T1, JsonValue.of(12.5)),
                TimeseriesDataValue.of(T2, JsonValue.of(14)));
    }

    private static Map<String, JsonValue> tags(final String key, final JsonValue value) {
        final Map<String, JsonValue> tags = new LinkedHashMap<>();
        tags.put(key, value);
        return tags;
    }

    @Test
    public void testHashCodeAndEquals() {
        EqualsVerifier.forClass(ImmutableTimeseriesDataSeries.class)
                .usingGetClass()
                .verify();
    }

    @Test
    public void jsonRoundTripPreservesAllFields() {
        final TimeseriesDataSeries original = TimeseriesDataSeries.of(PATH, values(),
                tags("attributes/building", JsonValue.of("A")), "m3", 7L);

        final TimeseriesDataSeries parsed = TimeseriesDataSeries.fromJson(original.toJson());

        assertThat(parsed).isEqualTo(original);
        assertThat(parsed.getUnit()).contains("m3");
        assertThat(parsed.getRevision()).isEqualTo(7L);
    }

    @Test
    public void optionalFieldsDefault() {
        final JsonObject json = JsonFactory.readFrom("{\"path\": \"" + PATH + "\", " +
                "\"data\": [{\"t\": \"" + T1 + "\", \"v\": true}]}").asObject();

        final TimeseriesDataSeries parsed = TimeseriesDataSeries.fromJson(json);

        assertThat(parsed.getUnit()).isEmpty();
        assertThat(parsed.getTags()).isEmpty();
        assertThat(parsed.getRevision()).isZero();
        assertThat(parsed.getValues()).containsExactly(TimeseriesDataValue.of(T1, JsonValue.of(true)));
    }

    @Test
    public void leadingSlashOfTagKeyIsRemoved() {
        final TimeseriesDataSeries series = TimeseriesDataSeries.of(PATH, values(),
                tags("/attributes/building", JsonValue.of("A")), null, 0L);

        assertThat(series.getTags()).containsOnlyKeys("attributes/building");
    }

    @Test
    public void tagKeyGivenWithAndWithoutSlashIsRejectedAsRepeated() {
        final Map<String, JsonValue> tags = tags("/attributes/building", JsonValue.of("A"));
        tags.put("attributes/building", JsonValue.of("B"));

        assertThatExceptionOfType(TimeseriesDataInvalidException.class)
                .isThrownBy(() -> TimeseriesDataSeries.of(PATH, values(), tags, null, 0L));
    }

    @Test
    public void rejectsRootPath() {
        assertInvalid(() -> TimeseriesDataSeries.of(JsonPointer.empty(), values(),
                Collections.<String, JsonValue>emptyMap(), null, 0L));
    }

    @Test
    public void rejectsNegativeRevision() {
        assertInvalid(() -> TimeseriesDataSeries.of(PATH, values(),
                Collections.<String, JsonValue>emptyMap(), null, -1L));
    }

    @Test
    public void rejectsEmptyValues() {
        assertInvalid(() -> TimeseriesDataSeries.of(PATH, Collections.<TimeseriesDataValue>emptyList(),
                Collections.<String, JsonValue>emptyMap(), null, 0L));
    }

    @Test
    public void rejectsRepeatedTimestamp() {
        assertInvalid(() -> TimeseriesDataSeries.of(PATH,
                Arrays.asList(TimeseriesDataValue.of(T1, JsonValue.of(1)), TimeseriesDataValue.of(T1, JsonValue.of(2))),
                Collections.<String, JsonValue>emptyMap(), null, 0L));
    }

    @Test
    public void rejectsTimestampBeforeEpoch() {
        assertInvalid(() -> TimeseriesDataSeries.of(PATH,
                Collections.singletonList(TimeseriesDataValue.of(Instant.EPOCH.minusSeconds(1), JsonValue.of(1))),
                Collections.<String, JsonValue>emptyMap(), null, 0L));
    }

    @Test
    public void rejectsGapAndNonScalarValues() {
        assertInvalid(() -> TimeseriesDataSeries.of(PATH,
                Collections.singletonList(TimeseriesDataValue.gap(T1, null)),
                Collections.<String, JsonValue>emptyMap(), null, 0L));
        assertInvalid(() -> TimeseriesDataSeries.of(PATH,
                Collections.singletonList(TimeseriesDataValue.of(T1, JsonFactory.newObject())),
                Collections.<String, JsonValue>emptyMap(), null, 0L));
    }

    @Test
    public void rejectsInvalidTagKeysAndValues() {
        assertInvalid(() -> TimeseriesDataSeries.of(PATH, values(), tags("a.b", JsonValue.of("x")), null, 0L));
        assertInvalid(() -> TimeseriesDataSeries.of(PATH, values(), tags("$where", JsonValue.of("x")), null, 0L));
        assertInvalid(() -> TimeseriesDataSeries.of(PATH, values(), tags("", JsonValue.of("x")), null, 0L));
        assertInvalid(() -> TimeseriesDataSeries.of(PATH, values(),
                tags("attributes/building", JsonFactory.nullLiteral()), null, 0L));
        assertInvalid(() -> TimeseriesDataSeries.of(PATH, values(),
                tags("attributes/building", JsonFactory.newObject()), null, 0L));
    }

    @Test
    public void rejectsTagKeyThatIsNoValidThingPath() {
        assertInvalid(() -> TimeseriesDataSeries.of(PATH, values(), tags("attributes//building", JsonValue.of("x")),
                null, 0L));
        assertInvalid(() -> TimeseriesDataSeries.of(PATH, values(), tags("//building", JsonValue.of("x")), null, 0L));
    }

    @Test
    public void fromJsonRejectsPathThatIsNoValidPointer() {
        assertInvalid(() -> parse("{\"path\": \"/features//properties\", \"data\": [{\"t\": \"" + T1 +
                "\", \"v\": 1}]}"));
    }

    @Test
    public void fromJsonRejectsWrongTypes() {
        assertInvalid(() -> parse("{\"data\": [{\"t\": \"" + T1 + "\", \"v\": 1}]}"));
        assertInvalid(() -> parse("{\"path\": 3, \"data\": [{\"t\": \"" + T1 + "\", \"v\": 1}]}"));
        assertInvalid(() -> parse("{\"path\": \"" + PATH + "\", \"unit\": 3, \"data\": [{\"t\": \"" + T1 +
                "\", \"v\": 1}]}"));
        assertInvalid(() -> parse("{\"path\": \"" + PATH + "\", \"tags\": [\"a\"], \"data\": [{\"t\": \"" + T1 +
                "\", \"v\": 1}]}"));
        assertInvalid(() -> parse("{\"path\": \"" + PATH + "\", \"revision\": 1.5, \"data\": [{\"t\": \"" + T1 +
                "\", \"v\": 1}]}"));
        assertInvalid(() -> parse("{\"path\": \"" + PATH + "\", \"data\": {}}"));
        assertInvalid(() -> parse("{\"path\": \"" + PATH + "\", \"data\": [{\"t\": 1730419199, \"v\": 1}]}"));
        assertInvalid(() -> parse("{\"path\": \"" + PATH + "\", \"data\": [{\"t\": \"yesterday\", \"v\": 1}]}"));
        assertInvalid(() -> parse("{\"path\": \"" + PATH + "\", \"data\": [{\"t\": \"" + T1 + "\"}]}"));
        assertInvalid(() -> parse("{\"path\": \"" + PATH + "\", \"data\": [{\"t\": \"" + T1 + "\", \"v\": null}]}"));
        assertInvalid(() -> parse("{\"path\": \"" + PATH + "\", \"data\": [{\"t\": \"" + T1 + "\", \"v\": [1]}]}"));
    }

    @Test
    public void numberThatDoesNotFitInADoubleIsNoReadableJson() {
        for (final String number : new String[]{"1e400", "-1e400"}) {
            assertThatExceptionOfType(JsonParseException.class).isThrownBy(() -> parse("{\"path\": \"" + PATH +
                    "\", \"data\": [{\"t\": \"" + T1 + "\", \"v\": " + number + "}]}"));
            assertThatExceptionOfType(JsonParseException.class).isThrownBy(() -> parse("{\"path\": \"" + PATH +
                    "\", \"tags\": {\"attributes/a\": " + number + "}, \"data\": [{\"t\": \"" + T1 +
                    "\", \"v\": 1}]}"));
        }
    }

    @Test
    public void rejectsNullArguments() {
        assertThatNullPointerException().isThrownBy(() -> TimeseriesDataSeries.of(null, values(),
                Collections.<String, JsonValue>emptyMap(), null, 0L));
        assertThatNullPointerException().isThrownBy(() -> TimeseriesDataSeries.of(PATH, null,
                Collections.<String, JsonValue>emptyMap(), null, 0L));
        assertThatNullPointerException().isThrownBy(() -> TimeseriesDataSeries.of(PATH, values(), null, null, 0L));
        assertThatNullPointerException().isThrownBy(() -> TimeseriesDataSeries.fromJson(null));
    }

    @Test
    public void valuesAndTagsAreUnmodifiable() {
        final TimeseriesDataSeries series = TimeseriesDataSeries.of(PATH, values(),
                tags("attributes/building", JsonValue.of("A")), null, 0L);

        assertThat(series.getValues()).isUnmodifiable();
        assertThat(series.getTags()).isUnmodifiable();
    }

    private static TimeseriesDataSeries parse(final String json) {
        return TimeseriesDataSeries.fromJson(JsonFactory.readFrom(json).asObject());
    }

    private static void assertInvalid(final org.assertj.core.api.ThrowableAssert.ThrowingCallable callable) {
        assertThatExceptionOfType(TimeseriesDataInvalidException.class).isThrownBy(callable);
    }

}
