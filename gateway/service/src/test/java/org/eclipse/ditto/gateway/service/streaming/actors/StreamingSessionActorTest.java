/*
 * Copyright (c) 2020 Contributors to the Eclipse Foundation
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
package org.eclipse.ditto.gateway.service.streaming.actors;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.annotation.Nullable;

import org.apache.pekko.actor.Actor;
import org.apache.pekko.actor.ActorIdentity;
import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.Identify;
import org.apache.pekko.actor.PoisonPill;
import org.apache.pekko.actor.Props;
import org.apache.pekko.stream.KillSwitch;
import org.apache.pekko.stream.KillSwitches;
import org.apache.pekko.stream.OverflowStrategy;
import org.apache.pekko.stream.javadsl.Keep;
import org.apache.pekko.stream.javadsl.Sink;
import org.apache.pekko.stream.javadsl.Source;
import org.apache.pekko.stream.javadsl.SourceQueueWithComplete;
import org.apache.pekko.stream.testkit.TestSubscriber;
import org.apache.pekko.stream.testkit.javadsl.TestSink;
import org.apache.pekko.testkit.TestActor;
import org.apache.pekko.testkit.TestActorRef;
import org.apache.pekko.testkit.TestProbe;
import org.eclipse.ditto.base.model.acks.AcknowledgementLabel;
import org.eclipse.ditto.base.model.acks.AcknowledgementLabelNotDeclaredException;
import org.eclipse.ditto.base.model.acks.AcknowledgementLabelNotUniqueException;
import org.eclipse.ditto.base.model.acks.AcknowledgementRequest;
import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.auth.AuthorizationSubject;
import org.eclipse.ditto.base.model.auth.DittoAuthorizationContextType;
import org.eclipse.ditto.base.model.common.BinaryValidationResult;
import org.eclipse.ditto.base.model.common.HttpStatus;
import org.eclipse.ditto.base.model.exceptions.InvalidRqlExpressionException;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.headers.translator.HeaderTranslator;
import org.eclipse.ditto.base.model.json.JsonSchemaVersion;
import org.eclipse.ditto.base.model.signals.Signal;
import org.eclipse.ditto.base.model.signals.acks.Acknowledgement;
import org.eclipse.ditto.base.model.signals.acks.AcknowledgementCorrelationIdMissingException;
import org.eclipse.ditto.edge.service.acknowledgements.AcknowledgementForwarderActor;
import org.eclipse.ditto.gateway.api.GatewayServiceUnavailableException;
import org.eclipse.ditto.gateway.api.GatewayWebsocketSessionAbortedException;
import org.eclipse.ditto.gateway.api.GatewayWebsocketSessionClosedException;
import org.eclipse.ditto.gateway.api.GatewayWebsocketSessionExpiredException;
import org.eclipse.ditto.gateway.api.NamespaceNotAccessibleException;
import org.eclipse.ditto.gateway.service.security.authorization.NamespaceAccessValidator;
import org.eclipse.ditto.gateway.service.security.authorization.NamespaceAccessValidatorFactory;
import org.eclipse.ditto.gateway.service.security.authentication.jwt.JwtAuthenticationResult;
import org.eclipse.ditto.gateway.service.security.authentication.jwt.JwtAuthenticationResultProvider;
import org.eclipse.ditto.gateway.service.security.authentication.jwt.JwtValidator;
import org.eclipse.ditto.gateway.service.streaming.signals.Connect;
import org.eclipse.ditto.gateway.service.streaming.signals.IncomingSignal;
import org.eclipse.ditto.gateway.service.streaming.signals.Jwt;
import org.eclipse.ditto.gateway.service.streaming.signals.StartStreaming;
import org.eclipse.ditto.gateway.service.streaming.signals.StreamingAck;
import org.eclipse.ditto.gateway.service.util.config.streaming.DefaultStreamingConfig;
import org.eclipse.ditto.internal.utils.pekko.ActorSystemResource;
import org.eclipse.ditto.internal.utils.pubsub.StreamingType;
import org.eclipse.ditto.internal.utils.pubsubthings.DittoProtocolSub;
import org.eclipse.ditto.internal.utils.tracing.DittoTracingInitResource;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.jwt.model.JsonWebToken;
import org.eclipse.ditto.jwt.model.JwtInvalidException;
import org.eclipse.ditto.messages.model.Message;
import org.eclipse.ditto.messages.model.MessageDirection;
import org.eclipse.ditto.messages.model.MessageHeaders;
import org.eclipse.ditto.messages.model.signals.commands.SendThingMessage;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrievePolicy;
import org.eclipse.ditto.protocol.TopicPath;
import org.eclipse.ditto.things.model.FeatureProperties;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveThingResponse;
import org.eclipse.ditto.things.model.signals.events.FeaturePropertiesModified;
import org.eclipse.ditto.things.model.signals.events.ThingDeleted;
import org.eclipse.ditto.thingsearch.model.signals.commands.query.QueryThings;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestName;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.typesafe.config.ConfigFactory;

/**
 * Tests {@link StreamingSessionActor}.
 */
@RunWith(MockitoJUnitRunner.class)
public final class StreamingSessionActorTest {

    @ClassRule
    public static final DittoTracingInitResource DITTO_TRACING_INIT_RESOURCE =
            DittoTracingInitResource.disableDittoTracing();

    private static AuthorizationContext authorizationContext;

    @Rule
    public final ActorSystemResource actorSystemResource = ActorSystemResource.newInstance(ConfigFactory.load("test"));

