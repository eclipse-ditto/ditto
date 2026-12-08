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
package org.eclipse.ditto.protocol.adapter.things;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.headers.translator.HeaderTranslator;
import org.eclipse.ditto.base.model.signals.Signal;
import org.eclipse.ditto.json.JsonArray;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.protocol.Adaptable;
import org.eclipse.ditto.protocol.Payload;
import org.eclipse.ditto.protocol.ProtocolFactory;
import org.eclipse.ditto.protocol.TopicPath;
import org.eclipse.ditto.protocol.adapter.DittoProtocolAdapter;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.model.TimeseriesDataInvalidException;
import org.eclipse.ditto.timeseries.model.TimeseriesDataSeries;
import org.eclipse.ditto.timeseries.model.TimeseriesDataValue;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesData;
import org.junit.Before;
import org.junit.Test;

/**
 * Unit test for {@link TimeseriesModifyCommandAdapter}.
 */
public final class TimeseriesModifyCommandAdapterTest {

    private static final ThingId THING_ID = ThingId.of("org.eclipse.ditto", "sensor-1");
    private static final DittoHeaders HEADERS = DittoHeaders.newBuilder().correlationId("test-1").build();

    private TimeseriesModifyCommandAdapter underTest;

    @Before
    public void setUp() {
        underTest = TimeseriesModifyCommandAdapter.of(HeaderTranslator.empty());
    }

    @Test
    public void adapterReportsCorrectTopicPathSegments() {
        assertThat(underTest.getGroups()).containsExactly(TopicPath.Group.THINGS);
        assertThat(underTest.getChannels()).containsExactly(TopicPath.Channel.TWIN);
        assertThat(underTest.getCriteria()).containsExactly(TopicPath.Criterion.TIMESERIES);
        assertThat(underTest.getActions()).containsExactly(TopicPath.Action.MODIFY);
        assertThat(underTest.isForResponses()).isFalse();
        assertThat(underTest.supportsWildcardTopics()).isFalse();
    }

    @Test
    public void toAdaptableProducesModifyTopicPathAndSeriesArray() {
        final ModifyTimeseriesData command = sampleCommand();

        final Adaptable adaptable = underTest.toAdaptable(command, TopicPath.Channel.TWIN);

        assertThat(adaptable.getTopicPath().getPath())
                .isEqualTo("org.eclipse.ditto/sensor-1/things/twin/timeseries/modify");
        assertThat(adaptable.getPayload().getPath().isEmpty()).isTrue();
        assertThat(adaptable.getPayload().getHttpStatus()).isEmpty();
        final JsonArray expected = JsonFactory.newArrayBuilder()
                .add(command.getSeries().get(0).toJson(), command.getSeries().get(1).toJson())
                .build();
        assertThat(adaptable.getPayload().getValue()).contains(expected);
    }

    @Test
    public void roundTripPreservesSeries() {
        final ModifyTimeseriesData original = sampleCommand();

        final ModifyTimeseriesData reconstructed =
                underTest.fromAdaptable(underTest.toAdaptable(original, TopicPath.Channel.TWIN));

        assertThat(reconstructed.getSeries()).isEqualTo(original.getSeries());
        assertThat((Object) reconstructed.getEntityId()).isEqualTo(THING_ID);
        assertThat(reconstructed.getDittoHeaders().getCorrelationId()).contains("test-1");
    }

    @Test
    public void fromProtocolMessageResolvesThroughDittoProtocolAdapter() {
        final DittoProtocolAdapter protocolAdapter = DittoProtocolAdapter.newInstance();
        final ModifyTimeseriesData original = sampleCommand();

        final Adaptable adaptable = protocolAdapter.toAdaptable(original);
        final Signal<?> reconstructed = protocolAdapter.fromAdaptable(
                ProtocolFactory.jsonifiableAdaptableFromJson(
                        ProtocolFactory.wrapAsJsonifiableAdaptable(adaptable).toJson()));

        assertThat(adaptable.getTopicPath().getAction()).contains(TopicPath.Action.MODIFY);
        assertThat(reconstructed).isInstanceOf(ModifyTimeseriesData.class);
        assertThat(((ModifyTimeseriesData) reconstructed).getSeries()).isEqualTo(original.getSeries());
    }

    @Test
    public void nonArrayValueIsRejected() {
        final Adaptable adaptable = adaptableWithValue(JsonFactory.newObject());

        assertThatExceptionOfType(TimeseriesDataInvalidException.class)
                .isThrownBy(() -> underTest.fromAdaptable(adaptable))
                .withMessageContaining("JSON array of series")
                .satisfies(e -> assertThat(e.getDittoHeaders().getCorrelationId()).contains("test-1"));
    }

    @Test
    public void missingValueIsRejected() {
        final Adaptable adaptable = ProtocolFactory.newAdaptableBuilder(modifyTopicPath())
                .withPayload(Payload.newBuilder(JsonPointer.empty()).build())
                .withHeaders(HEADERS)
                .build();

        assertThatExceptionOfType(TimeseriesDataInvalidException.class)
                .isThrownBy(() -> underTest.fromAdaptable(adaptable))
                .withMessageContaining("JSON array of series");
    }

    @Test
    public void invalidSeriesEntryIsRejected() {
        final Adaptable adaptable = adaptableWithValue(JsonFactory.newArrayBuilder().add(42).build());

        assertThatExceptionOfType(TimeseriesDataInvalidException.class)
                .isThrownBy(() -> underTest.fromAdaptable(adaptable));
    }

    private static Adaptable adaptableWithValue(final JsonValue value) {
        return ProtocolFactory.newAdaptableBuilder(modifyTopicPath())
                .withPayload(Payload.newBuilder(JsonPointer.empty()).withValue(value).build())
                .withHeaders(HEADERS)
                .build();
    }

    private static TopicPath modifyTopicPath() {
        return ProtocolFactory.newTopicPathBuilder(THING_ID).things().twin().timeseries().modify().build();
    }

    private static ModifyTimeseriesData sampleCommand() {
        final List<TimeseriesDataSeries> series = Arrays.asList(
                TimeseriesDataSeries.of(JsonPointer.of("/features/environment/properties/temperature"),
                        Arrays.asList(
                                TimeseriesDataValue.of(Instant.parse("2026-01-14T00:00:00Z"), JsonValue.of(21.5)),
                                TimeseriesDataValue.of(Instant.parse("2026-01-14T00:01:00Z"), JsonValue.of(21.7))),
                        Collections.singletonMap("attributes/building", JsonValue.of("A")), "°C", 3L),
                TimeseriesDataSeries.of(JsonPointer.of("/features/environment/properties/humidity"),
                        Collections.singletonList(
                                TimeseriesDataValue.of(Instant.parse("2026-01-14T00:00:00Z"), JsonValue.of(40))),
                        Collections.<String, JsonValue>emptyMap(), null, 0L));
        return ModifyTimeseriesData.of(THING_ID, series, HEADERS);
    }
}
