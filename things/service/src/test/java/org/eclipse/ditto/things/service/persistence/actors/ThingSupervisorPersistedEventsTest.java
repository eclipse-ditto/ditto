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
package org.eclipse.ditto.things.service.persistence.actors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.ActorSystem;
import org.apache.pekko.persistence.journal.Tagged;
import org.apache.pekko.persistence.query.EventEnvelope;
import org.apache.pekko.persistence.query.Sequence;
import org.apache.pekko.stream.SourceRef;
import org.apache.pekko.stream.javadsl.Sink;
import org.apache.pekko.stream.javadsl.Source;
import org.apache.pekko.testkit.TestProbe;
import org.apache.pekko.testkit.javadsl.TestKit;
import org.assertj.core.api.Assertions;
import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.auth.AuthorizationSubject;
import org.eclipse.ditto.base.model.auth.DittoAuthorizationContextType;
import org.eclipse.ditto.base.model.exceptions.DittoRuntimeException;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.json.FieldType;
import org.eclipse.ditto.base.model.signals.commands.streaming.SubscribeForPersistedEvents;
import org.eclipse.ditto.internal.utils.config.DefaultScopedConfig;
import org.eclipse.ditto.internal.utils.persistence.mongo.streaming.MongoReadJournal;
import org.eclipse.ditto.internal.utils.pubsub.DistributedPub;
import org.eclipse.ditto.internal.utils.pubsub.extractors.AckExtractor;
import org.eclipse.ditto.internal.utils.pubsubthings.LiveSignalPub;
import org.eclipse.ditto.internal.utils.tracing.DittoTracing;
import org.eclipse.ditto.internal.utils.tracing.config.TracingConfig;
import org.eclipse.ditto.internal.utils.tracing.filter.AcceptAllTracingFilter;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.policies.api.Permission;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcerProvider;
import org.eclipse.ditto.policies.enforcement.config.DefaultEnforcementConfig;
import org.eclipse.ditto.policies.model.Permissions;
import org.eclipse.ditto.policies.model.PoliciesModelFactory;
import org.eclipse.ditto.policies.model.PoliciesResourceType;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.Subject;
import org.eclipse.ditto.policies.model.SubjectId;
import org.eclipse.ditto.policies.model.SubjectIssuer;
import org.eclipse.ditto.things.api.commands.sudo.SudoRetrieveThing;
import org.eclipse.ditto.things.api.commands.sudo.SudoRetrieveThingResponse;
import org.eclipse.ditto.things.model.Attributes;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.things.model.ThingsModelFactory;
import org.eclipse.ditto.things.model.signals.events.ThingCreated;
import org.eclipse.ditto.things.model.signals.events.ThingEvent;
import org.eclipse.ditto.things.model.signals.events.ThingModified;
import org.eclipse.ditto.things.service.common.config.DittoThingsConfig;
import org.eclipse.ditto.things.service.common.config.ThingsConfig;
import org.eclipse.ditto.things.service.enforcement.TestSetup;
import org.eclipse.ditto.things.service.persistence.serializer.ThingMongoEventAdapter;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mockito.Mockito;

import com.typesafe.config.ConfigFactory;

import scala.concurrent.duration.FiniteDuration;

/**
 * Tests persisted-event filtering through {@link ThingSupervisorActor}.
 */
public final class ThingSupervisorPersistedEventsTest {

    private static final ThingId THING_ID = ThingId.of("org.eclipse.ditto", "persisted-events-test");
    private static final PolicyId POLICY_ID = PolicyId.of(THING_ID);
    private static final SubjectId READER = SubjectId.newInstance(SubjectIssuer.GOOGLE, "reader");
    private static final String PERSISTENCE_ID = "thing:" + THING_ID;
    private static final String MATCHING_FILTER = "eq(attributes/status,\"keep\")";

    @BeforeClass
    public static void beforeClass() {
        final TracingConfig tracingConfigMock = Mockito.mock(TracingConfig.class);
        Mockito.when(tracingConfigMock.isTracingEnabled()).thenReturn(true);
        Mockito.when(tracingConfigMock.getPropagationChannel()).thenReturn("default");
        Mockito.when(tracingConfigMock.getTracingFilter()).thenReturn(AcceptAllTracingFilter.getInstance());
        DittoTracing.init(tracingConfigMock);
    }

    @AfterClass
    public static void afterClass() {
        DittoTracing.reset();
    }

    private ActorSystem actorSystem;
    private TestProbe persistenceProbe;
    private TestProbe clientProbe;
    private MongoReadJournal mongoReadJournal;
    private ActorRef supervisor;