    @Rule
    public final TestName testName = new TestName();

    @Mock private DittoProtocolSub mockSub;
    @Mock private JwtValidator mockValidator;
    @Mock private JwtAuthenticationResultProvider mockAuthenticationResultProvider;

    private TestProbe commandRouterProbe;
    private SourceQueueWithComplete<SessionedJsonifiable> sourceQueue;
    private TestSubscriber.Probe<SessionedJsonifiable> sinkProbe;
    private KillSwitch killSwitch;

    @BeforeClass
    public static void beforeClass() {
        authorizationContext = AuthorizationContext.newInstance(DittoAuthorizationContextType.JWT,
                AuthorizationSubject.newInstance("test-subject-1"),
                AuthorizationSubject.newInstance("test-subject-2"),
                AuthorizationSubject.newInstance("test-subject-3"));
    }

    @Before
    public void before() {
        commandRouterProbe = actorSystemResource.newTestProbe("commandRouter");

        Mockito.when(mockSub.declareAcknowledgementLabels(Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(CompletableFuture.completedFuture(null));

        final Sink<SessionedJsonifiable, TestSubscriber.Probe<SessionedJsonifiable>> sink =
                TestSink.probe(actorSystemResource.getActorSystem());
        final Source<SessionedJsonifiable, SourceQueueWithComplete<SessionedJsonifiable>> source =
                Source.queue(100, OverflowStrategy.fail());
        final var pair =
                source.viaMat(KillSwitches.single(), Keep.both())
                        .toMat(sink, Keep.both())
                        .run(actorSystemResource.getActorSystem());
        sourceQueue = pair.first().first();
        sinkProbe = pair.second();
        killSwitch = pair.first().second();
    }

    @Test
    public void terminateOnStreamFailure() {
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps()));
        killSwitch.abort(new IllegalStateException("expected exception"));

        testKit.expectTerminated(underTest);
    }

