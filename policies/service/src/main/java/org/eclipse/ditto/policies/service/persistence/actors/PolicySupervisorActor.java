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
package org.eclipse.ditto.policies.service.persistence.actors;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Predicate;

import javax.annotation.Nullable;

import org.apache.pekko.actor.ActorKilledException;
import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.Props;
import org.eclipse.ditto.base.model.exceptions.DittoRuntimeExceptionBuilder;
import org.eclipse.ditto.base.model.signals.commands.streaming.SubscribeForPersistedEvents;
import org.eclipse.ditto.base.model.signals.events.Event;
import org.eclipse.ditto.base.service.actors.ShutdownBehaviour;
import org.eclipse.ditto.internal.utils.cache.entry.Entry;
import org.eclipse.ditto.internal.utils.namespaces.BlockedNamespaces;
import org.eclipse.ditto.internal.utils.persistence.mongo.streaming.MongoReadJournal;
import org.eclipse.ditto.internal.utils.persistentactors.AbstractPersistenceSupervisor;
import org.eclipse.ditto.internal.utils.pubsub.DistributedPub;
import org.eclipse.ditto.policies.enforcement.PolicyCacheLoader;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcerProvider;
import org.eclipse.ditto.policies.enforcement.config.NamespacePoliciesConfig;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.signals.announcements.PolicyAnnouncement;
import org.eclipse.ditto.policies.model.signals.commands.PolicyCommand;
import org.eclipse.ditto.policies.model.signals.commands.exceptions.PolicyUnavailableException;
import org.eclipse.ditto.policies.service.common.config.PoliciesConfig;
import org.eclipse.ditto.policies.service.common.config.PolicyAnnouncementConfig;
import org.eclipse.ditto.policies.service.enforcement.PolicyCommandEnforcement;
import org.eclipse.ditto.policies.service.persistence.actors.announcements.PolicyAnnouncementManager;

/**
 * Supervisor for {@link org.eclipse.ditto.policies.service.persistence.actors.PolicyPersistenceActor} which means
 * it will create, start and watch it as child actor.
 * <p>
 * If the child terminates, it will wait for the calculated exponential back-off time and restart it afterwards.
 * Between the termination of the child and the restart, this actor answers to all requests with a
 * {@link PolicyUnavailableException} as fail fast strategy.
 */
public final class PolicySupervisorActor extends AbstractPersistenceSupervisor<PolicyId, PolicyCommand<?>> {

    private final ActorRef pubSubMediator;
    private final ActorRef announcementManager;
    private final PoliciesConfig policiesConfig;
    private final PolicyEnforcerProvider policyEnforcerProvider;
    private final NamespacePoliciesConfig namespacePoliciesConfig;

    @SuppressWarnings("unused")
    private PolicySupervisorActor(final ActorRef pubSubMediator,
            final PoliciesConfig policiesConfig,
            final DistributedPub<PolicyAnnouncement<?>> policyAnnouncementPub,
            @Nullable final BlockedNamespaces blockedNamespaces,
            final PolicyEnforcerProvider policyEnforcerProvider,
            final MongoReadJournal mongoReadJournal,
            final NamespacePoliciesConfig namespacePoliciesConfig) {

        super(blockedNamespaces, mongoReadJournal, policiesConfig.getPolicyConfig().getSupervisorConfig());
        this.policyEnforcerProvider = policyEnforcerProvider;
        this.pubSubMediator = pubSubMediator;
        this.policiesConfig = policiesConfig;
        this.namespacePoliciesConfig = namespacePoliciesConfig;

        final var props = getAnnouncementManagerProps(policyAnnouncementPub,
                policiesConfig.getPolicyConfig().getPolicyAnnouncementConfig());
        if (props != null) {
            announcementManager = getContext().actorOf(props, "am");
        } else {
            announcementManager = getContext().getSystem().deadLetters();
        }
    }

