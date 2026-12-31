/*
 * Copyright (c) 2019 Contributors to the Eclipse Foundation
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
package org.eclipse.ditto.internal.utils.persistentactors;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;

import javax.annotation.Nullable;

import org.apache.pekko.Done;
import org.apache.pekko.NotUsed;
import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.ActorSystem;
import org.apache.pekko.actor.OneForOneStrategy;
import org.apache.pekko.actor.Props;
import org.apache.pekko.actor.ReceiveTimeout;
import org.apache.pekko.actor.Status;
import org.apache.pekko.actor.SupervisorStrategy;
import org.apache.pekko.actor.Terminated;
import org.apache.pekko.cluster.pubsub.DistributedPubSubMediator;
import org.apache.pekko.cluster.sharding.ShardRegion;
import org.apache.pekko.japi.pf.DeciderBuilder;
import org.apache.pekko.japi.pf.FI;
import org.apache.pekko.japi.pf.ReceiveBuilder;
import org.apache.pekko.pattern.AskTimeoutException;
import org.apache.pekko.pattern.Patterns;
import org.apache.pekko.pattern.StatusReply;
import org.apache.pekko.persistence.query.EventEnvelope;
import org.apache.pekko.stream.javadsl.Source;
import org.apache.pekko.stream.javadsl.StreamRefs;
import org.bson.BsonDocument;
import org.eclipse.ditto.base.api.commands.sudo.SudoCommand;
import org.eclipse.ditto.base.model.common.HttpStatus;
import org.eclipse.ditto.base.model.entity.id.EntityId;
import org.eclipse.ditto.base.model.exceptions.DittoInternalErrorException;
import org.eclipse.ditto.base.model.exceptions.DittoRuntimeException;
import org.eclipse.ditto.base.model.exceptions.DittoRuntimeExceptionBuilder;
import org.eclipse.ditto.base.model.exceptions.EnforcementTimeoutException;
import org.eclipse.ditto.base.model.headers.DittoHeaderDefinition;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.headers.DittoHeadersBuilder;
import org.eclipse.ditto.base.model.headers.WithDittoHeaders;
import org.eclipse.ditto.base.model.signals.Signal;
import org.eclipse.ditto.base.model.signals.WithResource;
import org.eclipse.ditto.base.model.signals.WithType;
import org.eclipse.ditto.base.model.signals.commands.Command;
import org.eclipse.ditto.base.model.signals.commands.CommandResponse;
import org.eclipse.ditto.base.model.signals.commands.streaming.SubscribeForPersistedEvents;
import org.eclipse.ditto.base.model.signals.events.Event;
import org.eclipse.ditto.base.model.signals.events.GlobalEventRegistry;
import org.eclipse.ditto.base.service.actors.ShutdownBehaviour;
import org.eclipse.ditto.base.service.config.supervision.ExponentialBackOff;
import org.eclipse.ditto.base.service.config.supervision.ExponentialBackOffConfig;
import org.eclipse.ditto.base.service.config.supervision.SupervisorConfig;
import org.eclipse.ditto.base.service.signaltransformer.SignalTransformer;
import org.eclipse.ditto.base.service.signaltransformer.SignalTransformers;
import org.eclipse.ditto.internal.utils.cluster.SignalAccepted;
import org.eclipse.ditto.internal.utils.cluster.StopShardedActor;
import org.eclipse.ditto.internal.utils.config.ScopedConfig;
import org.eclipse.ditto.internal.utils.metrics.DittoMetrics;
import org.eclipse.ditto.internal.utils.metrics.instruments.counter.Counter;
import org.eclipse.ditto.internal.utils.metrics.instruments.timer.PreparedTimer;
import org.eclipse.ditto.internal.utils.metrics.instruments.timer.StartedTimer;
import org.eclipse.ditto.internal.utils.namespaces.BlockedNamespaces;
import org.eclipse.ditto.internal.utils.pekko.actors.AbstractActorWithStashWithTimers;
import org.eclipse.ditto.internal.utils.pekko.logging.DittoLoggerFactory;
import org.eclipse.ditto.internal.utils.pekko.logging.ThreadSafeDittoLoggingAdapter;
import org.eclipse.ditto.internal.utils.persistence.mongo.AbstractMongoEventAdapter;
import org.eclipse.ditto.internal.utils.persistence.mongo.DittoBsonJson;
import org.eclipse.ditto.internal.utils.persistence.mongo.streaming.MongoReadJournal;
import org.eclipse.ditto.internal.utils.tracing.DittoTracing;
import org.eclipse.ditto.internal.utils.tracing.span.SpanOperationName;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.policies.enforcement.AbstractEnforcerActor;

import com.typesafe.config.Config;

/**
 * Sharded Supervisor of persistent actors. It:
 * <ol>
 * <li>restarts failed child actor after exponential backoff,</li>
 * <li>shuts down self on command, and</li>
 * <li>handles initialization errors by becoming corrupted for a time.</li>
 * </ol>
 *
 * @param <E> the type of the EntityId
 * @param <S> the type of the Signal
 */
