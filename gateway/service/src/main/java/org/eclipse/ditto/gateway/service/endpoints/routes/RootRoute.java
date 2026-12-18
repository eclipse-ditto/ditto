/*
 * Copyright (c) 2017 Contributors to the Eclipse Foundation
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
package org.eclipse.ditto.gateway.service.endpoints.routes;

import static org.eclipse.ditto.base.model.common.ConditionChecker.checkNotNull;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

import javax.annotation.Nullable;
import javax.annotation.concurrent.NotThreadSafe;

import org.apache.pekko.http.javadsl.model.HttpHeader;
import org.apache.pekko.http.javadsl.model.HttpRequest;
import org.apache.pekko.http.javadsl.model.HttpResponse;
import org.apache.pekko.http.javadsl.server.AllDirectives;
import org.apache.pekko.http.javadsl.server.ExceptionHandler;
import org.apache.pekko.http.javadsl.server.PathMatchers;
import org.apache.pekko.http.javadsl.server.RejectionHandler;
import org.apache.pekko.http.javadsl.server.RequestContext;
import org.apache.pekko.http.javadsl.server.Route;
import org.apache.pekko.http.javadsl.server.directives.RouteAdapter;
import org.apache.pekko.http.scaladsl.server.RouteResult;
import org.apache.pekko.japi.pf.PFBuilder;
import org.eclipse.ditto.base.model.exceptions.DittoRuntimeException;
import org.eclipse.ditto.base.model.headers.DittoHeaderDefinition;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.headers.translator.HeaderTranslator;
import org.eclipse.ditto.base.model.json.JsonSchemaVersion;
import org.eclipse.ditto.base.model.signals.commands.CommandNotSupportedException;
import org.eclipse.ditto.edge.service.headers.DittoHeadersValidator;
import org.eclipse.ditto.gateway.service.endpoints.directives.CorrelationIdEnsuringDirective;
import org.eclipse.ditto.gateway.service.endpoints.directives.CorsEnablingDirective;
import org.eclipse.ditto.gateway.service.endpoints.directives.DotSegmentRejectingDirective;
import org.eclipse.ditto.gateway.service.endpoints.directives.EncodingEnsuringDirective;
import org.eclipse.ditto.gateway.service.endpoints.directives.HttpsEnsuringDirective;
import org.eclipse.ditto.gateway.service.endpoints.directives.RequestResultLoggingDirective;
import org.eclipse.ditto.gateway.service.endpoints.directives.RequestTimeoutHandlingDirective;
import org.eclipse.ditto.gateway.service.endpoints.directives.RequestTracingDirective;
import org.eclipse.ditto.gateway.service.endpoints.directives.auth.GatewayAuthenticationDirective;
import org.eclipse.ditto.gateway.service.endpoints.routes.checkpermissions.CheckPermissionsRoute;
import org.eclipse.ditto.gateway.service.endpoints.routes.cloudevents.CloudEventsRoute;
import org.eclipse.ditto.gateway.service.endpoints.routes.connections.ConnectionsRoute;
import org.eclipse.ditto.gateway.service.endpoints.routes.devops.DevOpsRoute;
import org.eclipse.ditto.gateway.service.endpoints.routes.health.CachingHealthRoute;
import org.eclipse.ditto.gateway.service.endpoints.routes.policies.PoliciesRoute;
import org.eclipse.ditto.gateway.service.endpoints.routes.sse.SseRouteBuilder;
import org.eclipse.ditto.gateway.service.endpoints.routes.stats.StatsRoute;
import org.eclipse.ditto.gateway.service.endpoints.routes.status.OverallStatusRoute;
import org.eclipse.ditto.gateway.service.endpoints.routes.things.ThingsRoute;
import org.eclipse.ditto.gateway.service.endpoints.routes.thingsearch.ThingSearchRoute;
import org.eclipse.ditto.gateway.service.endpoints.routes.timeseries.TimeseriesRoute;
import org.eclipse.ditto.gateway.service.endpoints.routes.websocket.WebSocketRouteBuilder;
import org.eclipse.ditto.gateway.service.endpoints.routes.whoami.WhoamiRoute;
import org.eclipse.ditto.gateway.service.endpoints.routes.wot.WotDiscoveryThingDirectoryRoute;
import org.eclipse.ditto.gateway.service.endpoints.utils.DittoRejectionHandlerFactory;
import org.eclipse.ditto.gateway.service.security.authentication.AuthenticationResult;
import org.eclipse.ditto.gateway.service.util.config.endpoints.HttpConfig;
import org.eclipse.ditto.gateway.service.util.config.endpoints.WotDirectoryConfig;
import org.eclipse.ditto.internal.utils.health.routes.StatusRoute;
import org.eclipse.ditto.internal.utils.protocol.ProtocolAdapterProvider;
import org.eclipse.ditto.protocol.adapter.ProtocolAdapter;

import scala.Function1;
import scala.compat.java8.FutureConverters;
import scala.concurrent.Future;

/**
 * Builder for creating Pekko HTTP routes for {@code /}.
 */
