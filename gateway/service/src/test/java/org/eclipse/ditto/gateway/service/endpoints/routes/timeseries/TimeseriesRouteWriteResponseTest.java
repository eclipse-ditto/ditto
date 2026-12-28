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
package org.eclipse.ditto.gateway.service.endpoints.routes.timeseries;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import java.util.function.Function;

import org.apache.pekko.http.javadsl.model.ContentTypes;
import org.apache.pekko.http.javadsl.model.HttpRequest;
import org.apache.pekko.http.javadsl.model.StatusCodes;
import org.apache.pekko.http.javadsl.server.Route;
import org.apache.pekko.http.javadsl.testkit.TestRoute;
import org.eclipse.ditto.base.model.json.Jsonifiable;
import org.eclipse.ditto.gateway.service.endpoints.EndpointTestBase;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesData;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesDataResponse;
import org.junit.Before;
import org.junit.Test;

/**
 * Replies with the real {@link ModifyTimeseriesDataResponse}, so the HTTP status the gateway derives from it
 * is checked rather than an echo.
 */
public final class TimeseriesRouteWriteResponseTest extends EndpointTestBase {

    private TestRoute underTest;

    @Override
    protected Function<Jsonifiable<?>, Optional<Object>> getResponseProvider() {
        return message -> {
            if (message instanceof ModifyTimeseriesData write) {
                return Optional.of(ModifyTimeseriesDataResponse.of(write.getEntityId(), write.getDittoHeaders()));
            }
            return Optional.empty();
        };
    }

    @Before
    public void setUp() {
        final TimeseriesRoute timeseriesRoute = new TimeseriesRoute(routeBaseProperties);
        final Route route = extractRequestContext(ctx -> timeseriesRoute.buildTimeseriesRoute(ctx, dittoHeaders));
        underTest = testRoute(handleExceptions(() -> route));
    }

    @Test
    public void successfulWriteIs204WithoutBody() {
        final var result = underTest.run(HttpRequest.POST("/timeseries/things/org.eclipse.ditto.heating:meter-1")
                .withEntity(ContentTypes.APPLICATION_JSON,
                        "[{\"path\": \"/features/readout/properties/actual\", " +
                                "\"data\": [{\"t\": \"2026-10-31T23:59:59Z\", \"v\": 12.5}]}]"));

        result.assertStatusCode(StatusCodes.NO_CONTENT);
        assertThat(result.entityString()).isEmpty();
    }

}
