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

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.apache.pekko.http.javadsl.model.ContentTypes;
import org.apache.pekko.http.javadsl.model.HttpRequest;
import org.apache.pekko.http.javadsl.model.StatusCodes;
import org.apache.pekko.http.javadsl.server.Route;
import org.apache.pekko.http.javadsl.testkit.TestRoute;
import org.eclipse.ditto.base.model.headers.WithDittoHeaders;
import org.eclipse.ditto.base.model.json.Jsonifiable;
import org.eclipse.ditto.gateway.service.endpoints.EndpointTestBase;
import org.eclipse.ditto.gateway.service.security.authorization.NamespaceAccessValidatorFactory;
import org.eclipse.ditto.gateway.service.util.config.security.DefaultNamespaceAccessConfig;
import org.eclipse.ditto.json.JsonArray;
import org.eclipse.ditto.json.JsonField;
import org.eclipse.ditto.json.JsonKey;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonValue;
import org.junit.Before;
import org.junit.Test;

import com.typesafe.config.ConfigFactory;

/**
 * Tests {@code POST /timeseries/things/{thingId}}: what the route accepts and the command it builds.
 */
public final class TimeseriesRouteWriteTest extends EndpointTestBase {

    private static final String THING_ID = "org.eclipse.ditto.heating:meter-1";
    private static final String URL = "/timeseries/things/" + THING_ID;
    private static final String PATH = "/features/readout/properties/actual";

    private static final Function<Jsonifiable<?>, Optional<Object>> ECHO_RESPONSE_PROVIDER =
            m -> DummyThingModifyCommandResponse.echo((Jsonifiable<JsonValue>) () -> {
                if (m instanceof WithDittoHeaders) {
                    return JsonObject.newBuilder().set("payload", m.toJson()).build();
                }
                return m.toJson();
            });

    private TestRoute underTest;

    @Override
    protected Function<Jsonifiable<?>, Optional<Object>> getResponseProvider() {
        return ECHO_RESPONSE_PROVIDER;
    }

    @Before
    public void setUp() {
        final TimeseriesRoute timeseriesRoute = new TimeseriesRoute(routeBaseProperties);
        final Route route = extractRequestContext(ctx -> timeseriesRoute.buildTimeseriesRoute(ctx, dittoHeaders));
        underTest = testRoute(handleExceptions(() -> route));
    }

    private static HttpRequest post(final String body) {
        return HttpRequest.POST(URL).withEntity(ContentTypes.APPLICATION_JSON, body);
    }

    @Test
    public void validBodyBuildsModifyCommandWithEverySeries() {
        final String body = """
                [{"path": "%s", "unit": "m3", "tags": {"/attributes/location": "room-1"}, "revision": 7,
                  "data": [{"t": "2026-10-31T23:59:59Z", "v": 12.5}, {"t": "2026-11-30T23:59:59Z", "v": 14}]}]
                """.formatted(PATH);

        final var result = underTest.run(post(body));

        result.assertStatusCode(StatusCodes.OK);
        final JsonObject payload = JsonObject.of(result.entityString()).getValue("payload")
                .map(JsonValue::asObject).orElseThrow();
        assertThat(payload.getValue("type")).contains(JsonValue.of("timeseries.commands:modifyTimeseriesData"));
        assertThat(payload.getValue("thingId")).contains(JsonValue.of(THING_ID));
        final JsonArray series = payload.getValue("series").map(JsonValue::asArray).orElseThrow();
        assertThat(series).hasSize(1);
        final JsonObject first = series.get(0).map(JsonValue::asObject).orElseThrow();
        assertThat(first.getValue("path")).contains(JsonValue.of(PATH));
        assertThat(first.getValue("revision")).contains(JsonValue.of(7L));
        assertThat(first.getValue("unit")).contains(JsonValue.of("m3"));
        assertThat(first.getValue("tags").map(JsonValue::asObject).orElseThrow())
                .containsExactly(JsonField.newInstance(JsonKey.of("attributes/location"), JsonValue.of("room-1")));
        assertThat(first.getValue("data").map(JsonValue::asArray).orElseThrow()).hasSize(2);
    }

    @Test
    public void revisionDefaultsToZero() {
        final var result = underTest.run(post("""
                [{"path": "%s", "data": [{"t": "2026-10-31T23:59:59Z", "v": true}]}]
                """.formatted(PATH)));

        result.assertStatusCode(StatusCodes.OK);
        assertThat(result.entityString()).contains("\"revision\":0");
    }

    @Test
    public void nonArrayBodyIs400() {
        final var result = underTest.run(post("{\"path\": \"" + PATH + "\"}"));

        result.assertStatusCode(StatusCodes.BAD_REQUEST);
        assertThat(result.entityString()).contains("timeseries:data.invalid");
    }

    @Test
    public void nonJsonContentTypeIs415() {
        underTest.run(HttpRequest.POST(URL).withEntity(ContentTypes.TEXT_PLAIN_UTF8, series("\"unit\": \"m3\"")))
                .assertStatusCode(StatusCodes.UNSUPPORTED_MEDIA_TYPE);
    }