public final class RootRoute extends AllDirectives {

    static final String HTTP_PATH_API_PREFIX = "api";
    static final String WS_PATH_PREFIX = "ws";

    private final StatusRoute ownStatusRoute;
    private final OverallStatusRoute overallStatusRoute;
    private final CachingHealthRoute cachingHealthRoute;
    private final DevOpsRoute devopsRoute;
    private final WotDiscoveryThingDirectoryRoute wotDiscoveryThingDirectoryRoute;

    private final PoliciesRoute policiesRoute;
    private final SseRouteBuilder sseThingsRouteBuilder;
    private final ThingsRoute thingsRoute;
    private final TimeseriesRoute timeseriesRoute;
    private final ThingSearchRoute thingSearchRoute;
    private final ConnectionsRoute connectionsRoute;
    private final WebSocketRouteBuilder websocketRouteBuilder;
    private final StatsRoute statsRoute;
    private final WhoamiRoute whoamiRoute;
    private final CheckPermissionsRoute checkPermissionsRoute;
    private final CloudEventsRoute cloudEventsRoute;

    private final CustomApiRoutesProvider customApiRoutesProvider;
    private final RouteBaseProperties routeBaseProperties;
    private final GatewayAuthenticationDirective apiAuthenticationDirective;
    private final GatewayAuthenticationDirective wsAuthenticationDirective;
    private final CorsEnablingDirective corsDirective;
    private final HttpsEnsuringDirective httpsDirective;
    private final RequestTimeoutHandlingDirective requestTimeoutHandlingDirective;
    private final ExceptionHandler exceptionHandler;
    private final Map<Integer, JsonSchemaVersion> supportedSchemaVersions;
    private final ProtocolAdapterProvider protocolAdapterProvider;
    private final Function<DittoRuntimeException, HttpResponse> dreToHttpResponse;
    private final CustomHeadersHandler customHeadersHandler;
    private final RejectionHandler rejectionHandler;
    private final RootRouteHeadersStepBuilder rootRouteHeadersStepBuilder;
    private final DittoHeadersValidator dittoHeadersValidator;
    private final WotDirectoryConfig wotDirectoryConfig;

