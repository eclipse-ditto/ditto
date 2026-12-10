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

import org.eclipse.ditto.base.model.common.HttpStatus;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.headers.translator.HeaderTranslator;
import org.eclipse.ditto.base.model.signals.Signal;
import org.eclipse.ditto.protocol.Adaptable;
import org.eclipse.ditto.protocol.ProtocolFactory;
import org.eclipse.ditto.protocol.TopicPath;
import org.eclipse.ditto.protocol.adapter.DittoProtocolAdapter;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesDataResponse;
import org.junit.Before;
import org.junit.Test;

/**
 * Unit test for {@link TimeseriesModifyCommandResponseAdapter}.
 */
public final class TimeseriesModifyCommandResponseAdapterTest {

    private static final ThingId THING_ID = ThingId.of("org.eclipse.ditto", "sensor-1");
    private static final DittoHeaders HEADERS = DittoHeaders.newBuilder().correlationId("test-1").build();

    private TimeseriesModifyCommandResponseAdapter underTest;

    @Before
    public void setUp() {
        underTest = TimeseriesModifyCommandResponseAdapter.of(HeaderTranslator.empty());
    }

    @Test
    public void adapterReportsCorrectTopicPathSegments() {
        assertThat(underTest.getGroups()).containsExactly(TopicPath.Group.THINGS);
        assertThat(underTest.getChannels()).containsExactly(TopicPath.Channel.TWIN);
        assertThat(underTest.getCriteria()).containsExactly(TopicPath.Criterion.TIMESERIES);
        assertThat(underTest.getActions()).containsExactly(TopicPath.Action.MODIFY);
        assertThat(underTest.isForResponses()).isTrue();
        assertThat(underTest.supportsWildcardTopics()).isFalse();
    }

    @Test
    public void toAdaptableCarriesNoContentAndNoValue() {
        final Adaptable adaptable =
                underTest.toAdaptable(ModifyTimeseriesDataResponse.of(THING_ID, HEADERS), TopicPath.Channel.TWIN);

        assertThat(adaptable.getTopicPath().getPath())
                .isEqualTo("org.eclipse.ditto/sensor-1/things/twin/timeseries/modify");
        assertThat(adaptable.getPayload().getHttpStatus()).contains(HttpStatus.NO_CONTENT);
        assertThat(adaptable.getPayload().getValue()).isEmpty();
    }

    @Test
    public void roundTripPreservesThingIdAndHeaders() {
        final ModifyTimeseriesDataResponse original = ModifyTimeseriesDataResponse.of(THING_ID, HEADERS);

        final ModifyTimeseriesDataResponse reconstructed =
                underTest.fromAdaptable(underTest.toAdaptable(original, TopicPath.Channel.TWIN));

        assertThat((Object) reconstructed.getEntityId()).isEqualTo(THING_ID);
        assertThat(reconstructed.getHttpStatus()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(reconstructed.getDittoHeaders().getCorrelationId()).contains("test-1");
    }

    @Test
    public void fromProtocolMessageResolvesThroughDittoProtocolAdapter() {
        final DittoProtocolAdapter protocolAdapter = DittoProtocolAdapter.newInstance();

        final Adaptable adaptable = protocolAdapter.toAdaptable(ModifyTimeseriesDataResponse.of(THING_ID, HEADERS));
        final Signal<?> reconstructed = protocolAdapter.fromAdaptable(
                ProtocolFactory.jsonifiableAdaptableFromJson(
                        ProtocolFactory.wrapAsJsonifiableAdaptable(adaptable).toJson()));

        assertThat(reconstructed).isInstanceOf(ModifyTimeseriesDataResponse.class);
        assertThat((Object) ((ModifyTimeseriesDataResponse) reconstructed).getEntityId()).isEqualTo(THING_ID);
    }
}
