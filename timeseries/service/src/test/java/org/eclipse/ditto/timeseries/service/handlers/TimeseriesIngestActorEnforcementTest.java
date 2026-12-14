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
package org.eclipse.ditto.timeseries.service.handlers;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import javax.annotation.Nullable;

import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.ActorSystem;
import org.apache.pekko.actor.Props;
import org.apache.pekko.testkit.TestProbe;
import org.apache.pekko.testkit.javadsl.TestKit;
import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.auth.AuthorizationSubject;
import org.eclipse.ditto.base.model.auth.DittoAuthorizationContextType;
import org.eclipse.ditto.base.model.exceptions.DittoInternalErrorException;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.internal.utils.cache.entry.Entry;
import org.eclipse.ditto.internal.utils.cluster.StopShardedActor;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcerProvider;
import org.eclipse.ditto.policies.model.PoliciesModelFactory;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.enforcers.Enforcer;
import org.eclipse.ditto.policies.model.enforcers.PolicyEnforcers;
import org.eclipse.ditto.things.api.Permission;
import org.eclipse.ditto.things.api.commands.sudo.SudoRetrieveThing;
import org.eclipse.ditto.things.api.commands.sudo.SudoRetrieveThingResponse;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.things.model.ThingsModelFactory;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingNotModifiableException;
import org.eclipse.ditto.timeseries.api.HealthStatus;
import org.eclipse.ditto.timeseries.api.RetentionTiers;
import org.eclipse.ditto.timeseries.api.TimeseriesAdapter;
import org.eclipse.ditto.timeseries.model.TimeseriesDataPoint;
import org.eclipse.ditto.timeseries.model.TimeseriesDataInvalidException;
import org.eclipse.ditto.timeseries.model.TimeseriesDataSeries;
import org.eclipse.ditto.timeseries.model.TimeseriesDataValue;
import org.eclipse.ditto.timeseries.model.TimeseriesQuery;
import org.eclipse.ditto.timeseries.model.TimeseriesQueryResult;
import org.eclipse.ditto.timeseries.model.TimeseriesResultMeta;
import org.eclipse.ditto.timeseries.model.signals.commands.RetrieveTimeseries;
import org.eclipse.ditto.timeseries.model.signals.commands.RetrieveTimeseriesResponse;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesData;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesDataResponse;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import com.typesafe.config.ConfigFactory;

/**
 * Unit tests for the {@link TimeseriesIngestActor} read-path enforcement chain
 * — {@link RetrieveTimeseries} → {@code SudoRetrieveThing} → {@link PolicyEnforcer} lookup →
 * per-path permission verification. The persistent ingest path is covered separately by
 * {@link TimeseriesIngestActorTest}; here we only exercise the production-wiring branch where
 * both {@code thingsShardRegion} and {@code policyEnforcerProvider} are non-null.
 * <p>
 * Each scenario is one row of the truth table the enforcement code traverses
 * ({@code TimeseriesIngestActor#authorizeAndQuery} → {@code enforce} →
 * {@code resolveSudoReply} / {@code loadEnforcer} / {@code verifyPaths}).
 */
public final class TimeseriesIngestActorEnforcementTest {

    private static final ThingId THING_ID = ThingId.of("org.eclipse.ditto", "sensor-1");
    private static final PolicyId POLICY_ID = PolicyId.of("org.eclipse.ditto", "sensor-policy");
    private static final JsonPointer PATH = JsonPointer.of("/features/env/properties/temperature");
    private static final String SUBJECT_ID = "integration:ditto";
    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-01-02T00:00:00Z");

    private static ActorSystem actorSystem;

    @BeforeClass
    public static void beforeClass() {
        actorSystem = ActorSystem.create("TimeseriesIngestActorEnforcementTest",
                ConfigFactory.load("test.conf"));
    }

    @AfterClass
    public static void afterClass() {
        if (actorSystem != null) {
            TestKit.shutdownActorSystem(actorSystem);
            actorSystem = null;
        }
    }

    @Test
    public void grantedSubjectReceivesResponse() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final PolicyEnforcerProvider provider = stubProvider(policyEnforcerWithGrant(Permission.READ_TS));
            final ActorRef actor = startEntity(thingsShard.ref(), provider, recordingAdapter(),
                    false, "granted-thing");

            actor.tell(retrieveTimeseries(authHeaders("granted-cid")), getRef());

            // Respond to the SudoRetrieveThing ask with a Thing that references the test policy.
            thingsShard.expectMsgClass(SudoRetrieveThing.class);
            thingsShard.reply(SudoRetrieveThingResponse.of(
                    thingWithPolicy(THING_ID, POLICY_ID).toJson(), DittoHeaders.empty()));