    private RootRoute(final Builder builder) {
        final HttpConfig httpConfig = builder.httpConfig;
        ownStatusRoute = builder.statusRoute;
        overallStatusRoute = builder.overallStatusRoute;
        cachingHealthRoute = builder.cachingHealthRoute;
        devopsRoute = builder.devopsRoute;
        wotDiscoveryThingDirectoryRoute = builder.wotDiscoveryThingDirectoryRoute;
        policiesRoute = builder.policiesRoute;
        sseThingsRouteBuilder = builder.sseThingsRouteBuilder;
        thingsRoute = builder.thingsRoute;
        timeseriesRoute = builder.timeseriesRoute;
        thingSearchRoute = builder.thingSearchRoute;
        connectionsRoute = builder.connectionsRoute;
        websocketRouteBuilder = builder.websocketRouteBuilder;
        statsRoute = builder.statsRoute;
        whoamiRoute = builder.whoamiRoute;
        checkPermissionsRoute = builder.checkPermissionsRoute;
        cloudEventsRoute = builder.cloudEventsRoute;
        customApiRoutesProvider = builder.customApiRoutesProvider;
        routeBaseProperties = builder.routeBaseProperties;
        apiAuthenticationDirective = builder.httpAuthenticationDirective;
        wsAuthenticationDirective = builder.wsAuthenticationDirective;
        requestTimeoutHandlingDirective = RequestTimeoutHandlingDirective.getInstance(httpConfig);
        httpsDirective = HttpsEnsuringDirective.getInstance(httpConfig);
        corsDirective = CorsEnablingDirective.getInstance(httpConfig);
        supportedSchemaVersions = new HashMap<>(builder.supportedSchemaVersions);
        protocolAdapterProvider = builder.protocolAdapterProvider;
        dreToHttpResponse = DittoRuntimeExceptionToHttpResponse.getInstance(builder.headerTranslator);
        exceptionHandler = null != builder.exceptionHandler
                ? builder.exceptionHandler
                : RootRouteExceptionHandler.getInstance(dreToHttpResponse);
        customHeadersHandler = builder.customHeadersHandler;
        rejectionHandler = builder.rejectionHandler;
        rootRouteHeadersStepBuilder = RootRouteHeadersStepBuilder.getInstance(builder.headerTranslator,
                QueryParametersToHeadersMap.getInstance(httpConfig),
                customHeadersHandler);
        dittoHeadersValidator = builder.dittoHeadersValidator;
        wotDirectoryConfig = builder.wotDirectoryConfig;
    }

    public static RootRouteBuilder getBuilder(final HttpConfig httpConfig) {
        return new Builder(httpConfig)
                .customHeadersHandler(NoopCustomHeadersHandler.getInstance())
                .rejectionHandler(DittoRejectionHandlerFactory.createInstance());
    }

    private static Route newRouteInstance(final Builder builder) {
        final RootRoute rootRoute = new RootRoute(builder);
        return rootRoute.buildRoute();
    }

    private Route buildRoute() {
        return wrapWithRootDirectives(correlationId ->
                parameterMap(queryParameters ->
                        extractRequestContext(ctx ->
                                concat(
                                        statsRoute.buildStatsRoute(correlationId), // /stats
                                        cachingHealthRoute.buildHealthRoute(), // /health
                                        connections(ctx, correlationId, queryParameters), // /api/2/connections
                                        api(ctx, correlationId, queryParameters), // /api
                                        ws(ctx, correlationId, queryParameters), // /ws
                                        ownStatusRoute.buildStatusRoute(), // /status
                                        overallStatusRoute.buildOverallStatusRoute(correlationId), // /overall
                                        devopsRoute.buildDevOpsRoute(ctx, correlationId, queryParameters), // /devops
                                        wotDiscovery(ctx, correlationId, queryParameters) // /.well-known/wot
                                )
                        )
                )
        );
    }

    /*
     * Describes {@code /.well-known/wot} route for WoT Discovery Thing Directory.
     *
     * @return route for WoT Discovery Thing Directory.
     */
    private Route wotDiscovery(final RequestContext ctx, final CharSequence correlationId,
            final Map<String, String> queryParameters) {

        final DittoHeaders basicHeaders = DittoHeaders.newBuilder()
                .correlationId(correlationId)
                .build();

        if (wotDirectoryConfig.isAuthenticationRequired()) {
            return withDittoHeaders(
                    rootRouteHeadersStepBuilder.withInitialDittoHeadersBuilder(
                                    DittoHeaders.newBuilder()
                                            .correlationId(correlationId)
                            )
                            .withRequestContext(ctx)
                            .withQueryParameters(queryParameters)
                            .build(CustomHeadersHandler.RequestType.API),
                    dittoHeaders ->
                            apiAuthentication(dittoHeaders, auth ->
                                    wotDiscoveryThingDirectoryRoute.buildRoute(ctx, auth.getDittoHeaders())
                            )
            );
        } else {
            return wotDiscoveryThingDirectoryRoute.buildRoute(ctx, basicHeaders);
        }
    }