    /**
     * Props for creating a {@code PolicySupervisorActor}.
     * <p>
     * Exceptions in the child are handled with a supervision strategy that restarts the child on {@link
     * NullPointerException}'s, stops it for {@link ActorKilledException}'s and escalates all others.
     * </p>
     *
     * @param pubSubMediator the PubSub mediator actor.
     * @param policiesConfig the static Policies service config.
     * @param policyAnnouncementPub publisher interface of policy announcements.
     * @param blockedNamespaces the blocked namespaces functionality to retrieve/subscribe for blocked namespaces.
     * @param policyEnforcerProvider used to load the policy enforcer to authorize commands.
     * @param mongoReadJournal the ReadJournal used for gaining access to historical values of the policy.
     * @param namespacePoliciesConfig the pre-parsed namespace policies configuration shared for the actor system.
     * @return the {@link Props} to create this actor.
     */
    public static Props props(final ActorRef pubSubMediator,
            final PoliciesConfig policiesConfig,
            final DistributedPub<PolicyAnnouncement<?>> policyAnnouncementPub,
            @Nullable final BlockedNamespaces blockedNamespaces,
            final PolicyEnforcerProvider policyEnforcerProvider,
            final MongoReadJournal mongoReadJournal,
            final NamespacePoliciesConfig namespacePoliciesConfig) {

        return Props.create(PolicySupervisorActor.class, pubSubMediator, policiesConfig,
                policyAnnouncementPub, blockedNamespaces, policyEnforcerProvider, mongoReadJournal,
                namespacePoliciesConfig);
    }

    @Override
    protected PolicyId getEntityId() throws Exception {
        return PolicyId.of(URLDecoder.decode(getSelf().path().name(), StandardCharsets.UTF_8));
    }

    @Override
    protected Props getPersistenceActorProps(final PolicyId entityId) {
        return PolicyPersistenceActor.props(entityId, mongoReadJournal, pubSubMediator, announcementManager,
                policiesConfig.getPolicyConfig());
    }

    @Override
    protected Props getPersistenceEnforcerProps(final PolicyId entityId) {
        final PolicyCacheLoader cacheLoader = PolicyCacheLoader.getSingletonInstance(getContext().getSystem());
        final Function<PolicyId, CompletionStage<Optional<Policy>>> policyResolver =
                policyId -> cacheLoader.asyncLoad(policyId, getContext().getSystem().dispatcher())
                        .thenApply(Entry::get);
        return PolicyEnforcerActor.props(entityId,
                new PolicyCommandEnforcement(policyResolver, namespacePoliciesConfig),
                policyEnforcerProvider,
                policiesConfig.getPolicyConfig().getSupervisorConfig().getLocalAskTimeoutConfig(),
                namespacePoliciesConfig
        );
    }

    @Override
    protected ShutdownBehaviour getShutdownBehaviour(final PolicyId entityId) {
        return ShutdownBehaviour.fromId(entityId, pubSubMediator, getSelf());
    }

    @Override
    protected Predicate<Event<?>> createPersistedEventFilter(final SubscribeForPersistedEvents subscribe) {
        return event -> true;
    }

    @Override
    protected DittoRuntimeExceptionBuilder<?> getUnavailableExceptionBuilder(@Nullable final PolicyId entityId) {
        final PolicyId policyId = entityId != null ? entityId : PolicyId.of("UNKNOWN:ID");

        return PolicyUnavailableException.newBuilder(policyId);
    }

    @Nullable
    private Props getAnnouncementManagerProps(final DistributedPub<PolicyAnnouncement<?>> pub,
            final PolicyAnnouncementConfig policyAnnouncementConfig) {
        try {
            final PolicyId policyId = getEntityId();
            return PolicyAnnouncementManager.props(policyId, pub, getSelf(), policyAnnouncementConfig);
        } catch (final Exception e) {
            log.error(e, "Failed to determine entity ID; becoming corrupted.");
            becomeCorrupted();

            return null;
        }
    }

}