public abstract class AbstractPersistenceSupervisor<E extends EntityId, S extends Signal<?>>
        extends AbstractActorWithStashWithTimers {

    private static final String ENFORCEMENT_TIMER = "enforcement";
    private static final String ENFORCEMENT_TIMER_SEGMENT_ENFORCEMENT = "enf";
    private static final String ENFORCEMENT_TIMER_SEGMENT_PROCESSING = "process";
    private static final String ENFORCEMENT_TIMER_SEGMENT_RESPONSE_FILTER = "resp_filter";
    private static final String ENFORCEMENT_TIMER_TAG_CHANNEL = "channel";
    private static final String ENFORCEMENT_TIMER_TAG_RESOURCE = "resource";
    private static final String ENFORCEMENT_TIMER_TAG_CATEGORY = "category";
    private static final String ENFORCEMENT_TIMER_TAG_OUTCOME = "outcome";
    private static final String ENFORCEMENT_TIMER_TAG_OUTCOME_FAIL = "fail";
    private static final String ENFORCEMENT_TIMER_TAG_OUTCOME_SUCCESS = "success";

    private static final Counter SUDO_COMMANDS_COUNTER = DittoMetrics.counter("sudo_commands");
    private static final String SUDO_COMMAND_COUNTER_TAG_TYPE = "type";

    protected static final String PERSISTENCE_ACTOR_NAME = "pa";

    protected final ThreadSafeDittoLoggingAdapter log = DittoLoggerFactory.getThreadSafeDittoLoggingAdapter(this);

    private final SupervisorStrategy supervisorStrategy;

    protected final MongoReadJournal mongoReadJournal;
    protected final Executor enforcementExecutor;

    @Nullable protected final BlockedNamespaces blockedNamespaces;

    @Nullable protected E entityId;
    @Nullable protected ActorRef persistenceActorChild;
    @Nullable protected ActorRef enforcerChild;

    protected final Duration localEnforcerAskTimeout;
    protected final Duration localAskTimeout;
    protected final Duration localAskTimeoutDuringRecovery;

    private final ExponentialBackOffConfig exponentialBackOffConfig;
    private final SignalTransformer signalTransformer;
    private final Duration shutdownTimeout;
    private ExponentialBackOff backOff;
    private boolean waitingForStopBeforeRestart = false;
    private boolean inCoordinatedShutdown = false;
    private int opCounter = 0;
    private int sudoOpCounter = 0;
    private boolean paRecovered = false;
    private boolean loggedStartupMessage = false;

    protected AbstractPersistenceSupervisor(@Nullable final BlockedNamespaces blockedNamespaces,
            final MongoReadJournal mongoReadJournal, final SupervisorConfig supervisorConfig) {
        this(null, null, blockedNamespaces, mongoReadJournal, supervisorConfig);
    }

    protected AbstractPersistenceSupervisor(@Nullable final ActorRef persistenceActorChild,
            @Nullable final ActorRef enforcerChild,
            @Nullable final BlockedNamespaces blockedNamespaces,
            final MongoReadJournal mongoReadJournal,
            final SupervisorConfig supervisorConfig) {

        final ActorSystem system = context().system();
        final Config dittoExtensionsConfig = ScopedConfig.dittoExtension(system.settings().config());
        this.signalTransformer = SignalTransformers.get(system, dittoExtensionsConfig);
        this.persistenceActorChild = persistenceActorChild;
        this.enforcerChild = enforcerChild;
        this.blockedNamespaces = blockedNamespaces;
        this.mongoReadJournal = mongoReadJournal;
        this.enforcementExecutor = system.dispatchers().lookup(AbstractEnforcerActor.ENFORCEMENT_DISPATCHER);
        this.localAskTimeout = supervisorConfig.getLocalAskTimeoutConfig().getLocalAskTimeout();
        this.localAskTimeoutDuringRecovery = supervisorConfig.getLocalAskTimeoutConfig().getLocalAskTimeoutDuringRecovery();
        this.localEnforcerAskTimeout = supervisorConfig.getLocalAskTimeoutConfig().getLocalEnforcerAskTimeout();
        this.exponentialBackOffConfig = supervisorConfig.getExponentialBackOffConfig();
        this.shutdownTimeout = supervisorConfig.getShutdownTimeout();
        this.backOff = ExponentialBackOff.initial(exponentialBackOffConfig);
        this.supervisorStrategy = new OneForOneStrategy(
                DeciderBuilder
                        .matchAny(error -> {
                            log.error(error, "Got error in child. Stopping child actor for entityID <{}>.", entityId);
                            return SupervisorStrategy.stop();
                        }).build()
        );
    }

    /**
     * @return ID of the entity this actor supervises.
     * @throws Exception if entity ID of this actor cannot be determined.
     */
    protected abstract E getEntityId() throws Exception;

    /**
     * Get the props of the supervised persistence actor.
     *
     * @param entityId entity ID of this actor.
     * @return props of the child actor.
     */
    protected abstract Props getPersistenceActorProps(E entityId);

    /**
     * Get the props of the supervised persistence enforcer actor.
     *
     * @param entityId entity ID of this actor.
     * @return props of the child actor.
     */
    protected abstract Props getPersistenceEnforcerProps(E entityId);

    /**
     * Get the shutdown behavior appropriate for this actor.
     *
     * @param entityId ID of the entity this actor supervises.
     * @return the shutdown behavior.
     */
    protected abstract ShutdownBehaviour getShutdownBehaviour(E entityId);

    /**
     * Whether to start child actor immediately in {@link #preStart()} method or wait for {@link Control#INIT_DONE}
     * message to start supervised child actor.
     *
     * @return {@code true} if child actor is started in {@link #preStart()} method or {@code false} if the
     * implementation signals finished initialization with {@link Control#INIT_DONE} message. Default is {@code true}.
     */
    protected boolean shouldStartChildImmediately() {
        return true;
    }

    protected Receive activeBehaviour(final Runnable matchProcessNextTwinMessageBehavior,
            final FI.UnitApply<Object> matchAnyBehavior) {

        return ReceiveBuilder.create()
                .match(Terminated.class, this::childTerminated)
                .matchEquals(Control.START_CHILDREN, this::startChildren)
                .matchEquals(Control.PASSIVATE, this::passivate)
                .matchEquals(Control.PA_RECOVERED, this::paRecovered)
                .matchEquals(Control.SUDO_COMMAND_DONE, this::decrementSudoOpCounter)
                .matchEquals(Control.SHUTDOWN_TIMEOUT, this::shutdownTimeoutReached)
                .match(ProcessNextTwinMessage.class, decrementOpCounter(matchProcessNextTwinMessageBehavior))
                .match(StopShardedActor.class, this::stopShardedActor)
                .match(SudoCommand.class, this::forwardSudoCommandToChildIfAvailable)
                .match(WithDittoHeaders.class, w -> w.getDittoHeaders().isSudo(),
                        this::forwardDittoSudoToChildIfAvailable)
                .match(SubscribeForPersistedEvents.class, this::handleStreamPersistedEvents)
                .match(DistributedPubSubMediator.SubscribeAck.class, ack ->
                        log.debug("Got pub/sub subscribe ack: {}", ack)
                )
                .matchAny(matchAnyBehavior)
                .build();
    }

    private void handleStreamPersistedEvents(final SubscribeForPersistedEvents subscribeForPersistedEvents) {

        final EntityId commandEntityId = subscribeForPersistedEvents.getEntityId();
        final String persistenceId = commandEntityId.getEntityType() + ":" + commandEntityId;
        log.info("Starting to stream persisted events for pid <{}>: {}", persistenceId, subscribeForPersistedEvents);

        final Optional<Instant> fromHistoricalTimestamp = subscribeForPersistedEvents.getFromHistoricalTimestamp();
        final Optional<Instant> toHistoricalTimestamp = subscribeForPersistedEvents.getToHistoricalTimestamp();

        final ActorRef sender = getSender();
        final ActorRef self = getSelf();
        final ActorSystem system = getContext().getSystem();
        askEnforcerChild(subscribeForPersistedEvents)
                .whenCompleteAsync((enforcedStreamPersistedEvents, throwable) -> {
                    if (enforcedStreamPersistedEvents instanceof DittoRuntimeException dre) {
                        log.withCorrelationId(subscribeForPersistedEvents)
                                .info("Got DittoRuntimeException handling SubscribeForPersistedEvents: " +
                                                "<{}: {}>", dre.getClass().getSimpleName(), dre.getMessage());
                        sender.tell(dre, self);
                    } else if (null != enforcedStreamPersistedEvents) {
                        final Predicate<Event<?>> persistedEventFilter;
                        try {
                            persistedEventFilter = createPersistedEventFilter(subscribeForPersistedEvents);
                        } catch (final DittoRuntimeException dre) {
                            log.withCorrelationId(subscribeForPersistedEvents)
                                    .info("Got DittoRuntimeException creating persisted-event filter: " +
                                                    "<{}: {}>", dre.getClass().getSimpleName(), dre.getMessage());
                            sender.tell(dre, self);
                            return;
                        }
                        final Source<Long, NotUsed> startRevisionSource = fromHistoricalTimestamp
                                .map(fromTs -> mongoReadJournal.getLastSnapshotSequenceNumberBeforeTimestamp(
                                                persistenceId, fromTs)
                                        .mergePrioritized(
                                                Source.single(subscribeForPersistedEvents
                                                        .getFromHistoricalRevision()),
                                                2,
                                                1,
                                                false
                                        )
                                )
                                .orElseGet(() ->
                                        Source.single(subscribeForPersistedEvents.getFromHistoricalRevision()));
                        final var sourceRef = startRevisionSource
                                .flatMapConcat(startRevision ->
                                        mongoReadJournal.currentEventsByPersistenceId(
                                                persistenceId,
                                                startRevision,
                                                subscribeForPersistedEvents.getToHistoricalRevision()
                                        ))
                                .map(eventEnvelope ->
                                        mapJournalEntryToEvent(
                                                (SubscribeForPersistedEvents) enforcedStreamPersistedEvents,
                                                eventEnvelope))
                                .filter(event ->
                                        fromHistoricalTimestamp.flatMap(instant ->
                                                event.getTimestamp().map(eventTs -> eventTs.isAfter(instant))
                                        ).orElse(true)
                                )
                                .filter(persistedEventFilter::test)
                                .takeWhile(event ->
                                        toHistoricalTimestamp.flatMap(instant ->
                                                event.getTimestamp().map(eventTs -> eventTs.isBefore(instant))
                                        ).orElse(true)
                                )
                                .runWith(StreamRefs.sourceRef(), system);
                        sender.tell(sourceRef, self);
                    } else if (null != throwable) {
                        log.withCorrelationId(subscribeForPersistedEvents)
                                .warning(throwable, "Got throwable: <{}: {}>", throwable.getClass().getSimpleName(),
                                            throwable.getMessage());
                    }
                }, enforcementExecutor);
    }

    /**
     * Creates the filter to apply to events subscribed to via the passed {@code subscribe} message.
     *
     * @param subscribe the subscribe message containing an RQL "filter" for applying filtering
     * @return the predicate to apply to each persisted event
     */
    protected abstract Predicate<Event<?>> createPersistedEventFilter(SubscribeForPersistedEvents subscribe);

    private Event<?> mapJournalEntryToEvent(final SubscribeForPersistedEvents enforcedSubscribeForPersistedEvents,
            final EventEnvelope eventEnvelope) {

        final BsonDocument event = (BsonDocument) eventEnvelope.event();
        final JsonObject eventAsJsonObject = DittoBsonJson.getInstance()
                .serialize(event);

        final DittoHeadersBuilder<?, ?> dittoHeadersBuilder = enforcedSubscribeForPersistedEvents.getDittoHeaders()
                .toBuilder();
        eventAsJsonObject.getValue(AbstractMongoEventAdapter.HISTORICAL_EVENT_HEADERS)
                .ifPresent(obj -> dittoHeadersBuilder.putHeader(
                        DittoHeaderDefinition.HISTORICAL_HEADERS.getKey(), obj.toString())
                );
        return GlobalEventRegistry.getInstance().parse(eventAsJsonObject, dittoHeadersBuilder.build());
    }

    /**
     * Create a builder for an exception to report unavailability of the entity.
     *
     * @param entityId the entity ID, or null if the actor is corrupted.
     * @return the exception builder.
     */
    protected abstract DittoRuntimeExceptionBuilder<?> getUnavailableExceptionBuilder(@Nullable E entityId);

    /**
     * Hook for modifying an EnforcerActor enforced command before it gets sent to the PersistenceActor.
     *
     * @param enforcedCommand the already enforced command to potentially modify.
     * @return the potentially modified command.
     */
    protected CompletionStage<Object> modifyEnforcerActorEnforcedSignalResponse(final Object enforcedCommand) {
        return CompletableFuture.completedFuture(enforcedCommand);
    }

    /**
     * Hook for modifying a PersistenceActor command response before it gets sent to the EnforcerActor again for
     * filtering.
     *
     * @param enforcedSignal the already enforced signal which was sent to the PersistenceActor.
     * @param persistenceCommandResponse the command response sent by the PersistenceActor to potentially modify.
     * @return the potentially modified command response.
     */
    protected CompletionStage<Object> modifyTargetActorCommandResponse(final Signal<?> enforcedSignal,
            final Object persistenceCommandResponse) {
        return CompletableFuture.completedFuture(persistenceCommandResponse);
    }


    /**
     * Hook for handling unexpected PersistenceActor exceptions before response is sent back to the SupervisorActor.
     *
     * @param enforcedCommand the enforced initial command
     * @param throwable the throwable
     * @return a new {@link java.util.concurrent.CompletionStage} failed with the initial throwable.
     */
    protected CompletionStage<Object> handleTargetActorAndEnforcerException(final Signal<?> enforcedCommand,
            final Throwable throwable) {
        return CompletableFuture.failedFuture(throwable);
    }

    /**
     * Return a preferably static supervisor strategy for this actor. By default, child actor is stopped when killed
     * or failing, triggering restart after exponential back-off.
     * Overriding method should return a static object if possible to conserve memory.
     *
     * @return The default supervisor strategy.
     */
    @Override
    public SupervisorStrategy supervisorStrategy() {
        return supervisorStrategy;
    }

    @Override
    public void preStart() throws Exception {
        super.preStart();
        try {
            entityId = getEntityId();
            if (shouldStartChildImmediately()) {
                getSelf().tell(Control.INIT_DONE, getSelf());
            } else {
                log.debug("Not starting child actor, waiting for initialization to be finished.");
            }
        } catch (final Exception e) {
            log.error(e, "Failed to determine entity ID; becoming corrupted.");
            becomeCorrupted();
        }
    }

    @Override
    public void postStop() throws Exception {
        log.debug("Supervisor stopping for entity <{}> with opCounter=<{}>, sudoOpCounter=<{}>, " +
                        "inCoordinatedShutdown=<{}>",
                entityId, opCounter, sudoOpCounter, inCoordinatedShutdown);
        super.postStop();
    }

    @Override
    public Receive createReceive() {
        return ReceiveBuilder.create()
                .matchEquals(Control.INIT_DONE, initDone -> {
                    entityId = getEntityId();
                    startChildren(Control.START_CHILDREN);
                    unstashAll();
                    becomeActive(getShutdownBehaviour(entityId));
                })
                .matchAny(this::handleMessagesDuringStartup)
                .build();
    }

    /**
     * Become corrupted because this actor cannot start.
     */
    protected void becomeCorrupted() {
        getContext().setReceiveTimeout(getCorruptedReceiveTimeout());
        getContext().become(ReceiveBuilder.create()
                .match(ReceiveTimeout.class, timeout -> {
                    getContext().cancelReceiveTimeout();
                    passivate(Control.PASSIVATE);
                })
                .match(StopShardedActor.class, trigger -> getContext().stop(getSelf()))
                .matchAny(message -> replyUnavailableException(message, getSender()))
                .build());
    }

    /**
     * Asks the {@link org.eclipse.ditto.policies.enforcement.AbstractEnforcerActor} child the passed {@code signal},
     * responding with a CompletionStage which is completed with the response.
     * As the enforcer child is always located on the same node, this is a local method call, so the applied ask timeout
     * is very low.
     *
     * @param signal the signal to ask the enforcer.
     * @return the completion stage with the response (the enforced signal) or a failed stage when e.g. enforcement
     * failed due to lacking permissions.
     */
    protected CompletionStage<Object> askEnforcerChild(final Signal<?> signal) {
        return Patterns.ask(enforcerChild, signal, localEnforcerAskTimeout);
    }

    /**
     * Asks the "target actor" (being either the {@link AbstractPersistenceActor} for "twin" commands or e.g. a
     * pub/sub actor reference for "live" commands/messages) - which is determined by
     * {@link #getTargetActorForSendingEnforcedMessageTo(Object, boolean, org.apache.pekko.actor.ActorRef)} - the passed {@code message}.
     *
     * @param message the message to ask the target actor.
     * @param shouldSendResponse whether the message should send a response or not.
     * @param sender the sender which originally sent the message.
     * @param <T> the type of the message.
     * @return the completion stage with the response for the message or a failed stage.
     */
    protected <T> CompletionStage<Object> askTargetActor(final T message, final boolean shouldSendResponse,
            final ActorRef sender) {

        return getTargetActorForSendingEnforcedMessageTo(message, shouldSendResponse, sender)
                .thenCompose(this::askOrForwardToTargetActor)
                .thenApply(response -> {
                    if (null == response) {
                        throw getUnavailableExceptionBuilder(entityId)
                                .dittoHeaders(getDittoHeaders(message))
                                .build();
                    } else {
                        return response;
                    }
                });
    }

    /**
     * Get the number of ongoing ops.
     *
     * @return The op counter.
     */
    protected int getOpCounter() {
        return opCounter;
    }

    /**
     * Decrement the op counter when receiving a non-sudo signal.
     *
     * @param signal the signal.
     */
    protected void decrementOpCounter(final Signal<?> signal) {
        if (opCounter > 0) {
            --opCounter;
        } else {
            log.withCorrelationId(signal)
                    .warning("Not decrementing opCounter below 0 for signal <{}>", signal.getType());
        }
        if (log.isDebugEnabled()) {
            log.withCorrelationId(signal)
                    .debug("opCounter decremented to <{}> for signal <{}>", opCounter, signal.getType());
        }
    }

    /**
     * Increment the op counter after completing processing a non-sudo signal.
     *
     * @param signal the signal.
     */
    protected void incrementOpCounter(final Signal<?> signal) {
        ++opCounter;
        if (log.isDebugEnabled()) {
            log.withCorrelationId(signal)
                    .debug("opCounter incremented to <{}> for signal <{}>", opCounter, signal.getType());
        }
    }

    /**
     * Stop this actor, either because the shard region is shutting down (hand-off) or because this actor asked to be
     * passivated. Stops immediately if no ops are in flight. Otherwise the stop is deferred until all in-flight ops
     * are done, bounded by the configured supervisor {@code shutdown-timeout}.
     *
     * @param trigger the stop message sent by the shard region.
     */
    protected void stopShardedActor(final StopShardedActor trigger) {
        if (opCounter == 0 && sudoOpCounter == 0) {
            log.debug("Stopping: no ongoing ops.");
            getContext().stop(getSelf());
        } else {
            if (!inCoordinatedShutdown) {
                // start the timer only once, so that further stop messages cannot push the deadline out
                inCoordinatedShutdown = true;
                getTimers().startSingleTimer(Control.SHUTDOWN_TIMEOUT, Control.SHUTDOWN_TIMEOUT, shutdownTimeout);
            }
            log.debug("Waiting for <{}> ops and <{}> sudo ops before stopping", opCounter, sudoOpCounter);
        }
    }

    /**
     * Hook called on the actor's thread once a signal received by the supervisor was processed (enforced and
     * forwarded to its target actor, or rejected), before stashed signals are unstashed.
     * The default implementation does nothing.
     *
     * @param transformedSignal the processed signal after the signal transformation.
     */
    protected void onSignalProcessed(final Signal<?> transformedSignal) {
        // nothing to do by default
    }

    private FI.UnitApply<ProcessNextTwinMessage> decrementOpCounter(
            final Runnable matchProcessNextTwinMessageBehavior) {
        return processNextTwinMessage -> {
            decrementOpCounter(processNextTwinMessage.signal());
            onSignalProcessed(processNextTwinMessage.transformedSignal());
            matchProcessNextTwinMessageBehavior.run();
            requeueStopIfOpsDone();
        };
    }

    private void decrementSudoOpCounter(final Control sudoCommandDone) {
        if (sudoOpCounter > 0) {
            --sudoOpCounter;
        } else {
            // e.g. a sudo command sent directly to the persistence actor by a signal transformer; the supervisor
            // did not count it, so there is nothing to decrement
            log.debug("Ignoring SUDO_COMMAND_DONE without a matching in-flight sudo op.");
        }
        requeueStopIfOpsDone();
    }

    private void requeueStopIfOpsDone() {
        if (inCoordinatedShutdown && opCounter == 0 && sudoOpCounter == 0) {
            // Do not stop right away: signals stashed while a twin op was in flight may just have been unstashed to
            // the head of the mailbox. Queueing the stop behind them makes sure they are processed first.
            log.debug("Ongoing ops done, queueing stop behind pending messages.");
            getSelf().tell(new StopShardedActor(), ActorRef.noSender());
        }
    }

    private void shutdownTimeoutReached(final Control trigger) {
        log.warning("Shutdown timeout <{}> reached; aborting <{}> ops and <{}> sudo ops, stopping myself",
                shutdownTimeout, opCounter, sudoOpCounter);
        getContext().stop(getSelf());
    }

    private CompletionStage<Object> askOrForwardToTargetActor(
            @Nullable final TargetActorWithMessage targetActorWithMessage) {

        if (null != targetActorWithMessage && targetActorWithMessage.isTargetActorResponse()) {
            return CompletableFuture.completedFuture(targetActorWithMessage.message());
        } else if (null != targetActorWithMessage) {
            final ActorRef targetActor = targetActorWithMessage.targetActor();
            if (!targetActorWithMessage.messageTimeout().isZero()) {
                return Patterns.ask(
                                targetActor,
                                targetActorWithMessage.message(),
                                targetActorWithMessage.messageTimeout()
                        )
                        .thenApply(targetActorWithMessage.responseOrErrorConverter())
                        .exceptionally(throwable -> targetActorWithMessage.responseOrErrorConverter().apply(throwable));
            } else {
                // special case: no response expected
                if (targetActor.equals(persistenceActorChild)) {
                    return Patterns.ask(
                                    targetActor,
                                    targetActorWithMessage.message(),
                                    determineAskTimeoutForPersistenceActorForwarding(true) // calculate timeout for ACK only
                            )
                            .thenApply(targetActorWithMessage.responseOrErrorConverter())
                            .exceptionally(throwable -> targetActorWithMessage.responseOrErrorConverter().apply(throwable));
                } else {
                    targetActor.tell(targetActorWithMessage.message(), getSelf());
                    return CompletableFuture.completedFuture(Done.getInstance());
                }
            }
        } else {
            return CompletableFuture.completedFuture(null);
        }
    }

    /**
     * Determines the {@link TargetActorWithMessage} for sending the passed enforced {@code message} to.
     * May be overwritten by implementations to determine the target actor in a different way.
     *
     * @param message the message to determine the target actor for.
     * @param shouldSendResponse whether the message should send a response or not.
     * @param sender the sender which originally sent the message.
     * @param <T> the type of the message.
     * @return the completion stage with the determined {@link TargetActorWithMessage} which includes the target actor
     * and the message to send it to
     */
    protected <T> CompletionStage<TargetActorWithMessage> getTargetActorForSendingEnforcedMessageTo(final T message,
            final boolean shouldSendResponse,
            final ActorRef sender) {

        if (null != persistenceActorChild) {
            return CompletableFuture.completedFuture(
                    new TargetActorWithMessage(
                            persistenceActorChild,
                            message,
                            determineAskTimeoutForPersistenceActorForwarding(shouldSendResponse),
                            Function.identity()
                    ));
        } else {
            return CompletableFuture.completedFuture(null);
        }
    }

    protected Duration determineAskTimeoutForPersistenceActorForwarding(final boolean shouldSendResponse) {
        if (shouldSendResponse) {
            if (paRecovered) {
                return localAskTimeout;
            } else {
                return localAskTimeoutDuringRecovery;
            }
        } else {
            return Duration.ZERO;
        }
    }

    private static DittoHeaders getDittoHeaders(final Object message) {
        return message instanceof WithDittoHeaders wdh ? wdh.getDittoHeaders() : DittoHeaders.empty();
    }

    private void becomeActive(final ShutdownBehaviour shutdownBehaviour) {
        getContext().become(
                shutdownBehaviour.createReceive().build().orElse(
                        activeBehaviour(
                                () -> {}, // ignore
                                this::enforceAndForwardToTargetActor
                        )
                )
        );
    }

    protected void becomeTwinSignalProcessingAwaiting() {
        getContext().become(
                activeBehaviour(
                        () -> {
                            unstashAll();
                            becomeActive(getShutdownBehaviour(entityId));
                        },
                        m -> {
                            log.withCorrelationId(m instanceof WithDittoHeaders w ? w : null)
                                    .debug("stashing during 'becomeTwinSignalProcessingAwaiting': <{}>",
                                            m.getClass().getSimpleName());
                            stash();
                        }
                )
        );
    }

    private void passivate(final Control passivationTrigger) {
        if (inCoordinatedShutdown) {
            log.debug("Ignoring passivate request: graceful stop already in progress.");
            return;
        }
        getContext().cancelReceiveTimeout();
        // Not PoisonPill: signals ahead of the stop message in the mailbox still start async ops.
        // StopShardedActor is handled by stopShardedActor(), which defers the real stop until all
        // in-flight ops are done, bounded by the supervisor shutdown-timeout.
        getContext().getParent().tell(new ShardRegion.Passivate(new StopShardedActor()), getSelf());
    }

    private void paRecovered(final Control paRecoveredTrigger) {
        log.debug("Persistence actor for entity with ID <{}> signaled it was recovered", entityId);
        paRecovered = true;
        if (enforcerChild != null) {
            enforcerChild.tell(AbstractEnforcerActor.Control.PA_RECOVERED, getSender());
        }
    }

    private void startChildren(final Control startChild) {
        ensurePersistenceActorBeingStarted();
        ensureEnforcerActorBeingStarted();
    }

    private void ensurePersistenceActorBeingStarted() {
        if (null == persistenceActorChild) {
            log.debug("Starting persistence actor for entity with ID <{}>.", entityId);
            assert entityId != null;
            final ActorRef paRef = getContext().actorOf(getPersistenceActorProps(entityId), PERSISTENCE_ACTOR_NAME);
            persistenceActorChild = getContext().watch(paRef);
        } else {
            log.debug("Not starting persistence child actor because it is started already.");
        }
    }

    private void ensureEnforcerActorBeingStarted() {
        if (null == enforcerChild) {
            log.debug("Starting enforcer actor for entity with ID <{}>.", entityId);
            assert entityId != null;
            final ActorRef enRef = getContext().actorOf(getPersistenceEnforcerProps(entityId), "en");
            enforcerChild = getContext().watch(enRef);
            log.debug("Now watching enforcer child: <{}>", enRef);
        } else {
            log.debug("Not starting persistence enforcer child actor because it is started already.");
        }
    }

    protected void restartChild() {
        if (persistenceActorChild != null) {
            log.debug("Restarting persistence child actor.");
            waitingForStopBeforeRestart = true;
            getContext().stop(persistenceActorChild); // start happens when "Terminated" message is received.
        }
    }

    private void childTerminated(final Terminated message) {
        if (message.getActor().equals(persistenceActorChild)) {
            persistenceActorChild = null;
            // opCounter is not reset: every in-flight twin op still pipes its ProcessNextTwinMessage back (also on
            // failure), which decrements the counter. SUDO_COMMAND_DONE is sent by the persistence actor and is lost
            // when it terminates, so the sudo counter has to be reset.
            sudoOpCounter = 0;
            if (inCoordinatedShutdown) {
                log.info("Terminating self after persistence actor <{}>", message.getActor());
                getContext().stop(getSelf());
            } else if (waitingForStopBeforeRestart) {
                log.info("Persistence actor for entity with ID <{}> was stopped and will now be started again.",
                        entityId);
                self().tell(Control.START_CHILDREN, ActorRef.noSender());
            } else {
                if (message.getAddressTerminated()) {
                    log.error("Persistence actor for entity with ID <{}> terminated abnormally " +
                            "because it crashed or because of network failure!", entityId);
                } else {
                    log.warning("Persistence actor for entity with ID <{}> terminated abnormally.", entityId);
                }
                backOff = backOff.calculateNextBackOff();
                final Duration restartDelay = backOff.getRestartDelay();
                getTimers().startSingleTimer(Control.START_CHILDREN, Control.START_CHILDREN, restartDelay);
            }
        } else if (message.getActor().equals(enforcerChild)) {
            enforcerChild = null;
            // simply restart the enforcer actor
            ensureEnforcerActorBeingStarted();
        }
    }

    private Duration getCorruptedReceiveTimeout() {
        return randomize(exponentialBackOffConfig.getCorruptedReceiveTimeout(),
                exponentialBackOffConfig.getRandomFactor());
    }

    /**
     * Return a random duration between the base duration and {@code (1 + randomFactor)} times the base duration.
     *
     * @param base the base duration.
     * @param randomFactor the random factor.
     * @return the random duration.
     */
    private static Duration randomize(final Duration base, final double randomFactor) {
        final double multiplier = 1.0 + ThreadLocalRandom.current().nextDouble() * randomFactor;
        return Duration.ofMillis((long) (base.toMillis() * multiplier));
    }

    /**
     * Forward all SudoCommand directly (bypassing enforcer) to the child if it is active or by reply immediately with
     * an exception if the child has terminated (fail fast).
     */
    private void forwardSudoCommandToChildIfAvailable(final SudoCommand<?> sudoCommand) {
        if (null != persistenceActorChild) {
            if (persistenceActorChild.equals(getSender())) {
                log.withCorrelationId(sudoCommand)
                        .warning("Received unhandled SudoCommand from persistenceActorChild '{}': {}", entityId,
                                sudoCommand);
                unhandled(sudoCommand);
            } else {
                SUDO_COMMANDS_COUNTER
                        .tag(SUDO_COMMAND_COUNTER_TAG_TYPE, sudoCommand.getType())
                        .increment();
                ++sudoOpCounter;
                persistenceActorChild.forward(sudoCommand, getContext());
            }
        } else {
            replyUnavailableException(sudoCommand, getSender());
        }
    }

    private void forwardDittoSudoToChildIfAvailable(final WithDittoHeaders withDittoHeaders) {
        final var sender = sender();
        if (null != persistenceActorChild) {
            if (persistenceActorChild.equals(sender)) {
                log.withCorrelationId(withDittoHeaders)
                        .warning("Received unhandled WithDittoHeaders from persistenceActorChild '{}': {}", entityId,
                                withDittoHeaders);
                unhandled(withDittoHeaders);
            } else {
                if (withDittoHeaders instanceof WithType withType) {
                    SUDO_COMMANDS_COUNTER
                            .tag(SUDO_COMMAND_COUNTER_TAG_TYPE, withType.getType())
                            .increment();
                } else {
                    SUDO_COMMANDS_COUNTER.increment();
                }
                ++sudoOpCounter;
                if (withDittoHeaders instanceof Signal<?> signal) {
                    signalTransformer.apply(signal, persistenceActorChild)
                            .whenComplete(
                                    (result, error) -> handleOptionalTransformationException(signal, error, sender))
                            .thenAccept(transformed -> persistenceActorChild.tell(transformed, sender));
                } else {
                    persistenceActorChild.tell(withDittoHeaders, sender);
                }
            }
        } else {
            replyUnavailableException(withDittoHeaders, sender);
        }
    }

    private void handleOptionalTransformationException(final Signal<?> signal,
            @Nullable final Throwable error, final ActorRef sender) {

        if (error != null) {
            log.withCorrelationId(signal)
                    .info("Got error during signal transformation: <{}>", error);
            final var dre = DittoRuntimeException.asDittoRuntimeException(error,
                    reason -> DittoInternalErrorException.newBuilder()
                            .dittoHeaders(signal.getDittoHeaders())
                            .cause(reason)
                            .build());
            sender.tell(dre, ActorRef.noSender());
        }
    }

    /**
     * Forward all messages to the persistenceActorChild (after applied enforcement) if it is active or by reply
     * immediately with an exception if the child has terminated (fail fast).
     */
    private void enforceAndForwardToTargetActor(final Object message) {

        final ActorRef sender = getSender();
        final ActorRef self = getSelf();
        if (message instanceof Signal<?> incomingSignal) {
            if (sender.equals(persistenceActorChild)) {
                log.withCorrelationId(incomingSignal)
                        .warning("Received unhandled message from persistenceActorChild '{}': {}",
                                entityId, message);
                unhandled(message);
            } else if (sender.equals(enforcerChild)) {
                log.withCorrelationId(incomingSignal)
                        .warning("Received unhandled message from enforcerChild '{}': {}",
                                entityId, message);
                unhandled(message);
            } else {
                final boolean replySignalAccepted = isReplySignalAcceptedRequested(incomingSignal);
                final Signal<?> signal = replySignalAccepted
                        ? removeReplySignalAcceptedHeader(incomingSignal)
                        : incomingSignal;
                if (shouldBecomeTwinSignalProcessingAwaiting(signal)) {
                    becomeTwinSignalProcessingAwaiting();
                }
                final var syncCs = signalTransformer.apply(signal, persistenceActorChild)
                        .whenCompleteAsync((result, error) ->
                                handleOptionalTransformationException(signal, error, sender),
                                enforcementExecutor
                        )
                        .thenComposeAsync(transformed ->
                                enforceSignalAndForwardToTargetActor((S) transformed, sender)
                                    .exceptionallyComposeAsync(error ->
                                            handleTargetActorAndEnforcerException(transformed, error), enforcementExecutor)
                                    .whenCompleteAsync((response, throwable) ->
                                            handleSignalEnforcementResponse(response, throwable, transformed, sender,
                                                    self, replySignalAccepted),
                                            enforcementExecutor
                                    )
                                    .handle((response, throwable) -> transformed),
                                enforcementExecutor
                        )
                        .handleAsync((transformed, throwable) -> new ProcessNextTwinMessage(signal,
                                        null != transformed ? transformed : signal),
                                enforcementExecutor
                        );
                incrementOpCounter(signal); // decremented by ProcessNextTwinMessage
                Patterns.pipe(syncCs, getContext().getDispatcher()).pipeTo(getSelf(), getSelf());
            }
        } else if (null != persistenceActorChild) {
            if (persistenceActorChild.equals(sender)) {
                log.withCorrelationId(message instanceof WithDittoHeaders withDittoHeaders ? withDittoHeaders : null)
                        .warning("Received unhandled message from persistenceActorChild '{}': {}", entityId, message);
                unhandled(message);
            } else {
                // not a signal: not incrementing the op counter
                persistenceActorChild.forward(message, getContext());
            }
        } else {
            replyUnavailableException(message, sender);
        }
    }

    /**
     * Determines whether the passed {@code signal} should stash further Signals sent to the supervisor until it was
     * processed.
     * That is required in order to guarantee in-order processing of twin commands.
     *
     * @param signal the signal to determine it for.
     * @return whether the supervisor should become signal processing awaiting for the passed signal.
     */
    protected boolean shouldBecomeTwinSignalProcessingAwaiting(final Signal<?> signal) {
        return !Signal.isChannelLive(signal) && !Signal.isChannelSmart(signal);
    }

    private static boolean isReplySignalAcceptedRequested(final Signal<?> signal) {
        return Boolean.parseBoolean(
                signal.getDittoHeaders().get(DittoHeaderDefinition.REPLY_SIGNAL_ACCEPTED.getKey()));
    }

    private static Signal<?> removeReplySignalAcceptedHeader(final Signal<?> signal) {
        return signal.setDittoHeaders(signal.getDittoHeaders()
                .toBuilder()
                .removeHeader(DittoHeaderDefinition.REPLY_SIGNAL_ACCEPTED.getKey())
                .build());
    }

    private void handleSignalEnforcementResponse(@Nullable final Object response,
            @Nullable final Throwable throwable,
            final WithDittoHeaders signal,
            final ActorRef sender,
            final ActorRef self,
            final boolean replySignalAccepted) {

        if (null != throwable) {
            final DittoRuntimeException dre = getEnforcementExceptionAsRuntimeException(throwable, signal);
            if (dre.getHttpStatus().equals(HttpStatus.PRECONDITION_FAILED)) {
                log.withCorrelationId(dre)
                        .debug("Precondition during enforcement or " +
                                "forwarding to target actor, telling sender: {}", dre);
            } else {
                log.withCorrelationId(dre)
                        .info("Received DittoRuntimeException during enforcement or " +
                                "forwarding to target actor, telling sender: {}", dre);
                if (dre instanceof DittoInternalErrorException) {
                    log.withCorrelationId(dre)
                            .error(dre, "Received DittoInternalErrorException during enforcement");
                }
            }
            sender.tell(dre, self);
        } else if (response instanceof Status.Success ||
                (response instanceof StatusReply<?> statusReply && statusReply.isSuccess()) ||
                response instanceof Done) {
            if (replySignalAccepted) {
                log.withCorrelationId(signal)
                        .debug("Telling sender <{}> that the signal was accepted, outcome: <{}>", sender.path(),
                                response);
                sender.tell(new SignalAccepted(), self);
            } else {
                log.withCorrelationId(signal)
                        .debug("Ignoring <{}> as expected 'to be ignored' outcome", response);
            }
        } else if (null != response) {
            log.withCorrelationId(signal)
                    .debug("Sending response: <{}> back to sender: <{}>", response, sender.path());
            sender.tell(response, self);
        } else {
            log.withCorrelationId(signal)
                    .error("Received nothing when enforcing signal and forwarding to " +
                            "target actor - this should not happen.");
            replyUnavailableException(signal, sender);
        }
    }

    private DittoRuntimeException getEnforcementExceptionAsRuntimeException(final Throwable throwable,
            final WithDittoHeaders signal) {

        final Throwable rootCause = unwrapCompletionException(throwable);
        final DittoRuntimeException dre;
        if (rootCause instanceof DittoRuntimeException dittoRuntimeException) {
            dre = dittoRuntimeException;
        } else if (rootCause instanceof AskTimeoutException) {
            log.withCorrelationId(signal)
                    .warning("Enforcement of signal for entity <{}> timed out: {}",
                            entityId, rootCause.getMessage());
            dre = EnforcementTimeoutException.newBuilder()
                    .dittoHeaders(signal.getDittoHeaders())
                    .cause(rootCause)
                    .build();
        } else {
            dre = DittoRuntimeException.asDittoRuntimeException(throwable, t -> {
                log.withCorrelationId(signal)
                        .warning("Encountered Throwable when interacting with enforcer " +
                                "or target actor, telling sender: {}", throwable);
                return DittoInternalErrorException.newBuilder()
                        .dittoHeaders(signal.getDittoHeaders())
                        .cause(t)
                        .build();
            });
        }
        return dre;
    }

    static Throwable unwrapCompletionException(final Throwable throwable) {
        if (throwable instanceof CompletionException && throwable.getCause() != null) {
            return unwrapCompletionException(throwable.getCause());
        }
        return throwable;
    }

    /**
     * All signals are treated in the following way:
     * <ul>
     * <li>they are sent to the enforcer child which enforces/applies authorization of the signal</li>
     * <li>after successful enforcement, they are optionally modified in {@code #modifyEnforcerActorEnforcedSignalResponse(...)}</li>
     * <li>afterwards, the enforced signal is sent to the persistence actor child in {@code #enforcerResponseToTargetActor(...)}</li>
     * <li>the persistence actor's response is handled in {@code #filterTargetActorResponseViaEnforcer(...)}
     * where the enforcer applies optionally filtering of the response</li>
     * <li>the result is returned in the CompletionStage</li>
     * </ul>
     *
     * @param signal the signal to enforce and forward to the target actor
     * @param sender the original sender of the signal.
     * @return a successful CompletionStage with the signal response or a failed stage with a DittoRuntimeException as
     * cause
     */
    protected CompletionStage<Object> enforceSignalAndForwardToTargetActor(final S signal, final ActorRef sender) {
        if (null != enforcerChild) {
            final var startedSpan = DittoTracing.newPreparedSpan(
                            signal.getDittoHeaders(),
                            SpanOperationName.of("process " + signal.getType())
                    )
                    .correlationId(signal.getDittoHeaders().getCorrelationId().orElse(null))
                    .start();
            final var tracedSignal = signal.setDittoHeaders(
                    startedSpan.propagateContext(signal.getDittoHeaders())
            );
            final StartedTimer rootTimer = createTimer(tracedSignal);
            final StartedTimer enforcementTimer = rootTimer.startNewSegment(ENFORCEMENT_TIMER_SEGMENT_ENFORCEMENT);
            return askEnforcerChild(tracedSignal)
                    .thenComposeAsync(this::modifyEnforcerActorEnforcedSignalResponse, enforcementExecutor)
                    .whenComplete((result, error) -> {
                        startedSpan.mark("enforced_policy");
                        stopTimer(enforcementTimer).accept(result, error);
                    })
                    .thenComposeAsync(enforcedCommand -> {
                        final StartedTimer processingTimer =
                                rootTimer.startNewSegment(ENFORCEMENT_TIMER_SEGMENT_PROCESSING);
                        final DittoHeaders dittoHeaders;
                        if (enforcedCommand instanceof WithDittoHeaders withDittoHeaders) {
                            dittoHeaders = withDittoHeaders.getDittoHeaders();
                        } else {
                            dittoHeaders = tracedSignal.getDittoHeaders();
                        }
                        return enforcerResponseToTargetActor(dittoHeaders, enforcedCommand, sender)
                                .whenComplete((result, error) -> {
                                    startedSpan.mark("processed");
                                    stopTimer(processingTimer).accept(result, error);
                                });
                    }, enforcementExecutor)
                    .thenComposeAsync(targetActorResponse -> {
                                final StartedTimer responseFilterTimer =
                                        rootTimer.startNewSegment(ENFORCEMENT_TIMER_SEGMENT_RESPONSE_FILTER);
                                return filterTargetActorResponseViaEnforcer(targetActorResponse)
                                        .whenComplete((result, error) -> {
                                            startedSpan.mark("filtered_response");
                                            responseFilterTimer.tag(ENFORCEMENT_TIMER_TAG_OUTCOME,
                                                    error != null ? ENFORCEMENT_TIMER_TAG_OUTCOME_FAIL :
                                                            ENFORCEMENT_TIMER_TAG_OUTCOME_SUCCESS).stop();
                                            if (null != error) {
                                                startedSpan.tagAsFailed(error);
                                            }
                                        });
                            }, enforcementExecutor
                    ).whenComplete((result, error) -> {
                        if (null != error) {
                            startedSpan.tagAsFailed(error);
                        }
                        startedSpan.finish();
                        stopTimer(rootTimer).accept(result, error);
                    });
        } else {
            log.withCorrelationId(signal).error("Could not enforce signal because enforcerChild was not present");
            return CompletableFuture.completedFuture(null);
        }
    }

    private BiConsumer<Object, Throwable> stopTimer(final StartedTimer timerToStop) {
        return (result, error) -> {
            final String outcome = error != null ?
                    ENFORCEMENT_TIMER_TAG_OUTCOME_FAIL :
                    ENFORCEMENT_TIMER_TAG_OUTCOME_SUCCESS;
            if (timerToStop.isRunning()) {
                timerToStop.tag(ENFORCEMENT_TIMER_TAG_OUTCOME, outcome)
                        .stop();
            }
        };
    }

    private StartedTimer createTimer(final WithDittoHeaders withDittoHeaders) {
        final PreparedTimer expiringTimer = DittoMetrics.timer(ENFORCEMENT_TIMER);

        withDittoHeaders.getDittoHeaders().getChannel().ifPresent(channel ->
                expiringTimer.tag(ENFORCEMENT_TIMER_TAG_CHANNEL, channel)
        );
        if (withDittoHeaders instanceof WithResource withResource) {
            expiringTimer.tag(ENFORCEMENT_TIMER_TAG_RESOURCE, withResource.getResourceType());
        }
        if (withDittoHeaders instanceof Command<?> command) {
            expiringTimer.tag(ENFORCEMENT_TIMER_TAG_CATEGORY, command.getCategory().name().toLowerCase());
        }

        return expiringTimer.start();
    }

    private CompletionStage<EnforcedSignalAndTargetActorResponse> enforcerResponseToTargetActor(
            final DittoHeaders dittoHeaders,
            @Nullable final Object enforcerResponse,
            final ActorRef sender) {

        if (null == persistenceActorChild) {
            return CompletableFuture.failedFuture(getUnavailableExceptionBuilder(entityId)
                    .dittoHeaders(dittoHeaders)
                    .build());
        } else if (enforcerResponse instanceof Signal<?> enforcedSignal) {
            log.withCorrelationId(enforcedSignal)
                    .debug("Received enforcedSignal from enforcerChild, forwarding to target actor: {}",
                            enforcedSignal);
            return askTargetActor(enforcedSignal, shouldSendResponse(enforcedSignal), sender)
                    .thenComposeAsync(response ->
                            modifyTargetActorCommandResponse(enforcedSignal, response), enforcementExecutor)
                    .thenApply(response ->
                            new EnforcedSignalAndTargetActorResponse(enforcedSignal, response)
                    );
        } else if (enforcerResponse instanceof DistributedPubWithMessage distributedPubWithMessage) {
            return askTargetActor(distributedPubWithMessage,
                    distributedPubWithMessage.signal().getDittoHeaders().isResponseRequired(), sender
            )
                    .thenComposeAsync(response ->
                            modifyTargetActorCommandResponse(distributedPubWithMessage.signal(), response), enforcementExecutor)
                    .thenApply(response ->
                            new EnforcedSignalAndTargetActorResponse(distributedPubWithMessage.signal(), response)
                    );
        } else if (enforcerResponse instanceof DittoRuntimeException dre) {
            log.withCorrelationId(dittoHeaders)
                    .debug("Received DittoRuntimeException as response from enforcerChild: {}", dre);
            return CompletableFuture.failedFuture(dre);
        } else {
            return CompletableFuture.completedFuture(
                    new EnforcedSignalAndTargetActorResponse(null, null)
            );
        }
    }

    /**
     * Determines whether the passed {@code WithDittoHeaders} resolves to that a response should be sent or not.
     *
     * @param withDittoHeaders where to extract the DittoHeaders from.
     * @return whether a response should be sent or not.
     */
    protected boolean shouldSendResponse(final WithDittoHeaders withDittoHeaders) {
        return withDittoHeaders.getDittoHeaders().isResponseRequired();
    }

    protected CompletionStage<Object> filterTargetActorResponseViaEnforcer(
            final EnforcedSignalAndTargetActorResponse targetActorResponse) {

        if (targetActorResponse.response() instanceof CommandResponse<?> commandResponse) {
            log.withCorrelationId(commandResponse)
                    .debug("Received CommandResponse from target actor, " +
                            "telling enforcerChild to apply response filtering: {}", commandResponse);
            return askEnforcerChild(commandResponse);
        } else if (targetActorResponse.response() instanceof DittoRuntimeException dre) {
            log.withCorrelationId(targetActorResponse.enforcedSignal())
                    .debug("Received DittoRuntimeException as response from target actor: {}", dre);
            return CompletableFuture.failedFuture(dre);
        } else if (targetActorResponse.response() instanceof Status.Success success) {
            log.withCorrelationId(targetActorResponse.enforcedSignal())
                    .debug("Got success message from target actor: {}", success);
            return CompletableFuture.completedFuture(success);
        } else if (targetActorResponse.response() instanceof StatusReply<?> statusReply && statusReply.isSuccess()) {
            log.withCorrelationId(targetActorResponse.enforcedSignal())
                    .debug("Got StatusReply success from target actor: {}", statusReply);
            return CompletableFuture.completedFuture(statusReply);
        } else if (targetActorResponse.response() instanceof StatusReply<?> statusReply && statusReply.isError()) {
            log.withCorrelationId(targetActorResponse.enforcedSignal())
                    .debug("Got StatusReply error from target actor: {}", statusReply);
            return CompletableFuture.failedFuture(statusReply.getError());
        } else if (targetActorResponse.response() instanceof Done done) {
            log.withCorrelationId(targetActorResponse.enforcedSignal())
                    .debug("Got done from target actor: {}", done);
            return CompletableFuture.completedFuture(done);
        } else if (targetActorResponse.response() instanceof AskTimeoutException askTimeoutException) {
            log.withCorrelationId(targetActorResponse.enforcedSignal())
                    .warning("Encountered ask timeout from target actor: {}", askTimeoutException.getMessage());
            return CompletableFuture.completedFuture(null);
        } else if (targetActorResponse.response() instanceof Throwable throwable) {
            return CompletableFuture.failedFuture(throwable);
        } else {
            log.withCorrelationId(targetActorResponse.enforcedSignal())
                    .warning("Unexpected response from target actor: {}", targetActorResponse);
            return CompletableFuture.completedFuture(null);
        }
    }

    protected void replyUnavailableException(final Object message, final ActorRef sender) {
        log.withCorrelationId(message instanceof WithDittoHeaders withDittoHeaders ? withDittoHeaders : null)
                .warning("Received message during downtime of child actor for Entity with ID <{}>: <{}>", entityId,
                        message);
        final DittoRuntimeExceptionBuilder<?> builder = getUnavailableExceptionBuilder(entityId);
        if (message instanceof WithDittoHeaders withDittoHeaders) {
            builder.dittoHeaders(withDittoHeaders.getDittoHeaders());
        }
        sender.tell(builder.build(), getSelf());
    }

    /**
     * Handles messages received during startup - by default by "stashing" them.
     * May be overwritten in order to additionally do something with those messages.
     *
     * @param message the message received during startup.
     */
    protected void handleMessagesDuringStartup(final Object message) {
        stash();
        if (!loggedStartupMessage) {
            loggedStartupMessage = true;
            log.withCorrelationId(message instanceof WithDittoHeaders withDittoHeaders ? withDittoHeaders : null)
                    .info("Persistence actor for entity <{}> was started caused by message <{}> from sender <{}>",
                            entityId, formatMessageForLogging(message), getSender());
        }
        log.withCorrelationId(message instanceof WithDittoHeaders withDittoHeaders ? withDittoHeaders : null)
                .debug("Stashed received message during startup of supervised PersistenceActor: <{}>",
                        message.getClass().getSimpleName());
    }

    private static String formatMessageForLogging(final Object message) {
        if (message instanceof WithType withType) {
            return withType.getType();
        } else {
            return message.getClass().getSimpleName();
        }
    }

    /**
     * Control message for the supervisor actor.
     */
    public enum Control {
        /**
         * Request for graceful shutdown.
         */
        PASSIVATE,

        /**
         * Request to start child actors.
         */
        START_CHILDREN,

        /**
         * Signals initialization is done, child actors can be started.
         */
        INIT_DONE,

        /**
         * Signals that the PA (PersistenceActor) has been recovered from the database.
         */
        PA_RECOVERED,

        /**
         * Signals completion of a sudo command.
         */
        SUDO_COMMAND_DONE,

        /**
         * Signals that a deferred stop waited for the configured shutdown timeout and the actor stops anyway.
         */
        SHUTDOWN_TIMEOUT
    }

    /**
     * Signals the actor to process the next message, piped back to the supervisor once the processing of a signal is
     * done.
     *
     * @param signal the previous message, as received by the supervisor.
     * @param transformedSignal the signal after the signal transformation, or the received signal if the
     * transformation failed.
     */
    private record ProcessNextTwinMessage(Signal<?> signal, Signal<?> transformedSignal) {}

    private record EnforcedSignalAndTargetActorResponse(@Nullable Signal<?> enforcedSignal,
                                                        @Nullable Object response) {}

}