    private Route wrapWithRootDirectives(final Function<String, Route> rootRoute) {

        final Function<Function<String, Route>, Route> outerRouteProvider = innerRouteProvider ->
                /* the outer handleExceptions is for handling exceptions in the directives wrapping the rootRoute
                   (which normally should not occur */
                extractActorSystem(actorSystem ->
                        handleExceptions(exceptionHandler, () ->
                                CorrelationIdEnsuringDirective.ensureCorrelationId(
                                        correlationId -> requestTimeoutHandlingDirective
                                                .handleRequestTimeout(correlationId, () ->
                                                        RequestTracingDirective.traceRequest(
                                                                () -> RequestResultLoggingDirective.logRequestResult(
                                                                        correlationId,
                                                                        () -> innerRouteProvider.apply(correlationId)
                                                                ),
                                                                correlationId,
                                                                actorSystem
                                                        )
                                                )
                                )
                        )
                );


        final Function<String, Route> innerRouteProvider = correlationId ->
                EncodingEnsuringDirective.ensureEncoding(() ->
                        /* dot segments are silently removed by pekko, so a proxy in front of the gateway could
                           route the same raw path to a different location than the gateway does */
                        DotSegmentRejectingDirective.rejectDotSegments(() ->
                                httpsDirective.ensureHttps(correlationId, () ->
                                        corsDirective.enableCors(() ->
                                                /* handling the rejections is done by pekko automatically, but if we
                                                   do it here explicitly, we are able to log the status code for the
                                                   rejection (e.g. 404 or 405) in a wrapping directive. */
                                                handleRejections(rejectionHandler, () ->
                                                        /* the inner handleExceptions is for handling exceptions
                                                           occurring in the route route. It makes sure that the
                                                           wrapping directives such as addSecurityResponseHeaders
                                                           are even called in an error case in the route route. */
                                                        handleExceptions(exceptionHandler, () ->
                                                                rootRoute.apply(correlationId)
                                                        )
                                                )
                                        )
                                )
                        )
                );
        return outerRouteProvider.apply(innerRouteProvider);
    }

    /*
     * Describes {@code /api/2/connections} route.
     *
     * @return route for API resource.
     */
    private Route connections(final RequestContext ctx, final String correlationId,
            final Map<String, String> queryParameters) {

        return rawPathPrefix(PathMatchers.slash().concat(HTTP_PATH_API_PREFIX), () -> // /api
                ensureSchemaVersion(apiVersion ->  // /api/<apiVersion>
                        rawPathPrefixTest(PathMatchers.slash().concat(ConnectionsRoute.PATH_CONNECTIONS),
                                () -> // /api/<apiVersion>/connections
                                        withDittoHeaders(rootRouteHeadersStepBuilder.withInitialDittoHeadersBuilder(
                                                                DittoHeaders.newBuilder()
                                                                        .schemaVersion(apiVersion)
                                                                        .correlationId(correlationId)
                                                                        .putHeader(DittoHeaderDefinition.DITTO_SUDO.getKey(),
                                                                                Boolean.TRUE.toString())
                                                        )
                                                        .withRequestContext(ctx)
                                                        .withQueryParameters(queryParameters)
                                                        .build(CustomHeadersHandler.RequestType.API),
                                                dittoHeaders -> connectionsRoute.buildConnectionsRoute(ctx,
                                                        dittoHeaders)
                                        ).seal()
                                // sealing here is important as we don't want to fall back to other routes if devops auth failed
                        )
                )
        );
    }

    /*
     * Describes {@code /api} route.
     *
     * @return route for API resource.
     */
    private Route api(final RequestContext ctx, final CharSequence correlationId,
            final Map<String, String> queryParameters) {

        return rawPathPrefix(PathMatchers.slash().concat(HTTP_PATH_API_PREFIX), () -> // /api
                ensureSchemaVersion(apiVersion ->  // /api/<apiVersion>
                        withDittoHeaders(
                                rootRouteHeadersStepBuilder.withInitialDittoHeadersBuilder(
                                                DittoHeaders.newBuilder()
                                                        .schemaVersion(apiVersion)
                                                        .correlationId(correlationId)
                                        )
                                        .withRequestContext(ctx)
                                        .withQueryParameters(queryParameters)
                                        .build(CustomHeadersHandler.RequestType.API),
                                dittoHeaders ->
                                        customApiRoutesProvider
                                                .unauthorized(routeBaseProperties, apiVersion, correlationId)
                                                .orElse(apiAuthentication(dittoHeaders, auth ->
                                                                buildApiSubRoutes(ctx, auth.getDittoHeaders(), auth)
                                                        )
                                                )
                        )
                )
        );
    }