    @Test
    public void completeStreamWhenStopped() {
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps()));
        underTest.tell(PoisonPill.getInstance(), testKit.getRef());

        testKit.expectTerminated(underTest);
        sinkProbe.ensureSubscription();
        sinkProbe.expectComplete();
    }

    @Test
    public void terminateOnAckLabelDeclarationFailure() {
        onDeclareAckLabels(CompletableFuture.failedStage(AcknowledgementLabelNotUniqueException.getInstance()));
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps("ack")));

        testKit.expectTerminated(underTest);
    }

    @Test
    public void sendDeclaredAckForGlobalDispatching() {
        onDeclareAckLabels(CompletableFuture.completedFuture(null));
        final var acknowledgement = Acknowledgement.of(AcknowledgementLabel.of("ack"),
                ThingId.of("thing:id"),
                HttpStatus.OK,
                DittoHeaders.newBuilder().correlationId("corr:" + testName.getMethodName()).build());
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps("ack")));

        underTest.tell(IncomingSignal.of(acknowledgement), ActorRef.noSender());

        commandRouterProbe.expectMsg(acknowledgement);
    }

    @Test
    public void sendMalformedAck() {
        onDeclareAckLabels(CompletableFuture.completedFuture(null));
        final var acknowledgement = Acknowledgement.of(AcknowledgementLabel.of("ack"),
                ThingId.of("thing:id"),
                HttpStatus.OK,
                DittoHeaders.empty());
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps("ack")));

        underTest.tell(IncomingSignal.of(acknowledgement), ActorRef.noSender());

        final var sessionedJsonifiable = sinkProbe.requestNext();

        assertThat(sessionedJsonifiable.getJsonifiable())
                .isInstanceOf(AcknowledgementCorrelationIdMissingException.class);
    }

    @Test
    public void sendNonDeclaredAck() {
        onDeclareAckLabels(CompletableFuture.completedFuture(null));
        final var acknowledgement = Acknowledgement.of(AcknowledgementLabel.of("ack2"),
                ThingId.of("thing:id"),
                HttpStatus.OK,
                DittoHeaders.empty());
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps("ack")));

        underTest.tell(IncomingSignal.of(acknowledgement), ActorRef.noSender());
        final var sessionedJsonifiable = sinkProbe.requestNext();

        assertThat(sessionedJsonifiable.getJsonifiable())
                .isInstanceOf(AcknowledgementLabelNotDeclaredException.class);
    }

    @Test
    public void acknowledgementRequestsAreRestrictedToDeclaredAcks() {
        onDeclareAckLabels(CompletableFuture.completedFuture(null));
        setUpMockForTwinEventsSubscription();
        final var dittoHeaders = DittoHeaders.newBuilder()
                .correlationId("corr:" + testName.getMethodName())
                .readGrantedSubjects(List.of(AuthorizationSubject.newInstance("ditto:ditto")))
                .acknowledgementRequests(getAcknowledgementRequests("ack", "ack2"))
                .build();
        final var signal = ThingDeleted.of(ThingId.of("thing:id"), 2L, null, dittoHeaders, null);
        final var expectedSignal = signal.setDittoHeaders(DittoHeaders.newBuilder(signal.getDittoHeaders())
                .acknowledgementRequests(getAcknowledgementRequests("ack"))
                .build());
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps("ack")));
        subscribeForTwinEvents(underTest);

        underTest.tell(signal, ActorRef.noSender());

        final var sessionedJsonifiable = sinkProbe.requestNext();

        assertThat(sessionedJsonifiable.getJsonifiable()).isEqualTo(expectedSignal);
    }

    @Test
    public void invalidJwtClosesStream() {
        Mockito.when(mockValidator.validate(Mockito.any(JsonWebToken.class)))
                .thenReturn(CompletableFuture.completedFuture(
                        BinaryValidationResult.invalid(JwtInvalidException.newBuilder().build())));
        final var jwt = Jwt.newInstance(getTokenString(), testName.getMethodName());
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps()));

        underTest.tell(jwt, testKit.getRef());

        assertThat(sinkProbe.expectSubscriptionAndError())
                .isInstanceOf(GatewayWebsocketSessionClosedException.class)
                .hasMessageContaining("invalid");
    }

    @Test
    public void changingAuthorizationContextClosesStream() {
        Mockito.when(mockValidator.validate(Mockito.any(JsonWebToken.class)))
                .thenReturn(CompletableFuture.completedFuture(BinaryValidationResult.valid()));
        Mockito.when(mockAuthenticationResultProvider.getAuthenticationResult(Mockito.any(), Mockito.any()))
                .thenReturn(CompletableFuture.completedFuture(JwtAuthenticationResult.successful(DittoHeaders.empty(),
                        AuthorizationContext.newInstance(DittoAuthorizationContextType.UNSPECIFIED,
                                AuthorizationSubject.newInstance("new:auth-subject")),
                        Mockito.mock(JsonWebToken.class))));
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps()));
        final var jwt = Jwt.newInstance(getTokenString(), testName.getMethodName());

        underTest.tell(jwt, testKit.getRef());

        assertThat(sinkProbe.expectSubscriptionAndError())
                .isInstanceOf(GatewayWebsocketSessionClosedException.class)
                .hasMessageContaining("authorization context");
    }

    @Test
    public void keepingAuthorizationContextDoesNotCloseStream() {
        Mockito.when(mockValidator.validate(Mockito.any(JsonWebToken.class)))
                .thenReturn(CompletableFuture.completedFuture(BinaryValidationResult.valid()));
        Mockito.when(mockAuthenticationResultProvider.getAuthenticationResult(Mockito.any(), Mockito.any()))
                .thenReturn(CompletableFuture.completedFuture(JwtAuthenticationResult.successful(DittoHeaders.empty(),
                        authorizationContext,
                        Mockito.mock(JsonWebToken.class))));
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps()));
        final var jwt = Jwt.newInstance(getTokenString(), testName.getMethodName());

        underTest.tell(jwt, testKit.getRef());

        sinkProbe.expectSubscription();
        sinkProbe.expectNoMessage();
    }

    @Test
    public void hugeJwtExpirationTimeDoesNotCloseStream() {
        Mockito.when(mockValidator.validate(Mockito.any(JsonWebToken.class)))
                .thenReturn(CompletableFuture.completedFuture(BinaryValidationResult.valid()));
        Mockito.when(mockAuthenticationResultProvider.getAuthenticationResult(Mockito.any(), Mockito.any()))
                .thenReturn(CompletableFuture.completedFuture(JwtAuthenticationResult.successful(DittoHeaders.empty(),
                        authorizationContext,
                        Mockito.mock(JsonWebToken.class))));

        // maximum expiration is too far in the future
        final var jwt =
                Jwt.newInstance(getTokenString(Instant.now().plus(Duration.ofDays(999))), testName.getMethodName());
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps()));

        underTest.tell(jwt, testKit.getRef());

        sinkProbe.expectSubscription();
        sinkProbe.expectNoMessage();
    }

    @Test
    public void jwtExpirationTimeClosesStream() {
        Mockito.when(mockValidator.validate(Mockito.any(JsonWebToken.class)))
                .thenReturn(CompletableFuture.completedFuture(BinaryValidationResult.valid()));
        Mockito.when(mockAuthenticationResultProvider.getAuthenticationResult(Mockito.any(), Mockito.any()))
                .thenReturn(CompletableFuture.completedFuture(JwtAuthenticationResult.successful(DittoHeaders.empty(),
                        authorizationContext,
                        Mockito.mock(JsonWebToken.class))));
        final var jwt = Jwt.newInstance(getTokenString(Instant.now()), testName.getMethodName());
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps()));

        underTest.tell(jwt, testKit.getRef());

        sinkProbe.expectSubscription();

        assertThat(sinkProbe.expectError())
                .isInstanceOf(GatewayWebsocketSessionExpiredException.class)
                .hasMessageContaining("expired");
    }


    @Test
    public void sendLiveCommandResponseAndEnsureForwarding() {
        final var dittoHeaders = DittoHeaders.newBuilder()
                .channel(TopicPath.Channel.LIVE.getName())
                .correlationId("corr:" + testName.getMethodName())
                .build();
        final var retrieveThingResponse =
                RetrieveThingResponse.of(ThingId.generateRandom(), JsonObject.empty(), dittoHeaders);
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps()));

        underTest.tell(IncomingSignal.of(retrieveThingResponse), ActorRef.noSender());

        commandRouterProbe.expectMsg(retrieveThingResponse);
    }

    @Test
    public void testGatewayWebsocketSessionAbortedExceptionIsThrownWhenServiceRequestDneIsReceived() {
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getProps()));

        underTest.tell(StreamingSessionActor.Control.SERVICE_REQUESTS_DONE, ActorRef.noSender());

        sourceQueue.watchCompletion().whenComplete((done, throwable) -> {
            assertThat(done).isNull();
            assertThat(throwable).isInstanceOf(GatewayWebsocketSessionAbortedException.class);
        });
    }

    @Test
    public void closeSessionWhenLagProbeArrivesLaterThanMaxSessionLag() {
        final var testKit = actorSystemResource.newTestKit();
        final var underTest = testKit.watch(actorSystemResource.newActor(getPropsWithMaxSessionLag("10s")));

        underTest.tell(new StreamingSessionActor.LagProbe(System.nanoTime() - Duration.ofSeconds(11L).toNanos()),
                ActorRef.noSender());

        testKit.expectTerminated(underTest);
        sinkProbe.ensureSubscription();
        assertThat(sinkProbe.expectError()).isInstanceOf(GatewayServiceUnavailableException.class);
    }

    @Test
    public void startLagProbeTimerWhenMaxSessionLagIsSet() {
        final TestActorRef<StreamingSessionActor> underTest =
                TestActorRef.create(actorSystemResource.getActorSystem(), getPropsWithMaxSessionLag("2s"));

        assertThat(underTest.underlyingActor().getTimers().isTimerActive(StreamingSessionActor.LagProbe.class))
                .isTrue();
    }

    @Test
    public void doNotStartLagProbeTimerWhenMaxSessionLagIsDisabled() {
        final TestActorRef<StreamingSessionActor> underTest =
                TestActorRef.create(actorSystemResource.getActorSystem(), getProps());

        assertThat(underTest.underlyingActor().getTimers().isTimerActive(StreamingSessionActor.LagProbe.class))
                .isFalse();
    }

    @Test
    public void rearmLagProbeTimerAfterOnTimeProbe() {
        final var testKit = actorSystemResource.newTestKit();
        final TestActorRef<StreamingSessionActor> underTest =
                TestActorRef.create(actorSystemResource.getActorSystem(), getPropsWithMaxSessionLag("2s"));
        testKit.watch(underTest);
        final var timers = underTest.underlyingActor().getTimers();
        timers.cancel(StreamingSessionActor.LagProbe.class);
        assertThat(timers.isTimerActive(StreamingSessionActor.LagProbe.class)).isFalse();

        underTest.tell(new StreamingSessionActor.LagProbe(System.nanoTime()), ActorRef.noSender());

        assertThat(timers.isTimerActive(StreamingSessionActor.LagProbe.class)).isTrue();
        testKit.expectNoMessage(Duration.ofMillis(200L));
    }

    @Test
    public void blockIncomingCommandForInaccessibleNamespaceWhenResponseIsRequired() {
        final NamespaceAccessValidatorFactory namespaceAccessValidatorFactory =
                Mockito.mock(NamespaceAccessValidatorFactory.class);
        final NamespaceAccessValidator namespaceAccessValidator = Mockito.mock(NamespaceAccessValidator.class);
        Mockito.when(namespaceAccessValidatorFactory.createValidator(Mockito.any(DittoHeaders.class), Mockito.anyString()))
                .thenReturn(namespaceAccessValidator);
        Mockito.when(namespaceAccessValidator.isNamespaceAccessible("org.eclipse.test.blocked")).thenReturn(false);

        final var command = org.eclipse.ditto.things.model.signals.commands.modify.ModifyThing.of(
                ThingId.of("org.eclipse.test.blocked:thing"),
                org.eclipse.ditto.things.model.Thing.newBuilder().build(),
                null,
                DittoHeaders.newBuilder()
                        .responseRequired(true)
                        .correlationId("corr:" + testName.getMethodName())
                        .build()
        );

        final var underTest = actorSystemResource.newActor(getProps(namespaceAccessValidatorFactory));
        underTest.tell(IncomingSignal.of(command), ActorRef.noSender());

        final var sessionedJsonifiable = sinkProbe.requestNext();
        assertThat(sessionedJsonifiable.getJsonifiable()).isInstanceOf(NamespaceNotAccessibleException.class);
        commandRouterProbe.expectNoMessage();
    }

    @Test
    public void outgoingEventIsFilteredForInaccessibleNamespace() {
        final NamespaceAccessValidatorFactory namespaceAccessValidatorFactory =
                Mockito.mock(NamespaceAccessValidatorFactory.class);
        final NamespaceAccessValidator namespaceAccessValidator = Mockito.mock(NamespaceAccessValidator.class);
        Mockito.when(namespaceAccessValidatorFactory.createValidator(Mockito.any(DittoHeaders.class), Mockito.anyString()))
                .thenReturn(namespaceAccessValidator);
        Mockito.when(namespaceAccessValidator.isNamespaceAccessible("org.eclipse.test.blocked")).thenReturn(false);

        setUpMockForTwinEventsSubscription();

        final var underTest = actorSystemResource.newActor(getProps(namespaceAccessValidatorFactory));
        subscribeForTwinEvents(underTest);

        final var signal = ThingDeleted.of(
                ThingId.of("org.eclipse.test.blocked:thing"),
                1L,
                null,
                DittoHeaders.newBuilder()
                        .readGrantedSubjects(List.of(AuthorizationSubject.newInstance("ditto:ditto")))
                        .build(),
                null
        );
        underTest.tell(signal, ActorRef.noSender());

        sinkProbe.expectNoMessage();
    }

    @Test
    public void outgoingEventIsPassedThroughForAccessibleNamespace() {
        final NamespaceAccessValidatorFactory namespaceAccessValidatorFactory =
                Mockito.mock(NamespaceAccessValidatorFactory.class);
        final NamespaceAccessValidator namespaceAccessValidator = Mockito.mock(NamespaceAccessValidator.class);
        Mockito.when(namespaceAccessValidatorFactory.createValidator(Mockito.any(DittoHeaders.class), Mockito.anyString()))
                .thenReturn(namespaceAccessValidator);
        Mockito.when(namespaceAccessValidator.isNamespaceAccessible(Mockito.anyString())).thenReturn(true);

        setUpMockForTwinEventsSubscription();

        final var underTest = actorSystemResource.newActor(getProps(namespaceAccessValidatorFactory));
        subscribeForTwinEvents(underTest);

        final var signal = ThingDeleted.of(
                ThingId.of("org.eclipse.test.allowed:thing"),
                1L,
                null,
                DittoHeaders.newBuilder()
                        .readGrantedSubjects(List.of(AuthorizationSubject.newInstance("ditto:ditto")))
                        .build(),
                null
        );
        underTest.tell(signal, ActorRef.noSender());

        final var sessionedJsonifiable = sinkProbe.requestNext();
        assertThat(sessionedJsonifiable.getJsonifiable()).isInstanceOf(ThingDeleted.class);
    }

    @Test
    public void dropIncomingCommandForInaccessibleNamespaceWhenResponseIsNotRequired() {
        final NamespaceAccessValidatorFactory namespaceAccessValidatorFactory =
                Mockito.mock(NamespaceAccessValidatorFactory.class);
        final NamespaceAccessValidator namespaceAccessValidator = Mockito.mock(NamespaceAccessValidator.class);
        Mockito.when(namespaceAccessValidatorFactory.createValidator(Mockito.any(DittoHeaders.class), Mockito.anyString()))
                .thenReturn(namespaceAccessValidator);
        Mockito.when(namespaceAccessValidator.isNamespaceAccessible("org.eclipse.test.blocked")).thenReturn(false);

        final var command = org.eclipse.ditto.things.model.signals.commands.modify.ModifyThing.of(
                ThingId.of("org.eclipse.test.blocked:thing"),
                org.eclipse.ditto.things.model.Thing.newBuilder().build(),
                null,
                DittoHeaders.newBuilder()
                        .responseRequired(false)
                        .correlationId("corr:" + testName.getMethodName())
                        .build()
        );

        final var underTest = actorSystemResource.newActor(getProps(namespaceAccessValidatorFactory));
        underTest.tell(IncomingSignal.of(command), ActorRef.noSender());

        commandRouterProbe.expectNoMessage();
        sinkProbe.ensureSubscription();
        sinkProbe.expectNoMessage();
    }

    @Test
    public void blockIncomingPolicyCommandForInaccessibleNamespaceWhenResponseIsRequired() {
        final NamespaceAccessValidatorFactory namespaceAccessValidatorFactory =
                Mockito.mock(NamespaceAccessValidatorFactory.class);
        final NamespaceAccessValidator namespaceAccessValidator = Mockito.mock(NamespaceAccessValidator.class);
        Mockito.when(namespaceAccessValidatorFactory.createValidator(Mockito.any(DittoHeaders.class), Mockito.anyString()))
                .thenReturn(namespaceAccessValidator);
        Mockito.when(namespaceAccessValidator.isNamespaceAccessible("org.eclipse.test.blocked")).thenReturn(false);

        final var command = RetrievePolicy.of(
                PolicyId.of("org.eclipse.test.blocked:policy"),
                DittoHeaders.newBuilder()
                        .responseRequired(true)
                        .correlationId("corr:" + testName.getMethodName())
                        .build()
        );

        final var underTest = actorSystemResource.newActor(getProps(namespaceAccessValidatorFactory));
        underTest.tell(IncomingSignal.of(command), ActorRef.noSender());

        final var sessionedJsonifiable = sinkProbe.requestNext();
        assertThat(sessionedJsonifiable.getJsonifiable()).isInstanceOf(NamespaceNotAccessibleException.class);
        commandRouterProbe.expectNoMessage();
    }

    @Test
    public void policyCommandPassesThroughForAccessibleNamespace() {
        final NamespaceAccessValidatorFactory namespaceAccessValidatorFactory =
                Mockito.mock(NamespaceAccessValidatorFactory.class);
        final NamespaceAccessValidator namespaceAccessValidator = Mockito.mock(NamespaceAccessValidator.class);
        Mockito.when(namespaceAccessValidatorFactory.createValidator(Mockito.any(DittoHeaders.class), Mockito.anyString()))
                .thenReturn(namespaceAccessValidator);
        Mockito.when(namespaceAccessValidator.isNamespaceAccessible(Mockito.anyString())).thenReturn(true);

        final var command = RetrievePolicy.of(
                PolicyId.of("org.eclipse.test.allowed:policy"),
                DittoHeaders.newBuilder()
                        .correlationId("corr:" + testName.getMethodName())
                        .build()
        );

        final var underTest = actorSystemResource.newActor(getProps(namespaceAccessValidatorFactory));
        underTest.tell(IncomingSignal.of(command), ActorRef.noSender());

        commandRouterProbe.expectMsg(command);
    }

    @Test
    public void searchCommandIsNotBlockedByNamespaceAccessCheck() {
        final NamespaceAccessValidatorFactory namespaceAccessValidatorFactory =
                Mockito.mock(NamespaceAccessValidatorFactory.class);
        final NamespaceAccessValidator namespaceAccessValidator = Mockito.mock(NamespaceAccessValidator.class);
        Mockito.when(namespaceAccessValidatorFactory.createValidator(Mockito.any(DittoHeaders.class), Mockito.anyString()))
                .thenReturn(namespaceAccessValidator);
        // Note: isNamespaceAccessible is NOT stubbed here because QueryThings has no entity ID,
        // so the namespace check is skipped entirely and the validator is never consulted.

        // QueryThings has no entity ID, so namespace access check is skipped and the command passes through
        final var command = QueryThings.of(
                DittoHeaders.newBuilder().correlationId("corr:" + testName.getMethodName()).build()
        );

        final var underTest = actorSystemResource.newActor(getProps(namespaceAccessValidatorFactory));
        underTest.tell(IncomingSignal.of(command), ActorRef.noSender());

        // No error should be published; command goes to subscription manager, not commandRouter
        sinkProbe.ensureSubscription();
        sinkProbe.expectNoMessage();
        commandRouterProbe.expectNoMessage();
    }

    @Test
    public void changeFilterIsRejectedForStreamingTypesOtherThanEvents() {
        onDeclareAckLabels(CompletableFuture.completedFuture(null));
        setUpMockForTwinEventsSubscription();
        final var underTest = actorSystemResource.newActor(getProps());
        final var authorizationContext =
                AuthorizationContext.newInstance(DittoAuthorizationContextType.PRE_AUTHENTICATED_HTTP,
                        AuthorizationSubject.newInstance("ditto:ditto"));

        for (final StreamingType streamingType : List.of(StreamingType.MESSAGES, StreamingType.LIVE_COMMANDS,
                StreamingType.POLICY_ANNOUNCEMENTS)) {
            underTest.tell(StartStreaming.getBuilder(streamingType, testName.getMethodName(), authorizationContext)
                    .withChangeFilter("eq(resource:path,'/inbox/messages/subject')")
                    .build(), ActorRef.noSender());

            assertThat(sinkProbe.requestNext().getJsonifiable())
                    .as(streamingType.name())
                    .isInstanceOf(InvalidRqlExpressionException.class);
        }

        underTest.tell(StartStreaming.getBuilder(StreamingType.LIVE_EVENTS, testName.getMethodName(),
                        authorizationContext)
                .withChangeFilter("exists(features/temperature)")
                .build(), ActorRef.noSender());

        assertThat(sinkProbe.requestNext().getJsonifiable())
                .isEqualTo(new StreamingAck(StreamingType.LIVE_EVENTS, true));
    }

    @Test
    public void outgoingEventIsOnlyPublishedForRequestedThingIds() {
        setUpMockForTwinEventsSubscription();
        final var underTest = actorSystemResource.newActor(getProps());
        final var requestedThingId = ThingId.of("org.eclipse.test:requested");
        subscribeForTwinEvents(underTest, null, Set.of(requestedThingId));

        // the requested thing's event is sent first, so that a published event of the other thing would follow it
        underTest.tell(thingDeleted(requestedThingId), ActorRef.noSender());
        underTest.tell(thingDeleted(ThingId.of("org.eclipse.test:other")), ActorRef.noSender());

        assertThat(sinkProbe.requestNext().getJsonifiable()).isEqualTo(thingDeleted(requestedThingId));
        sinkProbe.request(1L);
        sinkProbe.expectNoMessage();
    }

    @Test
    public void outgoingMessageIsOnlyPublishedForRequestedThingIds() {
        setUpMockForTwinEventsSubscription();
        final var underTest = actorSystemResource.newActor(getProps());
        final var requestedThingId = ThingId.of("org.eclipse.test:requested");
        subscribe(underTest, StreamingType.MESSAGES, Set.of(requestedThingId));
        final var requestedMessage = sendThingMessage(requestedThingId, "requested");

        underTest.tell(requestedMessage, ActorRef.noSender());
        underTest.tell(sendThingMessage(ThingId.of("org.eclipse.test:other"), "other"), ActorRef.noSender());

        assertThat(sinkProbe.requestNext().getJsonifiable())
                .isInstanceOfSatisfying(SendThingMessage.class,
                        message -> assertThat((CharSequence) message.getEntityId()).isEqualTo(requestedThingId));
        sinkProbe.request(1L);
        sinkProbe.expectNoMessage();
    }

    @Test
    public void noAcknowledgementForwarderIsStartedForMessageOfOtherThingId() {
        setUpMockForTwinEventsSubscription();
        final var underTest = actorSystemResource.newActor(getProps());
        final var requestedThingId = ThingId.of("org.eclipse.test:requested");
        subscribe(underTest, StreamingType.MESSAGES, Set.of(requestedThingId));
        final var otherMessage = sendThingMessage(ThingId.of("org.eclipse.test:other"), "other");
        final var requestedMessage = sendThingMessage(requestedThingId, "requested");

        underTest.tell(otherMessage, ActorRef.noSender());
        underTest.tell(requestedMessage, ActorRef.noSender());
        assertThat(sinkProbe.requestNext().getJsonifiable()).isInstanceOf(SendThingMessage.class);

        // the requested message expects a response, so it got an acknowledgement forwarder - the dropped one did not
        assertThat(hasAcknowledgementForwarder(underTest, requestedMessage)).isTrue();
        assertThat(hasAcknowledgementForwarder(underTest, otherMessage)).isFalse();
    }

    @Test
    public void noAcknowledgementForwarderIsStartedForMessageWithoutSession() {
        setUpMockForTwinEventsSubscription();
        final var underTest = actorSystemResource.newActor(getProps());
        subscribeForTwinEvents(underTest);
        final var message = sendThingMessage(ThingId.of("org.eclipse.test:thing"), "no-session");

        underTest.tell(message, ActorRef.noSender());

        sinkProbe.request(1L);
        sinkProbe.expectNoMessage();
        assertThat(hasAcknowledgementForwarder(underTest, message)).isFalse();
    }

    private boolean hasAcknowledgementForwarder(final ActorRef streamingSessionActor, final Signal<?> signal) {
        final var testKit = actorSystemResource.newTestKit();
        final var forwarderPath = streamingSessionActor.path()
                .child(AcknowledgementForwarderActor.determineActorName(signal.getDittoHeaders()));
        actorSystemResource.getActorSystem().actorSelection(forwarderPath).tell(new Identify(1), testKit.getRef());
        return testKit.expectMsgClass(ActorIdentity.class).getActorRef().isPresent();
    }

    private static SendThingMessage<?> sendThingMessage(final ThingId thingId, final String correlationId) {
        final var message = Message.newBuilder(MessageHeaders.newBuilder(MessageDirection.TO, thingId, "subject")
                        .contentType("text/plain")
                        .build())
                .payload("payload")
                .build();
        return SendThingMessage.of(thingId, message, DittoHeaders.newBuilder()
                .correlationId(correlationId)
                .channel(TopicPath.Channel.LIVE.getName())
                .responseRequired(true)
                .readGrantedSubjects(List.of(AuthorizationSubject.newInstance("ditto:ditto")))
                .build());
    }

    @Test
    public void outgoingEventForOtherThingIdIsDroppedBeforeNamespaceAccessCheck() {
        final NamespaceAccessValidatorFactory namespaceAccessValidatorFactory =
                Mockito.mock(NamespaceAccessValidatorFactory.class);
        final NamespaceAccessValidator namespaceAccessValidator = Mockito.mock(NamespaceAccessValidator.class);
        Mockito.when(namespaceAccessValidatorFactory.createValidator(Mockito.any(DittoHeaders.class), Mockito.anyString()))
                .thenReturn(namespaceAccessValidator);
        Mockito.when(namespaceAccessValidator.isNamespaceAccessible(Mockito.anyString())).thenReturn(true);
        setUpMockForTwinEventsSubscription();

        final var underTest = actorSystemResource.newActor(getProps(namespaceAccessValidatorFactory));
        final var requestedThingId = ThingId.of("org.eclipse.test.requested:thing");
        subscribeForTwinEvents(underTest, null, Set.of(requestedThingId));

        underTest.tell(thingDeleted(ThingId.of("org.eclipse.test.other:thing")), ActorRef.noSender());
        underTest.tell(thingDeleted(requestedThingId), ActorRef.noSender());

        assertThat(sinkProbe.requestNext().getJsonifiable()).isInstanceOf(ThingDeleted.class);
        Mockito.verify(namespaceAccessValidator).isNamespaceAccessible("org.eclipse.test.requested");
        Mockito.verify(namespaceAccessValidator, Mockito.never()).isNamespaceAccessible("org.eclipse.test.other");
    }

    private static ThingDeleted thingDeleted(final ThingId thingId) {
        return ThingDeleted.of(thingId, 1L, null,
                DittoHeaders.newBuilder()
                        .readGrantedSubjects(List.of(AuthorizationSubject.newInstance("ditto:ditto")))
                        .build(),
                null);
    }

    @Test
    public void filterWithThingAndFeaturePlaceholdersIsResolved() {
        setUpMockForTwinEventsSubscription();
        final var underTest = actorSystemResource.newActor(getProps());
        subscribeForTwinEvents(underTest, "and(eq(thing:name,'thing'),eq(feature:id,'lamp'))");

        final var matchingSignal = FeaturePropertiesModified.of(ThingId.of("org.eclipse.test:thing"), "lamp",
                FeatureProperties.newBuilder().set("on", true).build(), 1L, null,
                DittoHeaders.newBuilder()
                        .readGrantedSubjects(List.of(AuthorizationSubject.newInstance("ditto:ditto")))
                        .build(),
                null);
        final var otherFeatureSignal = FeaturePropertiesModified.of(ThingId.of("org.eclipse.test:thing"), "other",
                FeatureProperties.newBuilder().set("on", true).build(), 1L, null,
                matchingSignal.getDittoHeaders(), null);
        underTest.tell(matchingSignal, ActorRef.noSender());
        underTest.tell(otherFeatureSignal, ActorRef.noSender());

        assertThat(matchesSessionFilter(sinkProbe.requestNext())).isTrue();
        assertThat(matchesSessionFilter(sinkProbe.requestNext())).isFalse();
    }

    @Test
    public void filterWithUnsupportedPlaceholderIsRejected() {
        setUpMockForTwinEventsSubscription();
        final var underTest = actorSystemResource.newActor(getProps());
        final var startStreaming = StartStreaming.getBuilder(StreamingType.EVENTS, testName.getMethodName(),
                        authorizationContext)
                .withFilter("eq(policy:id,'org.eclipse.test:policy')")
                .build();

        underTest.tell(startStreaming, ActorRef.noSender());

        assertThat(sinkProbe.requestNext().getJsonifiable()).isInstanceOf(InvalidRqlExpressionException.class);
    }

    private static boolean matchesSessionFilter(final SessionedJsonifiable sessionedJsonifiable) {
        final var signal = (Signal<?>) sessionedJsonifiable.getJsonifiable();
        final var session = sessionedJsonifiable.getSession().orElseThrow();
        return session.matchesFilter(session.mergeThingWithExtra(signal, JsonObject.empty()), signal);
    }

    private static String getTokenString() {
        return getTokenString(Instant.now().plusSeconds(60L));
    }

    private static String getTokenString(final Instant expiration) {
        final var header = "{\"header\":\"foo\"}";
        final var payload = "{\"payload\":\"bar\",\"exp\":" + expiration.getEpochSecond() + "}";
        final var signature = "{\"signature\":\"baz\"}";
        return base64(header) + "." + base64(payload) + "." + base64(signature);
    }

    private static String base64(final String value) {
        return new String(Base64.getEncoder().encode(value.getBytes()));
    }

    private Props getProps(final String... declaredAcks) {
        return StreamingSessionActor.props(getConnect(getAcknowledgementLabels(declaredAcks)),
                mockSub,
                commandRouterProbe.ref(),
                DefaultStreamingConfig.of(ConfigFactory.empty()),
                HeaderTranslator.empty(),
                Props.create(Actor.class, () -> new TestActor(new LinkedBlockingDeque<>())),
                Props.create(Actor.class, () -> new TestActor(new LinkedBlockingDeque<>())),
                mockValidator,
                mockAuthenticationResultProvider,
                null);
    }

    private Props getPropsWithMaxSessionLag(final String maxSessionLag) {
        return StreamingSessionActor.props(getConnect(getAcknowledgementLabels()),
                mockSub,
                commandRouterProbe.ref(),
                DefaultStreamingConfig.of(ConfigFactory.parseString("streaming.max-session-lag = " + maxSessionLag)),
                HeaderTranslator.empty(),
                Props.create(Actor.class, () -> new TestActor(new LinkedBlockingDeque<>())),
                Props.create(Actor.class, () -> new TestActor(new LinkedBlockingDeque<>())),
                mockValidator,
                mockAuthenticationResultProvider,
                null);
    }

    private Props getProps(final NamespaceAccessValidatorFactory namespaceAccessValidatorFactory) {
        return StreamingSessionActor.props(getConnect(getAcknowledgementLabels()),
                mockSub,
                commandRouterProbe.ref(),
                DefaultStreamingConfig.of(ConfigFactory.empty()),
                HeaderTranslator.empty(),
                Props.create(Actor.class, () -> new TestActor(new LinkedBlockingDeque<>())),
                Props.create(Actor.class, () -> new TestActor(new LinkedBlockingDeque<>())),
                mockValidator,
                mockAuthenticationResultProvider,
                namespaceAccessValidatorFactory);
    }

    private void onDeclareAckLabels(final CompletionStage<Void> answer) {
        Mockito.when(mockSub.declareAcknowledgementLabels(Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(answer);
    }

    private void setUpMockForTwinEventsSubscription() {
        Mockito.when(mockSub.subscribe(Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(CompletableFuture.completedFuture(null));
    }

    private void subscribeForTwinEvents(final ActorRef underTest) {
        subscribeForTwinEvents(underTest, null);
    }

    private void subscribeForTwinEvents(final ActorRef underTest, @Nullable final String filter) {
        subscribeForTwinEvents(underTest, filter, Set.of());
    }

    private void subscribeForTwinEvents(final ActorRef underTest, @Nullable final String filter,
            final Set<ThingId> thingIds) {
        subscribe(underTest, StreamingType.EVENTS, filter, thingIds);
    }

    private void subscribe(final ActorRef underTest, final StreamingType streamingType,
            final Set<ThingId> thingIds) {
        subscribe(underTest, streamingType, null, thingIds);
    }

    private void subscribe(final ActorRef underTest, final StreamingType streamingType,
            @Nullable final String filter, final Set<ThingId> thingIds) {
        final var authorizationContext =
                AuthorizationContext.newInstance(DittoAuthorizationContextType.PRE_AUTHENTICATED_HTTP,
                        AuthorizationSubject.newInstance("ditto:ditto"));

        final var startStreaming =
                StartStreaming.getBuilder(streamingType, testName.getMethodName(), authorizationContext)
                        .withFilter(filter)
                        .withThingIds(thingIds)
                        .build();
        underTest.tell(startStreaming, ActorRef.noSender());

        final var sessionedJsonifiable = sinkProbe.requestNext();

        assertThat(sessionedJsonifiable.getJsonifiable()).isEqualTo(new StreamingAck(streamingType, true));
    }

    private Connect getConnect(final Set<AcknowledgementLabel> declaredAcks) {
        return new Connect(sourceQueue,
                testName.getMethodName(),
                "WS",
                JsonSchemaVersion.LATEST,
                null,
                declaredAcks,
                authorizationContext,
                DittoHeaders.empty(),
                List.of(),
                killSwitch);
    }

    private static Set<AcknowledgementLabel> getAcknowledgementLabels(final String... ackLabelNames) {
        return Stream.of(ackLabelNames).map(AcknowledgementLabel::of).collect(Collectors.toSet());
    }

    private static Set<AcknowledgementRequest> getAcknowledgementRequests(final String... ackLabelNames) {
        return Stream.of(ackLabelNames)
                .map(AcknowledgementRequest::parseAcknowledgementRequest)
                .collect(Collectors.toSet());
    }

}