    @Test
    public void namespaceOutsideTheAccessAllowListIs403BeforeTheBodyIsRead() {
        final NamespaceAccessValidatorFactory validatorFactory = new NamespaceAccessValidatorFactory(
                List.of(DefaultNamespaceAccessConfig.of(ConfigFactory.parseString(
                        "{ conditions = [], allowed-namespaces = [\"org.eclipse.allowed\"], " +
                                "blocked-namespaces = [] }"))));
        final TimeseriesRoute timeseriesRoute = new TimeseriesRoute(routeBaseProperties, validatorFactory);
        final Route route = extractRequestContext(ctx -> timeseriesRoute.buildTimeseriesRoute(ctx, dittoHeaders));

        final var result = testRoute(handleExceptions(() -> route)).run(post(series("\"unit\": \"m3\"")));

        result.assertStatusCode(StatusCodes.FORBIDDEN);
        assertThat(result.entityString()).contains("gateway:namespace.notaccessible");
    }

    @Test
    public void emptyBodyArrayIs400() {
        underTest.run(post("[]")).assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void malformedJsonIs400() {
        underTest.run(post("[{")).assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void missingPathIs400() {
        underTest.run(post("[{\"data\": [{\"t\": \"2026-10-31T23:59:59Z\", \"v\": 1}]}]"))
                .assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void rootPathIs400() {
        underTest.run(post("[{\"path\": \"\", \"data\": [{\"t\": \"2026-10-31T23:59:59Z\", \"v\": 1}]}]"))
                .assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void nonIsoTimestampIs400() {
        underTest.run(post("[{\"path\": \"" + PATH + "\", \"data\": [{\"t\": \"1730419199\", \"v\": 1}]}]"))
                .assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void timestampBeforeEpochIs400WithoutInternalDetails() {
        final var result = underTest.run(post("[{\"path\": \"" + PATH + "\", " +
                "\"data\": [{\"t\": \"-1000000000-01-01T00:00:00Z\", \"v\": 1}]}]"));

        result.assertStatusCode(StatusCodes.BAD_REQUEST);
        assertThat(result.entityString()).contains("before 1970").doesNotContain("Exception");
    }

    @Test
    public void objectValueIs400() {
        underTest.run(post("[{\"path\": \"" + PATH + "\", \"data\": [{\"t\": \"2026-10-31T23:59:59Z\", " +
                "\"v\": {\"a\": 1}}]}]")).assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void missingValueIs400() {
        underTest.run(post("[{\"path\": \"" + PATH + "\", \"data\": [{\"t\": \"2026-10-31T23:59:59Z\"}]}]"))
                .assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void duplicatePathAndTimeIs400() {
        underTest.run(post("""
                [{"path": "%1$s", "data": [{"t": "2026-10-31T23:59:59Z", "v": 1}]},
                 {"path": "%1$s", "data": [{"t": "2026-10-31T23:59:59Z", "v": 2}]}]
                """.formatted(PATH))).assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void getWithoutPathsIsRejectedAndNotHandledAsWrite() {
        final var result = underTest.run(HttpRequest.GET(URL));

        assertThat(result.response().status().isFailure()).isTrue();
        assertThat(result.entityString()).doesNotContain("modifyTimeseriesData");
    }

    @Test
    public void getWithPathsStillBuildsReadCommand() {
        final var result = underTest.run(HttpRequest.GET(URL + "?paths=" + PATH +
                "&from=2026-10-01T00:00:00Z&to=2026-11-01T00:00:00Z"));

        result.assertStatusCode(StatusCodes.OK);
        assertThat(result.entityString()).contains("timeseries.commands:retrieveTimeseries");
    }

    @Test
    public void fractionalRevisionIs400() {
        underTest.run(post(series("\"revision\": 1.5"))).assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void negativeRevisionIs400() {
        underTest.run(post(series("\"revision\": -1"))).assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void nonStringUnitIs400() {
        underTest.run(post(series("\"unit\": 3"))).assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void nonObjectTagsIs400() {
        underTest.run(post(series("\"tags\": [\"a\"]"))).assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void nullTagValueIs400() {
        underTest.run(post(series("\"tags\": {\"attributes/building\": null}")))
                .assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void objectTagValueIs400() {
        underTest.run(post(series("\"tags\": {\"attributes/building\": {}}")))
                .assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void tagKeyWithDotOrDollarIs400() {
        underTest.run(post(series("\"tags\": {\"a.b\": \"x\"}"))).assertStatusCode(StatusCodes.BAD_REQUEST);
        underTest.run(post(series("\"tags\": {\"$where\": \"x\"}"))).assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void moreThanMaximumPointsIs400() {
        underTest.run(post(seriesWithPoints(PATH, 1001))).assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    @Test
    public void tagKeysWithAndWithoutLeadingSlashNamingTheSameFieldAre400() {
        underTest.run(post(series("\"tags\": {\"/attributes/building\": \"a\", \"attributes/building\": \"b\"}")))
                .assertStatusCode(StatusCodes.BAD_REQUEST);
    }

    private static String series(final String extraField) {
        return "[{\"path\": \"" + PATH + "\", " + extraField +
                ", \"data\": [{\"t\": \"2026-10-31T23:59:59Z\", \"v\": 1}]}]";
    }

    private static String seriesWithPoints(final String path, final int count) {
        final java.time.Instant start = java.time.Instant.parse("2026-01-01T00:00:00Z");
        final String data = java.util.stream.IntStream.range(0, count)
                .mapToObj(i -> "{\"t\": \"" + start.plusSeconds(i) + "\", \"v\": " + i + "}")
                .collect(Collectors.joining(","));
        return "[{\"path\": \"" + path + "\", \"data\": [" + data + "]}]";
    }

}