    private Route ensureSchemaVersion(final Function<JsonSchemaVersion, Route> inner) {
        return rawPathPrefix(PathMatchers.slash().concat(PathMatchers.integerSegment()),
                apiVersion -> { // /xx/<schemaVersion>
                    @Nullable final JsonSchemaVersion jsonSchemaVersion = supportedSchemaVersions.get(apiVersion);
                    if (null == jsonSchemaVersion) {
                        final DittoRuntimeException dre = CommandNotSupportedException.newBuilder(apiVersion).build();
                        return complete(dreToHttpResponse.apply(dre));
                    }
                    try {
                        return inner.apply(jsonSchemaVersion);
                    } catch (final RuntimeException e) {
                        throw e; // rethrow RuntimeExceptions
                    } catch (final Exception e) {
                        throw new IllegalStateException("Unexpected checked exception", e);
                    }
                });
    }

    private Route apiAuthentication(final DittoHeaders dittoHeaders,
            final Function<AuthenticationResult, Route> inner) {
        return apiAuthenticationDirective.authenticate(dittoHeaders, dittoHeadersValidator, inner);
    }

    private Route buildApiSubRoutes(final RequestContext ctx, final DittoHeaders dittoHeaders,
            final AuthenticationResult authenticationResult) {

        final Route customApiSubRoutes = customApiRoutesProvider.authorized(routeBaseProperties, dittoHeaders);

        return concat(
                // /api/{apiVersion}/policies
                policiesRoute.buildPoliciesRoute(ctx, dittoHeaders, authenticationResult),
                // /api/{apiVersion}/things SSE support
                buildSseThingsRoute(ctx, dittoHeaders),
                // /api/{apiVersion}/things
                thingsRoute.buildThingsRoute(ctx, dittoHeaders),
                // /api/{apiVersion}/timeseries
                timeseriesRoute.buildTimeseriesRoute(ctx, dittoHeaders),
                // /api/{apiVersion}/search/things
                thingSearchRoute.buildSearchRoute(ctx, dittoHeaders),
                // /api/{apiVersion}/whoami
                whoamiRoute.buildWhoamiRoute(ctx, dittoHeaders),
                // /api/{apiVersion}/checkPermissions
                checkPermissionsRoute.buildCheckPermissionsRoute(ctx, dittoHeaders),
                // /api/{apiVersion}/cloudevents
                cloudEventsRoute.buildCloudEventsRoute(ctx, dittoHeaders)
        ).orElse(customApiSubRoutes);
    }

    private Route buildSseThingsRoute(final RequestContext ctx, final DittoHeaders dittoHeaders) {

        return handleExceptions(exceptionHandler,
                () -> sseThingsRouteBuilder.build(ctx,
                        () -> overwriteDittoHeadersForSse(ctx, dittoHeaders)));
    }

    private CompletionStage<DittoHeaders> overwriteDittoHeadersForSse(final RequestContext ctx,
            final DittoHeaders dittoHeaders) {

        final String correlationId = dittoHeaders.getCorrelationId().orElseGet(() -> UUID.randomUUID().toString());

        return customHeadersHandler.handleCustomHeaders(correlationId, ctx, CustomHeadersHandler.RequestType.SSE,
                dittoHeaders);
    }