            // The adapter returns empty results; what matters is that enforcement let us through.
            final RetrieveTimeseriesResponse response = expectMsgClass(RetrieveTimeseriesResponse.class);
            assertThat((Object) response.getEntityId()).isEqualTo(THING_ID);
            assertThat(response.getDittoHeaders().getCorrelationId()).contains("granted-cid");
        }};
    }

    @Test
    public void tagFilterOnFieldWithoutReadIsDenied() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final PolicyEnforcerProvider provider = stubProvider(policyEnforcerWithGrant(Permission.READ_TS));
            final ActorRef actor = startEntity(thingsShard.ref(), provider, recordingAdapter(),
                    false, "tag-filter-denied");

            actor.tell(retrieveTimeseriesWithTagFilter(authHeaders("tag-denied-cid")), getRef());

            thingsShard.expectMsgClass(SudoRetrieveThing.class);
            thingsShard.reply(SudoRetrieveThingResponse.of(
                    thingWithPolicy(THING_ID, POLICY_ID).toJson(), DittoHeaders.empty()));

            expectMsgClass(ThingNotAccessibleException.class);
        }};
    }

    @Test
    public void tagFilterOnFieldWithReadIsAllowed() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final PolicyEnforcerProvider provider =
                    stubProvider(policyEnforcerWithGrant(Permission.READ + "\", \"" + Permission.READ_TS));
            final ActorRef actor = startEntity(thingsShard.ref(), provider, recordingAdapter(),
                    false, "tag-filter-allowed");

            actor.tell(retrieveTimeseriesWithTagFilter(authHeaders("tag-allowed-cid")), getRef());

            thingsShard.expectMsgClass(SudoRetrieveThing.class);
            thingsShard.reply(SudoRetrieveThingResponse.of(
                    thingWithPolicy(THING_ID, POLICY_ID).toJson(), DittoHeaders.empty()));

            expectMsgClass(RetrieveTimeseriesResponse.class);
        }};
    }

    @Test
    public void subjectWithoutRequiredPermissionGets404() {
        // The hard rule (auth-authz.md): authorization failure surfaces as 404 ThingNotAccessibleException,
        // never 403 — 403 would leak existence to a subject that can't read the resource.
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            // Policy grants READ but not READ_TS — under strict mode (default) this is denial.
            final PolicyEnforcerProvider provider = stubProvider(policyEnforcerWithGrant(Permission.READ));
            final ActorRef actor = startEntity(thingsShard.ref(), provider, recordingAdapter(),
                    false, "denied-thing");

            actor.tell(retrieveTimeseries(authHeaders("denied-cid")), getRef());

            thingsShard.expectMsgClass(SudoRetrieveThing.class);
            thingsShard.reply(SudoRetrieveThingResponse.of(
                    thingWithPolicy(THING_ID, POLICY_ID).toJson(), DittoHeaders.empty()));

            final ThingNotAccessibleException denial = expectMsgClass(ThingNotAccessibleException.class);
            assertThat(denial.getMessage()).contains(THING_ID.toString());
            assertThat(denial.getDittoHeaders().getCorrelationId()).contains("denied-cid");
        }};
    }

    @Test
    public void simplifiedReadPermissionUnlocksTimeseriesWhenConfigured() {
        // When the deployment opts into simplifiedReadPermission=true, a plain READ grant
        // suffices — the "simplified" mode in the two-mode contract. Verifies that the
        // boolean toggle actually drives the check (no hard-coded READ_TS).
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final PolicyEnforcerProvider provider = stubProvider(policyEnforcerWithGrant(Permission.READ));
            final ActorRef actor = startEntity(thingsShard.ref(), provider, recordingAdapter(),
                    true, "simplified-thing");

            actor.tell(retrieveTimeseries(authHeaders("simplified-cid")), getRef());

            thingsShard.expectMsgClass(SudoRetrieveThing.class);
            thingsShard.reply(SudoRetrieveThingResponse.of(
                    thingWithPolicy(THING_ID, POLICY_ID).toJson(), DittoHeaders.empty()));

            expectMsgClass(RetrieveTimeseriesResponse.class);
        }};
    }

    @Test
    public void thingNotFoundProducesNotAccessible() {
        // SudoRetrieveThing reply is the not-accessible exception itself — the actor must surface it
        // back to the caller as-is (with the right correlation id).
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final PolicyEnforcerProvider provider = stubProvider(policyEnforcerWithGrant(Permission.READ_TS));
            final ActorRef actor = startEntity(thingsShard.ref(), provider, recordingAdapter(),
                    false, "not-found-thing");

            actor.tell(retrieveTimeseries(authHeaders("nf-cid")), getRef());

            thingsShard.expectMsgClass(SudoRetrieveThing.class);
            thingsShard.reply(ThingNotAccessibleException.newBuilder(THING_ID)
                    .dittoHeaders(authHeaders("nf-cid")).build());

            final ThingNotAccessibleException reply = expectMsgClass(ThingNotAccessibleException.class);
            assertThat(reply.getDittoHeaders().getCorrelationId()).contains("nf-cid");
        }};
    }

    @Test
    public void thingWithoutPolicyIdDeniesAccess() {
        // Configuration anomaly — but it must not leak that the thing exists. Deny with 404 in line
        // with the 404-not-403 discipline.
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final PolicyEnforcerProvider provider = stubProvider(policyEnforcerWithGrant(Permission.READ_TS));
            final ActorRef actor = startEntity(thingsShard.ref(), provider, recordingAdapter(),
                    false, "no-policy-thing");

            actor.tell(retrieveTimeseries(authHeaders("nopol-cid")), getRef());

            thingsShard.expectMsgClass(SudoRetrieveThing.class);
            // Thing without policyId — the loadEnforcer branch denies on the empty Optional.
            thingsShard.reply(SudoRetrieveThingResponse.of(
                    ThingsModelFactory.newThingBuilder().setId(THING_ID).build().toJson(),
                    DittoHeaders.empty()));

            expectMsgClass(ThingNotAccessibleException.class);
        }};
    }

    @Test
    public void enforcerProviderReturnsEmptyDeniesAccess() {
        // Cache miss + load failure on the policies-service side. The actor must not surface
        // "policy can't be loaded" — that's an existence leak; instead deny with 404.
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            // Provider returns Optional.empty() — same shape as a policy that no longer exists.
            final PolicyEnforcerProvider provider =
                    policyId -> CompletableFuture.completedFuture(Optional.empty());
            final ActorRef actor = startEntity(thingsShard.ref(), provider, recordingAdapter(),
                    false, "empty-enforcer-thing");

            actor.tell(retrieveTimeseries(authHeaders("empty-cid")), getRef());

            thingsShard.expectMsgClass(SudoRetrieveThing.class);
            thingsShard.reply(SudoRetrieveThingResponse.of(
                    thingWithPolicy(THING_ID, POLICY_ID).toJson(), DittoHeaders.empty()));

            expectMsgClass(ThingNotAccessibleException.class);
        }};
    }

    // ---------------------------------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------------------------------

    private ActorRef startEntity(final ActorRef thingsShard,
            final PolicyEnforcerProvider provider,
            final TimeseriesAdapter adapter,
            final boolean simplifiedReadPermission,
            final String actorNameSuffix) {

        // Cluster sharding sets the entity actor name to the entityId, and the actor URL-decodes
        // its own name to recover the ThingId — so the actor name must be a valid namespaced ID.
        // Each scenario gets a unique suffix so the test fixtures stay isolated.
        final ThingId entityId = ThingId.of("org.eclipse.ditto", "sensor-" + actorNameSuffix);
        return actorSystem.actorOf(
                Props.create(TimeseriesIngestActor.class, adapter, thingsShard, provider, simplifiedReadPermission,
                        TimeseriesIngestActor.DEFAULT_SHUTDOWN_TIMEOUT, RetentionTiers.disabled()),
                entityId.toString());
    }



    // ---------------------------------------------------------------------------------------------
    // Partial reads: READ_TS is per-property, so a denied path narrows the result rather than
    // failing the request (design doc section 6.3).
    // ---------------------------------------------------------------------------------------------

    /**
     * Two paths requested, one granted: the granted one comes back and the denied one is simply absent.
     * A missing series is visibly missing, so — unlike an aggregate — dropping it silently does not
     * misrepresent the answer.
     */
    @Test
    public void aDeniedPathIsDroppedRatherThanFailingTheWholeRead() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final PolicyEnforcerProvider provider =
                    stubProvider(policyEnforcerGrantingOnlyFirstPath(Permission.READ_TS));
            final PathCapturingAdapter adapter = new PathCapturingAdapter();
            final ActorRef actor = startEntity(thingsShard.ref(), provider, adapter,
                    false, "partial-read");

            actor.tell(retrieveTimeseries(authHeaders("partial-cid"), List.of(PATH, OTHER_PATH)),
                    getRef());
            thingsShard.expectMsgClass(SudoRetrieveThing.class);
            thingsShard.reply(SudoRetrieveThingResponse.of(
                    thingWithPolicy(THING_ID, POLICY_ID).toJson(), DittoHeaders.empty()));

            expectMsgClass(RetrieveTimeseriesResponse.class);
            // The backend must never be asked for the path the caller may not read.
            assertThat(adapter.queriedPaths).containsExactly(PATH);
        }};
    }

    /** When no requested path is readable the read still 404s, disclosing nothing. */
    @Test
    public void allPathsDeniedStillProduces404() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final PolicyEnforcerProvider provider =
                    stubProvider(policyEnforcerGrantingOnlyFirstPath(Permission.READ_TS));
            final ActorRef actor = startEntity(thingsShard.ref(), provider, recordingAdapter(),
                    false, "partial-none");

            actor.tell(retrieveTimeseries(authHeaders("none-cid"), List.of(OTHER_PATH)), getRef());
            thingsShard.expectMsgClass(SudoRetrieveThing.class);
            thingsShard.reply(SudoRetrieveThingResponse.of(
                    thingWithPolicy(THING_ID, POLICY_ID).toJson(), DittoHeaders.empty()));

            expectMsgClass(ThingNotAccessibleException.class);
        }};
    }

    /** All paths granted: the query reaches the backend unnarrowed. */
    @Test
    public void allPathsGrantedQueriesEveryRequestedPath() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final PolicyEnforcerProvider provider =
                    stubProvider(policyEnforcerWithGrant(Permission.READ_TS));
            final PathCapturingAdapter adapter = new PathCapturingAdapter();
            final ActorRef actor = startEntity(thingsShard.ref(), provider, adapter,
                    false, "partial-all");

            actor.tell(retrieveTimeseries(authHeaders("all-cid"), List.of(PATH, OTHER_PATH)), getRef());
            thingsShard.expectMsgClass(SudoRetrieveThing.class);
            thingsShard.reply(SudoRetrieveThingResponse.of(
                    thingWithPolicy(THING_ID, POLICY_ID).toJson(), DittoHeaders.empty()));

            expectMsgClass(RetrieveTimeseriesResponse.class);
            assertThat(adapter.queriedPaths).containsExactly(PATH, OTHER_PATH);
        }};
    }

    @Test
    public void aTagWhoseFieldIsNotReadableIsDroppedFromTheResult() {
        final Map<String, JsonValue> tags = readTags(policyEnforcerWithGrants(
                "thing:/", Permission.READ_TS, "thing:/attributes/floor", Permission.READ), "tags-partial");

        assertThat(tags).containsOnly(Map.entry("attributes/floor", JsonValue.of(2)));
    }

    @Test
    public void everyTagIsReturnedWithReadOnTheThing() {
        final Map<String, JsonValue> tags = readTags(
                policyEnforcerWithGrants(JsonPointer.empty(), Permission.READ_TS, Permission.READ), "tags-all");

        assertThat(tags).containsOnly(Map.entry("attributes/building", JsonValue.of("B1")),
                Map.entry("attributes/floor", JsonValue.of(2)));
    }

    @Test
    public void aTagWhoseFieldIsRevokedIsDroppedFromTheResult() {
        final Policy policy = PoliciesModelFactory.newPolicy("""
                {
                  "policyId": "org.eclipse.ditto:sensor-policy",
                  "entries": {
                    "DEFAULT": {
                      "subjects": { "%s": { "type": "test" } },
                      "resources": {
                        "thing:/": { "grant": ["READ", "READ_TS"], "revoke": [] },
                        "thing:/attributes/building": { "grant": [], "revoke": ["READ"] }
                      }
                    }
                  }
                }
                """.formatted(SUBJECT_ID));

        final Map<String, JsonValue> tags = readTags(PolicyEnforcer.of(policy), "tags-revoked");

        assertThat(tags).containsOnly(Map.entry("attributes/floor", JsonValue.of(2)));
    }

    @Test
    public void aStoredTagWithoutValidPathIsDroppedRatherThanFailingTheRead() {
        final Map<String, JsonValue> tags = readTags(
                policyEnforcerWithGrants(JsonPointer.empty(), Permission.READ_TS, Permission.READ), "tags-invalid",
                Map.of("attributes//x", JsonValue.of("x"), "attributes/floor", JsonValue.of(2)));

        assertThat(tags).containsOnly(Map.entry("attributes/floor", JsonValue.of(2)));
    }

    private Map<String, JsonValue> readTags(final PolicyEnforcer enforcer, final String actorNameSuffix) {
        return readTags(enforcer, actorNameSuffix,
                Map.of("attributes/building", JsonValue.of("B1"), "attributes/floor", JsonValue.of(2)));
    }

    private Map<String, JsonValue> readTags(final PolicyEnforcer enforcer, final String actorNameSuffix,
            final Map<String, JsonValue> storedTags) {

        final TestKit probe = new TestKit(actorSystem);
        final TestProbe thingsShard = new TestProbe(actorSystem);
        final TimeseriesAdapter adapter = new PathCapturingAdapter(storedTags);
        final ActorRef actor = startEntity(thingsShard.ref(), stubProvider(enforcer), adapter, false,
                actorNameSuffix);

        actor.tell(retrieveTimeseries(authHeaders(actorNameSuffix + "-cid")), probe.getRef());
        thingsShard.expectMsgClass(SudoRetrieveThing.class);
        thingsShard.reply(SudoRetrieveThingResponse.of(
                thingWithPolicy(THING_ID, POLICY_ID).toJson(), DittoHeaders.empty()));

        final RetrieveTimeseriesResponse response = probe.expectMsgClass(RetrieveTimeseriesResponse.class);
        assertThat(response.getResults()).hasSize(1);
        return response.getResults().get(0).getMeta().getTags();
    }

    private static PolicyEnforcer policyEnforcerWithGrants(final String resource, final String permission,
            final String otherResource, final String otherPermission) {

        final Policy policy = PoliciesModelFactory.newPolicy("""
                {
                  "policyId": "org.eclipse.ditto:sensor-policy",
                  "entries": {
                    "DEFAULT": {
                      "subjects": { "%s": { "type": "test" } },
                      "resources": {
                        "%s": { "grant": ["%s"], "revoke": [] },
                        "%s": { "grant": ["%s"], "revoke": [] }
                      }
                    }
                  }
                }
                """.formatted(SUBJECT_ID, resource, permission, otherResource, otherPermission));
        return PolicyEnforcer.of(policy);
    }

    /** Records the paths the adapter was actually asked for. */
    private static final class PathCapturingAdapter implements TimeseriesAdapter {

        private final Map<String, JsonValue> tags;
        private volatile List<JsonPointer> queriedPaths = List.of();

        private PathCapturingAdapter() {
            this(Map.of());
        }

        private PathCapturingAdapter(final Map<String, JsonValue> tags) {
            this.tags = tags;
        }

        @Override
        public CompletionStage<Void> initialize() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<Void> shutdown() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public HealthStatus getHealth() {
            return HealthStatus.UP;
        }

        @Override
        public CompletionStage<Void> write(final TimeseriesDataPoint dataPoint) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<List<TimeseriesQueryResult>> query(final TimeseriesQuery query) {
            queriedPaths = List.copyOf(query.getPaths());
            if (tags.isEmpty()) {
                return CompletableFuture.completedFuture(List.of());
            }
            return CompletableFuture.completedFuture(query.getPaths().stream()
                    .map(path -> TimeseriesQueryResult.of(query.getThingId(), path, query,
                            TimeseriesResultMeta.of(0, null, "number", tags, false, null), List.of()))
                    .toList());
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Modify path: WRITE on every path and tag field of the request, all-or-nothing.
    // ---------------------------------------------------------------------------------------------

    @Test
    public void modifyWithWriteGrantStoresEveryPoint() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null);
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(PATH, "READ", "WRITE")), adapter, false, "write-ok");

            actor.tell(modify(authHeaders("write-ok-cid"), series(PATH, FROM, FROM.plusSeconds(1))), getRef());
            replyWithThing(thingsShard);

            final ModifyTimeseriesDataResponse response = expectMsgClass(ModifyTimeseriesDataResponse.class);
            assertThat(response.getDittoHeaders().getCorrelationId()).contains("write-ok-cid");
            assertThat(adapter.written).hasSize(2);
            assertThat((Object) adapter.written.get(0).getThingId()).isEqualTo(THING_ID);
            assertThat((Object) adapter.written.get(0).getPath()).isEqualTo(PATH);
        }};
    }

    @Test
    public void modifyWithReadButNoWriteGets403AndStoresNothing() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null);
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(JsonPointer.empty(), "READ", "READ_TS")), adapter, false,
                    "write-readonly");

            actor.tell(modify(authHeaders("ro-cid"), series(PATH, FROM)), getRef());
            replyWithThing(thingsShard);

            expectMsgClass(ThingNotModifiableException.class);
            assertThat(adapter.written).isEmpty();
        }};
    }

    @Test
    public void modifyOfUnwritablePathByPartiallyEntitledSubjectGets403() {
        // Partial READ/WRITE on the Thing reveals its existence anyway, as for Thing modify commands.
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null);
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(OTHER_PATH, "READ", "WRITE")), adapter, false,
                    "write-unreadable");

            actor.tell(modify(authHeaders("nr-cid"), series(PATH, FROM)), getRef());
            replyWithThing(thingsShard);

            expectMsgClass(ThingNotModifiableException.class);
            assertThat(adapter.written).isEmpty();
        }};
    }

    @Test
    public void modifyBySubjectWithoutReadOrWriteGets404() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null);
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(JsonPointer.empty(), "READ_TS")), adapter, false,
                    "write-hidden");

            actor.tell(modify(authHeaders("hidden-cid"), series(PATH, FROM)), getRef());
            replyWithThing(thingsShard);

            expectMsgClass(ThingNotAccessibleException.class);
            assertThat(adapter.written).isEmpty();
        }};
    }

    @Test
    public void oneUnwritablePathRejectsTheWholeRequest() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null);
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(PATH, "READ", "WRITE")), adapter, false, "write-mixed");

            actor.tell(modify(authHeaders("mixed-cid"), series(PATH, FROM), series(OTHER_PATH, FROM)), getRef());
            replyWithThing(thingsShard);

            expectMsgClass(ThingNotModifiableException.class);
            assertThat(adapter.written).isEmpty();
        }};
    }

    @Test
    public void tagOnFieldWithoutWriteRejectsTheRequest() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null);
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(PATH, "READ", "WRITE")), adapter, false, "write-tag");
            final TimeseriesDataSeries tagged = TimeseriesDataSeries.of(PATH,
                    List.of(TimeseriesDataValue.of(FROM, JsonValue.of(1))),
                    Map.of("attributes/building", JsonValue.of("B")), null, 0L);

            actor.tell(modify(authHeaders("tag-cid"), tagged), getRef());
            replyWithThing(thingsShard);

            expectMsgClass(ThingNotModifiableException.class);
            assertThat(adapter.written).isEmpty();
        }};
    }

    @Test
    public void tagOnWritableFieldIsStoredWithoutLeadingSlash() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null);
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(JsonPointer.empty(), "READ", "WRITE")), adapter, false,
                    "write-tag-ok");
            final TimeseriesDataSeries tagged = TimeseriesDataSeries.of(PATH,
                    List.of(TimeseriesDataValue.of(FROM, JsonValue.of(1))),
                    Map.of("/attributes/building", JsonValue.of("B")), null, 0L);

            actor.tell(modify(authHeaders("tag-ok-cid"), tagged), getRef());
            replyWithThing(thingsShard);

            expectMsgClass(ModifyTimeseriesDataResponse.class);
            assertThat(adapter.written).hasSize(1);
            assertThat(adapter.written.get(0).getTags()).containsExactly(
                    Map.entry("attributes/building", JsonValue.of("B")));
        }};
    }

    @Test
    public void futureTimestampOfAnAuthorizedWriteIsRejected() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null);
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(PATH, "READ", "WRITE")), adapter, false, "write-future");

            actor.tell(modify(authHeaders("future-cid"), series(PATH, Instant.now().plus(Duration.ofMinutes(2)))),
                    getRef());
            replyWithThing(thingsShard);

            expectMsgClass(TimeseriesDataInvalidException.class);
            assertThat(adapter.written).isEmpty();
        }};
    }

    @Test
    public void timestampWithinTheAllowedClockSkewIsAccepted() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null);
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(PATH, "READ", "WRITE")), adapter, false, "write-skew");

            actor.tell(modify(authHeaders("skew-cid"), series(PATH, Instant.now().plusSeconds(30))), getRef());
            replyWithThing(thingsShard);

            expectMsgClass(ModifyTimeseriesDataResponse.class);
        }};
    }

    @Test
    public void adapterFailureSurfacesAsInternalError() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(new IllegalStateException("db down"));
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(PATH, "READ", "WRITE")), adapter, false, "write-fail");

            actor.tell(modify(authHeaders("fail-cid"), series(PATH, FROM)), getRef());
            replyWithThing(thingsShard);

            final DittoInternalErrorException error = expectMsgClass(DittoInternalErrorException.class);
            assertThat(error.getDittoHeaders().getCorrelationId()).contains("fail-cid");
        }};
    }

    @Test
    public void valueRejectedByBackendIs400() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter =
                    new WriteCapturingAdapter(new IllegalArgumentException("value out of range"));
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(PATH, "READ", "WRITE")), adapter, false, "write-reject");

            actor.tell(modify(authHeaders("reject-cid"), series(PATH, FROM)), getRef());
            replyWithThing(thingsShard);

            expectMsgClass(TimeseriesDataInvalidException.class);
        }};
    }

    @Test
    public void stopWaitsForApiWriteInProgress() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final CompletableFuture<Void> pendingWrite = new CompletableFuture<>();
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null, pendingWrite);
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(PATH, "READ", "WRITE")), adapter, false, "write-stop");
            watch(actor);

            actor.tell(modify(authHeaders("stop-cid"), series(PATH, FROM)), getRef());
            replyWithThing(thingsShard);
            awaitCond(() -> !adapter.written.isEmpty());
            actor.tell(new StopShardedActor(), ActorRef.noSender());

            expectNoMessage(scala.concurrent.duration.FiniteDuration.apply(300, "ms"));
            pendingWrite.complete(null);

            expectMsgClass(ModifyTimeseriesDataResponse.class);
            expectTerminated(actor);
        }};
    }

    @Test
    public void pointOlderThanRetentionIsRejectedAndNothingWritten() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null,
                    CompletableFuture.completedFuture(null), Duration.ofDays(90));
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(PATH, "READ", "WRITE")), adapter, false, "write-expired");
            final Instant now = Instant.now();

            actor.tell(modify(authHeaders("expired-cid"),
                    series(PATH, now.minus(Duration.ofDays(10)), now.minus(Duration.ofDays(91)))), getRef());
            replyWithThing(thingsShard);

            final TimeseriesDataInvalidException error = expectMsgClass(TimeseriesDataInvalidException.class);
            assertThat(error.getMessage()).contains("retention of <90d>");
            assertThat(adapter.written).isEmpty();
        }};
    }

    @Test
    public void anUnauthorizedWriteOutsideTheRetentionLearnsNothingAboutTheRetention() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null,
                    CompletableFuture.completedFuture(null), Duration.ofDays(90));
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(PATH, "READ")), adapter, false, "write-expired-denied");

            actor.tell(modify(authHeaders("expired-denied-cid"),
                    series(PATH, Instant.now().minus(Duration.ofDays(91)))), getRef());
            replyWithThing(thingsShard);

            expectMsgClass(ThingNotModifiableException.class);
            assertThat(adapter.written).isEmpty();
        }};
    }

    @Test
    public void pointWithinRetentionIsWritten() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null,
                    CompletableFuture.completedFuture(null), Duration.ofDays(90));
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(PATH, "READ", "WRITE")), adapter, false, "write-in-ret");

            actor.tell(modify(authHeaders("in-ret-cid"), series(PATH, Instant.now().minus(Duration.ofDays(89)))),
                    getRef());
            replyWithThing(thingsShard);

            expectMsgClass(ModifyTimeseriesDataResponse.class);
            assertThat(adapter.written).hasSize(1);
        }};
    }

    @Test
    public void adapterWithoutRetentionAcceptsOldPoints() {
        new TestKit(actorSystem) {{
            final TestProbe thingsShard = new TestProbe(actorSystem);
            final WriteCapturingAdapter adapter = new WriteCapturingAdapter(null);
            final ActorRef actor = startEntity(thingsShard.ref(),
                    stubProvider(policyEnforcerWithGrants(PATH, "READ", "WRITE")), adapter, false, "write-no-ret");

            actor.tell(modify(authHeaders("no-ret-cid"), series(PATH, Instant.parse("2001-01-01T00:00:00Z"))),
                    getRef());
            replyWithThing(thingsShard);

            expectMsgClass(ModifyTimeseriesDataResponse.class);
            assertThat(adapter.written).hasSize(1);
        }};
    }

    private static void replyWithThing(final TestProbe thingsShard) {
        thingsShard.expectMsgClass(SudoRetrieveThing.class);
        thingsShard.reply(SudoRetrieveThingResponse.of(
                thingWithPolicy(THING_ID, POLICY_ID).toJson(), DittoHeaders.empty()));
    }

    private static TimeseriesDataSeries series(final JsonPointer path, final Instant... timestamps) {
        final List<TimeseriesDataValue> values = new java.util.ArrayList<>();
        for (int i = 0; i < timestamps.length; i++) {
            values.add(TimeseriesDataValue.of(timestamps[i], JsonValue.of(i)));
        }
        return TimeseriesDataSeries.of(path, values, Map.of(), null, 0L);
    }

    private static ModifyTimeseriesData modify(final DittoHeaders headers, final TimeseriesDataSeries... series) {
        return ModifyTimeseriesData.of(THING_ID, List.of(series), headers);
    }

    private static PolicyEnforcer policyEnforcerWithGrants(final JsonPointer resource, final String... permissions) {
        final String grants = String.join("\", \"", permissions);
        final Policy policy = PoliciesModelFactory.newPolicy("""
                {
                  "policyId": "org.eclipse.ditto:sensor-policy",
                  "entries": {
                    "DEFAULT": {
                      "subjects": { "%s": { "type": "test" } },
                      "resources": {
                        "thing:%s": { "grant": ["%s"], "revoke": [] }
                      }
                    }
                  }
                }
                """.formatted(SUBJECT_ID, resource.isEmpty() ? "/" : resource, grants));
        return PolicyEnforcer.of(policy);
    }

    private static final class WriteCapturingAdapter implements TimeseriesAdapter {

        private final List<TimeseriesDataPoint> written = new java.util.concurrent.CopyOnWriteArrayList<>();
        @Nullable private final RuntimeException failure;
        private final CompletableFuture<Void> completion;
        @Nullable private final Duration retention;

        private WriteCapturingAdapter(@Nullable final RuntimeException failure) {
            this(failure, CompletableFuture.completedFuture(null));
        }

        private WriteCapturingAdapter(@Nullable final RuntimeException failure,
                final CompletableFuture<Void> completion) {
            this(failure, completion, null);
        }

        private WriteCapturingAdapter(@Nullable final RuntimeException failure,
                final CompletableFuture<Void> completion, @Nullable final Duration retention) {
            this.failure = failure;
            this.completion = completion;
            this.retention = retention;
        }

        @Override
        public Optional<Duration> getRetention(final String namespace) {
            return Optional.ofNullable(retention);
        }

        @Override
        public CompletionStage<Void> initialize() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<Void> shutdown() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public HealthStatus getHealth() {
            return HealthStatus.UP;
        }

        @Override
        public CompletionStage<Void> write(final TimeseriesDataPoint dataPoint) {
            return writeBatch(List.of(dataPoint));
        }

        @Override
        public CompletionStage<Void> writeBatch(final List<TimeseriesDataPoint> dataPoints) {
            if (failure != null) {
                return CompletableFuture.failedFuture(failure);
            }
            written.addAll(dataPoints);
            return completion;
        }

        @Override
        public CompletionStage<List<TimeseriesQueryResult>> query(final TimeseriesQuery query) {
            return CompletableFuture.completedFuture(List.of());
        }
    }

    private static final JsonPointer OTHER_PATH =
            JsonPointer.of("/features/env/properties/humidity");

    private static RetrieveTimeseries retrieveTimeseries(final DittoHeaders headers,
            final List<JsonPointer> paths) {

        final TimeseriesQuery query = TimeseriesQuery.of(THING_ID, paths, FROM, TO,
                null, null, null, null, null);
        return RetrieveTimeseries.of(query, headers);
    }

    /** Grants {@code permission} on {@code PATH} only; {@code OTHER_PATH} is left ungranted. */
    private static PolicyEnforcer policyEnforcerGrantingOnlyFirstPath(final String permission) {
        final Policy policy = PoliciesModelFactory.newPolicy("""
                {
                  "policyId": "org.eclipse.ditto:sensor-policy",
                  "entries": {
                    "DEFAULT": {
                      "subjects": { "%s": { "type": "test" } },
                      "resources": {
                        "thing:%s": { "grant": ["%s"], "revoke": [] }
                      }
                    }
                  }
                }
                """.formatted(SUBJECT_ID, PATH, permission));
        return PolicyEnforcer.of(policy);
    }

    private static RetrieveTimeseries retrieveTimeseries(final DittoHeaders headers) {
        final TimeseriesQuery query = TimeseriesQuery.of(THING_ID, List.of(PATH), FROM, TO,
                null, null, null, null, null);
        return RetrieveTimeseries.of(query, headers);
    }

    private static RetrieveTimeseries retrieveTimeseriesWithTagFilter(final DittoHeaders headers) {
        final TimeseriesQuery query = TimeseriesQuery.of(THING_ID, List.of(PATH), FROM, TO,
                null, null, null, null, null).withTagFilters(Map.of("attributes/owner", JsonValue.of("alice")));
        return RetrieveTimeseries.of(query, headers);
    }

    private static DittoHeaders authHeaders(final String correlationId) {
        return DittoHeaders.newBuilder()
                .correlationId(correlationId)
                .authorizationContext(AuthorizationContext.newInstance(
                        DittoAuthorizationContextType.UNSPECIFIED,
                        AuthorizationSubject.newInstance(SUBJECT_ID)))
                .build();
    }

    private static Thing thingWithPolicy(final ThingId thingId, final PolicyId policyId) {
        return ThingsModelFactory.newThingBuilder()
                .setId(thingId)
                .setPolicyId(policyId)
                .build();
    }

    private static PolicyEnforcerProvider stubProvider(final PolicyEnforcer enforcer) {
        return policyId -> CompletableFuture.completedFuture(Optional.of(enforcer));
    }

    /**
     * Builds a {@link PolicyEnforcer} whose evaluated policy grants {@code permission} on
     * {@code thing:/} for {@code integration:ditto}. Use the produced enforcer with
     * {@link #stubProvider} to drive the production code path of {@code loadEnforcer}.
     */
    private static PolicyEnforcer policyEnforcerWithGrant(final String permission) {
        final Policy policy = PoliciesModelFactory.newPolicy("""
                {
                  "policyId": "org.eclipse.ditto:sensor-policy",
                  "entries": {
                    "DEFAULT": {
                      "subjects": { "%s": { "type": "test" } },
                      "resources": {
                        "thing:/": { "grant": ["%s"], "revoke": [] }
                      }
                    }
                  }
                }
                """.formatted(SUBJECT_ID, permission));
        // of(policy), NOT embed(enforcer): embed keeps only the pre-built Enforcer and drops the
        // Policy, and the read path needs the Policy to apply per-entry `namespaces` scoping
        // (forNamespace). Without it enforcement fails closed — correct in production, but it would
        // make this fixture deny everything. PolicyEnforcerCacheLoader likewise builds instances that
        // carry their resolved Policy, so of(...) is the faithful double.
        return PolicyEnforcer.of(policy);
    }

    private static TimeseriesAdapter recordingAdapter() {
        return new TimeseriesAdapter() {
            @Override
            public CompletionStage<Void> initialize() {
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public CompletionStage<Void> shutdown() {
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public HealthStatus getHealth() {
                return HealthStatus.UP;
            }

            @Override
            public CompletionStage<Void> write(final TimeseriesDataPoint dataPoint) {
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public CompletionStage<Void> writeBatch(@Nullable final List<TimeseriesDataPoint> dataPoints) {
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public CompletionStage<List<TimeseriesQueryResult>> query(final TimeseriesQuery query) {
                return CompletableFuture.completedFuture(Collections.emptyList());
            }
        };
    }
}