    @Before
    public void setUp() {
        actorSystem = ActorSystem.create("PekkoTestSystem", ConfigFactory.parseString(
                "pekko.actor.provider = \"org.apache.pekko.cluster.ClusterActorRefProvider\"")
                .withFallback(ConfigFactory.load("test")));
        final TestProbe pubSubProbe = TestProbe.apply(actorSystem);
        final TestProbe policiesProbe = TestProbe.apply(actorSystem);
        persistenceProbe = TestProbe.apply(actorSystem);

        final ThingsConfig thingsConfig = DittoThingsConfig.of(
                DefaultScopedConfig.dittoScoped(actorSystem.settings().config()));
        final var enforcementConfig = DefaultEnforcementConfig.of(
                DefaultScopedConfig.dittoScoped(actorSystem.settings().config()));

        final Policy policy = PoliciesModelFactory.newPolicyBuilder(POLICY_ID)
                .forLabel("READER")
                .setSubject(Subject.newInstance(READER))
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ))
                .build();
        final PolicyEnforcerProvider policyEnforcerProvider = Mockito.mock(PolicyEnforcerProvider.class);
        when(policyEnforcerProvider.getPolicyEnforcer(POLICY_ID))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        mongoReadJournal = Mockito.mock(MongoReadJournal.class);
        final List<EventEnvelope> envelopes = persistedEvents();
        when(mongoReadJournal.currentEventsByPersistenceId(anyString(), anyLong(), anyLong()))
                .thenReturn(Source.from(envelopes));

        supervisor = actorSystem.actorOf(ThingSupervisorActor.props(
                pubSubProbe.ref(),
                thingsConfig,
                enforcementConfig,
                policiesProbe.ref(),
                new TestDistributedPub(pubSubProbe.ref()),
                new TestSetup.DummyLiveSignalPub(pubSubProbe.ref()),
                persistenceProbe.ref(),
                null,
                policyEnforcerProvider,
                mongoReadJournal
        ), URLEncoder.encode(THING_ID.toString(), StandardCharsets.UTF_8));
    }

    @After
    public void tearDown() {
        if (actorSystem != null) {
            TestKit.shutdownActorSystem(actorSystem);
        }
    }

    @Test
    public void filtersPersistedEventsForValidFilter() throws Exception {
        final Object reply = subscribe(MATCHING_FILTER);
        final List<ThingEvent<?>> events = readEvents(reply);

        assertThat(events).hasSize(1);
        assertThat(events.get(0).getRevision()).isEqualTo(1L);
    }

    @Test
    public void streamsAllPersistedEventsWithoutFilter() throws Exception {
        final Object reply = subscribe(null);

        assertThat(readEvents(reply)).hasSize(2);
    }

    @Test
    public void failsSubscriptionOnceForInvalidFilter() throws Exception {
        final Object reply = subscribe("not-valid-rql");
        if (reply instanceof SourceRef<?> sourceRef) {
            sourceRef.getSource().runWith(Sink.ignore(), actorSystem)
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
        }

        assertThat(reply).isInstanceOf(DittoRuntimeException.class);
        clientProbe.expectNoMessage(FiniteDuration.apply(100, TimeUnit.MILLISECONDS));
        Mockito.verifyNoInteractions(mongoReadJournal);
    }

    private Object subscribe(final String filter) {
        final DittoHeaders headers = DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationContext.newInstance(DittoAuthorizationContextType.UNSPECIFIED,
                        AuthorizationSubject.newInstance(READER)))
                .build();
        clientProbe = TestProbe.apply(actorSystem);
        supervisor.tell(SubscribeForPersistedEvents.of(THING_ID, JsonPointer.empty(), 0L, Long.MAX_VALUE,
                filter, headers), clientProbe.ref());

        persistenceProbe.expectMsgClass(FiniteDuration.apply(15, TimeUnit.SECONDS), SudoRetrieveThing.class);
        persistenceProbe.reply(SudoRetrieveThingResponse.of(
                thingWithStatus("keep", 1).toJson(FieldType.all()), DittoHeaders.empty()));

        return clientProbe.expectMsgClass(FiniteDuration.apply(15, TimeUnit.SECONDS), Object.class);
    }

    @SuppressWarnings("unchecked")
    private List<ThingEvent<?>> readEvents(final Object reply) throws Exception {
        Assertions.assertThat(reply).isInstanceOf(SourceRef.class);
        return ((SourceRef<ThingEvent<?>>) reply).getSource()
                .runWith(Sink.seq(), actorSystem)
                .toCompletableFuture()
                .get(5, TimeUnit.SECONDS);
    }

    private List<EventEnvelope> persistedEvents() {
        final ThingMongoEventAdapter adapter = new ThingMongoEventAdapter(
                (org.apache.pekko.actor.ExtendedActorSystem) actorSystem);
        final Thing thingToCreate = thingWithStatus("keep", 1);
        final Thing thingToModify = thingWithStatus("drop", 2);
        return List.of(
                envelope((Tagged) adapter.toJournal(ThingCreated.of(thingToCreate, 1L, Instant.EPOCH,
                        DittoHeaders.empty(), null)), 1L),
                envelope((Tagged) adapter.toJournal(ThingModified.of(thingToModify, 2L, Instant.EPOCH,
                        DittoHeaders.empty(), null)), 2L));
    }

    private EventEnvelope envelope(final Tagged tagged, final long sequenceNr) {
        return new EventEnvelope(new Sequence(sequenceNr), PERSISTENCE_ID, sequenceNr, tagged.payload());
    }

    private static Thing thingWithStatus(final String status, final long revision) {
        return ThingsModelFactory.newThingBuilder()
                .setId(THING_ID)
                .setPolicyId(POLICY_ID)
                .setRevision(revision)
                .setAttributes(Attributes.newBuilder().set("status", status).build())
                .build();
    }

    private static final class TestDistributedPub implements DistributedPub<ThingEvent<?>> {

        private final ActorRef publisher;

        private TestDistributedPub(final ActorRef publisher) {
            this.publisher = publisher;
        }

        @Override
        public ActorRef getPublisher() {
            return publisher;
        }

        @Override
        public Object wrapForPublication(final ThingEvent<?> message, final CharSequence groupIndexKey) {
            return message;
        }

        @Override
        public <S extends ThingEvent<?>> Object wrapForPublicationWithAcks(final S message,
                final CharSequence groupIndexKey, final AckExtractor<S> ackExtractor) {
            return message;
        }
    }
}