    /*
     * Describes {@code /ws} route.
     *
     * @return route for Websocket resource.
     */
    private Route ws(final RequestContext ctx, final CharSequence correlationId,
            final Map<String, String> queryParameters) {
        return rawPathPrefix(PathMatchers.slash().concat(WS_PATH_PREFIX), () -> // /ws
                ensureSchemaVersion(wsVersion -> // /ws/<wsVersion>
                        withDittoHeaders(
                                rootRouteHeadersStepBuilder.withInitialDittoHeadersBuilder(
                                                DittoHeaders.newBuilder()
                                                        .schemaVersion(wsVersion)
                                                        .correlationId(correlationId)
                                        )
                                        .withRequestContext(ctx)
                                        .withQueryParameters(queryParameters)
                                        .build(CustomHeadersHandler.RequestType.WS),
                                dittoHeaders ->
                                        wsAuthentication(dittoHeaders, auth -> {
                                            @Nullable final String userAgent = getUserAgentOrNull(ctx);
                                            final ProtocolAdapter chosenProtocolAdapter =
                                                    protocolAdapterProvider.getProtocolAdapter(userAgent);
                                            return websocketRouteBuilder.build(wsVersion, correlationId,
                                                    auth.getDittoHeaders(),
                                                    chosenProtocolAdapter, ctx);
                                        })
                        )
                )
        );
    }

    private Route wsAuthentication(final DittoHeaders dittoHeaders,
            final Function<AuthenticationResult, Route> inner) {
        return wsAuthenticationDirective.authenticate(dittoHeaders, dittoHeadersValidator, inner);
    }

    @Nullable
    private static String getUserAgentOrNull(final RequestContext requestContext) {
        final HttpRequest request = requestContext.getRequest();
        for (final HttpHeader header : request.getHeaders()) {

            // find user-agent: HTTP header names are case-insensitive
            if ("user-agent".equalsIgnoreCase(header.name())) {
                return header.value();
            }
        }
        return null;
    }

    private Route withDittoHeaders(final CompletionStage<DittoHeaders> dittoHeadersPromise,
            final Function<DittoHeaders, Route> inner) {

        return handleExceptions(exceptionHandler,
                () -> javaFunctionToRoute(
                        requestContext -> dittoHeadersPromise
                                .thenApply(inner)
                                .thenCompose(route -> routeToJavaFunction(route).apply(requestContext))));
    }

    private static Route javaFunctionToRoute(final Function<org.apache.pekko.http.scaladsl.server.RequestContext,
            CompletionStage<RouteResult>> function) {

        final Function1<org.apache.pekko.http.scaladsl.server.RequestContext, Future<RouteResult>> scalaFunction =
                new PFBuilder<org.apache.pekko.http.scaladsl.server.RequestContext, Future<RouteResult>>()
                        .matchAny(scalaRequestContext -> FutureConverters.toScala(function.apply(scalaRequestContext)))
                        .build();
        return RouteAdapter.asJava(scalaFunction);
    }

    private static Function<org.apache.pekko.http.scaladsl.server.RequestContext, CompletionStage<RouteResult>> routeToJavaFunction(
            final Route route) {

        return scalaRequestContext ->
                scala.compat.java8.FutureConverters.toJava(route.asScala().apply(scalaRequestContext));
    }

    @NotThreadSafe
    private static final class Builder implements RootRouteBuilder {

        private final HttpConfig httpConfig;
        private StatusRoute statusRoute;
        private OverallStatusRoute overallStatusRoute;
        private CachingHealthRoute cachingHealthRoute;
        private DevOpsRoute devopsRoute;
        private WotDiscoveryThingDirectoryRoute wotDiscoveryThingDirectoryRoute;

        private PoliciesRoute policiesRoute;
        private SseRouteBuilder sseThingsRouteBuilder;
        private ThingsRoute thingsRoute;
        private TimeseriesRoute timeseriesRoute;
        private ThingSearchRoute thingSearchRoute;
        private ConnectionsRoute connectionsRoute;
        private WebSocketRouteBuilder websocketRouteBuilder;
        private StatsRoute statsRoute;
        private WhoamiRoute whoamiRoute;
        private CheckPermissionsRoute checkPermissionsRoute;
        private CloudEventsRoute cloudEventsRoute;

        private CustomApiRoutesProvider customApiRoutesProvider;
        private RouteBaseProperties routeBaseProperties;
        private GatewayAuthenticationDirective httpAuthenticationDirective;
        private GatewayAuthenticationDirective wsAuthenticationDirective;
        private ExceptionHandler exceptionHandler;
        private final Map<Integer, JsonSchemaVersion> supportedSchemaVersions = new HashMap<>();
        private ProtocolAdapterProvider protocolAdapterProvider;
        private HeaderTranslator headerTranslator;
        private CustomHeadersHandler customHeadersHandler;
        private RejectionHandler rejectionHandler;

