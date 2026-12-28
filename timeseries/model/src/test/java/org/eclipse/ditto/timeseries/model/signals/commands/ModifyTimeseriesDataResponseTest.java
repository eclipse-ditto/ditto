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

import org.eclipse.ditto.base.model.common.HttpStatus;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonMissingFieldException;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.things.model.ThingId;
import org.junit.Test;

import nl.jqno.equalsverifier.EqualsVerifier;

/**
 * Unit tests for {@link ModifyTimeseriesDataResponse}.
 */
public final class ModifyTimeseriesDataResponseTest {

    private static final ThingId THING_ID = ThingId.of("org.eclipse.ditto", "meter-1");
    private static final DittoHeaders HEADERS = DittoHeaders.newBuilder().correlationId("cid").build();

    @Test
    public void testHashCodeAndEquals() {
        EqualsVerifier.forClass(ModifyTimeseriesDataResponse.class)
                .withRedefinedSuperclass()
                .verify();
    }

    @Test
    public void jsonRoundTripAndNoContentWithoutEntity() {
        final ModifyTimeseriesDataResponse original = ModifyTimeseriesDataResponse.of(THING_ID, HEADERS);

        final ModifyTimeseriesDataResponse parsed = ModifyTimeseriesDataResponse.fromJson(original.toJson(), HEADERS);

        assertThat(parsed).isEqualTo(original);
        assertThat(parsed.getHttpStatus()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(parsed.getEntity()).isEmpty();
        assertThat(ModifyTimeseriesDataResponse.TYPE).isEqualTo("timeseries.responses:modifyTimeseriesData");
    }

    @Test
    public void fromJsonRejectsMissingThingId() {
        final JsonObject json = JsonFactory.newObjectBuilder()
                .set("type", ModifyTimeseriesDataResponse.TYPE)
                .set("status", 204)
                .build();

        assertThatExceptionOfType(JsonMissingFieldException.class)
                .isThrownBy(() -> ModifyTimeseriesDataResponse.fromJson(json, HEADERS));
    }

    @Test
    public void rejectsNullArguments() {
        assertThatNullPointerException().isThrownBy(() -> ModifyTimeseriesDataResponse.of(null, HEADERS));
        assertThatNullPointerException().isThrownBy(() -> ModifyTimeseriesDataResponse.of(THING_ID, null));
    }

}