        private DittoHeadersValidator dittoHeadersValidator;
        private WotDirectoryConfig wotDirectoryConfig;

        private Builder(final HttpConfig httpConfig) {
            this.httpConfig = httpConfig;
        }

        @Override
        public RootRouteBuilder statusRoute(final StatusRoute route) {
            statusRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder overallStatusRoute(final OverallStatusRoute route) {
            overallStatusRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder cachingHealthRoute(final CachingHealthRoute route) {
            cachingHealthRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder devopsRoute(final DevOpsRoute route) {
            devopsRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder wotDiscoveryThingDirectoryRoute(final WotDiscoveryThingDirectoryRoute route) {
            wotDiscoveryThingDirectoryRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder wotDirectoryConfig(final WotDirectoryConfig config) {
            wotDirectoryConfig = config;
            return this;
        }

        @Override
        public RootRouteBuilder policiesRoute(final PoliciesRoute route) {
            policiesRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder sseThingsRoute(final SseRouteBuilder sseThingsRouteBuilder) {
            this.sseThingsRouteBuilder = sseThingsRouteBuilder;
            return this;
        }

        @Override
        public RootRouteBuilder thingsRoute(final ThingsRoute route) {
            thingsRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder timeseriesRoute(final TimeseriesRoute route) {
            timeseriesRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder thingSearchRoute(final ThingSearchRoute route) {
            thingSearchRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder connectionsRoute(final ConnectionsRoute route) {
            connectionsRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder websocketRoute(final WebSocketRouteBuilder websocketRouteBuilder) {
            this.websocketRouteBuilder = websocketRouteBuilder;
            return this;
        }

        @Override
        public RootRouteBuilder statsRoute(final StatsRoute route) {
            statsRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder whoamiRoute(final WhoamiRoute route) {
            whoamiRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder checkPermissionsRoute(final CheckPermissionsRoute route) {
            checkPermissionsRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder cloudEventsRoute(final CloudEventsRoute route) {
            cloudEventsRoute = route;
            return this;
        }

        @Override
        public RootRouteBuilder customApiRoutesProvider(final CustomApiRoutesProvider provider,
                final RouteBaseProperties routeBaseProperties) {

            customApiRoutesProvider = provider;
            this.routeBaseProperties = routeBaseProperties;
            return this;
        }

        @Override
        public RootRouteBuilder httpAuthenticationDirective(final GatewayAuthenticationDirective directive) {
            httpAuthenticationDirective = directive;
            return this;
        }

        @Override
        public RootRouteBuilder wsAuthenticationDirective(final GatewayAuthenticationDirective directive) {
            wsAuthenticationDirective = directive;
            return this;
        }

        @Override
        public RootRouteBuilder exceptionHandler(final ExceptionHandler handler) {
            exceptionHandler = handler;
            return this;
        }

        @Override
        public RootRouteBuilder supportedSchemaVersions(final Collection<JsonSchemaVersion> versions) {
            checkNotNull(versions, "versions");
            versions.forEach(schemaVersion -> supportedSchemaVersions.put(schemaVersion.toInt(), schemaVersion));
            return this;
        }

        @Override
        public RootRouteBuilder protocolAdapterProvider(final ProtocolAdapterProvider provider) {
            protocolAdapterProvider = provider;
            return this;
        }

        @Override
        public RootRouteBuilder headerTranslator(final HeaderTranslator translator) {
            headerTranslator = translator;
            return this;
        }

        @Override
        public RootRouteBuilder customHeadersHandler(final CustomHeadersHandler handler) {
            customHeadersHandler = handler;
            return this;
        }

        @Override
        public RootRouteBuilder rejectionHandler(final RejectionHandler handler) {
            rejectionHandler = handler;
            return this;
        }

        @Override
        public RootRouteBuilder dittoHeadersValidator(final DittoHeadersValidator dittoHeadersValidator) {
            this.dittoHeadersValidator = dittoHeadersValidator;
            return this;
        }

        @Override
        public Route build() {
            return newRouteInstance(this);
        }

    }

}
