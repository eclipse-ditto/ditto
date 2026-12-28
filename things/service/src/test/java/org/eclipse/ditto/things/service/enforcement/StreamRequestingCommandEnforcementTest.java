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
package org.eclipse.ditto.things.service.enforcement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.List;
import java.util.concurrent.CompletionException;

import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.auth.AuthorizationSubject;
import org.eclipse.ditto.base.model.auth.DittoAuthorizationContextType;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.signals.commands.streaming.CancelStreamingSubscription;
import org.eclipse.ditto.base.model.signals.commands.streaming.RequestFromStreamingSubscription;
import org.eclipse.ditto.base.model.signals.commands.streaming.StreamingSubscriptionCommand;
import org.eclipse.ditto.base.model.signals.commands.streaming.SubscribeForPersistedEvents;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.policies.api.Permission;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.model.PoliciesResourceType;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.Subject;
import org.eclipse.ditto.policies.model.SubjectId;
import org.eclipse.ditto.policies.model.SubjectIssuer;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingNotAccessibleException;
import org.junit.Test;

/**
 * Tests {@link StreamRequestingCommandEnforcement}.
 */
public final class StreamRequestingCommandEnforcementTest {

    private static final ThingId THING_ID = ThingId.of("org.eclipse.ditto", "device");
    private static final SubjectId READER = SubjectId.newInstance(SubjectIssuer.GOOGLE, "reader");
    private static final JsonPointer PUBLIC_ATTRIBUTE = JsonPointer.of("/attributes/public");

    private final StreamRequestingCommandEnforcement underTest = new StreamRequestingCommandEnforcement(false);

    @Test
    public void streamingIsAllowedWithReadOnWholeThing() {
        final PolicyEnforcer policyEnforcer = enforcerFor(Policy.newBuilder(PolicyId.of(THING_ID))
                .forLabel("READER")
                .setSubject(Subject.newInstance(READER))
                .setGrantedPermissions(PoliciesResourceType.thingResource("/"), Permission.READ)
                .build());

        for (final StreamingSubscriptionCommand<?> command : commandsFor(JsonPointer.empty())) {
            assertThat(authorize(command, policyEnforcer)).isNotNull();
        }
        for (final StreamingSubscriptionCommand<?> command : commandsFor(PUBLIC_ATTRIBUTE)) {
            assertThat(authorize(command, policyEnforcer)).isNotNull();
        }
    }

    @Test
    public void streamingIsRejectedWithReadOnRequestedPathOnly() {
        final PolicyEnforcer policyEnforcer = enforcerFor(Policy.newBuilder(PolicyId.of(THING_ID))
                .forLabel("READER")
                .setSubject(Subject.newInstance(READER))
                .setGrantedPermissions(PoliciesResourceType.thingResource(PUBLIC_ATTRIBUTE), Permission.READ)
                .build());

        for (final StreamingSubscriptionCommand<?> command : commandsFor(PUBLIC_ATTRIBUTE)) {
            assertRejected(command, policyEnforcer);
        }
    }

    @Test
    public void streamingIsRejectedWithRevokedReadBelowRequestedPath() {
        final PolicyEnforcer policyEnforcer = enforcerFor(Policy.newBuilder(PolicyId.of(THING_ID))
                .forLabel("READER")
                .setSubject(Subject.newInstance(READER))
                .setGrantedPermissions(PoliciesResourceType.thingResource("/"), Permission.READ)
                .setRevokedPermissions(PoliciesResourceType.thingResource("/attributes/secret"), Permission.READ)
                .build());

        for (final StreamingSubscriptionCommand<?> command : commandsFor(PUBLIC_ATTRIBUTE)) {
            assertRejected(command, policyEnforcer);
        }
        for (final StreamingSubscriptionCommand<?> command : commandsFor(JsonPointer.empty())) {
            assertRejected(command, policyEnforcer);
        }
    }

    @Test
    public void streamingIsRejectedWithoutAnyPermission() {
        final PolicyEnforcer policyEnforcer = enforcerFor(Policy.newBuilder(PolicyId.of(THING_ID))
                .forLabel("OTHER")
                .setSubject(Subject.newInstance(SubjectId.newInstance(SubjectIssuer.GOOGLE, "other")))
                .setGrantedPermissions(PoliciesResourceType.thingResource("/"), Permission.READ)
                .build());

        for (final StreamingSubscriptionCommand<?> command : commandsFor(JsonPointer.empty())) {
            assertRejected(command, policyEnforcer);
        }
    }

    private StreamingSubscriptionCommand<?> authorize(final StreamingSubscriptionCommand<?> command,
            final PolicyEnforcer policyEnforcer) {
        return underTest.authorizeSignal(command, policyEnforcer).toCompletableFuture().join();
    }

    private void assertRejected(final StreamingSubscriptionCommand<?> command, final PolicyEnforcer policyEnforcer) {
        assertThatExceptionOfType(CompletionException.class)
                .as(command.getType() + " for path " + command.getResourcePath())
                .isThrownBy(() -> authorize(command, policyEnforcer))
                .withCauseInstanceOf(ThingNotAccessibleException.class);
    }

    private static PolicyEnforcer enforcerFor(final Policy policy) {
        return PolicyEnforcer.of(policy);
    }

    private static List<StreamingSubscriptionCommand<?>> commandsFor(final JsonPointer resourcePath) {
        final DittoHeaders dittoHeaders = DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationContext.newInstance(DittoAuthorizationContextType.UNSPECIFIED,
                        AuthorizationSubject.newInstance(READER)))
                .build();
        return List.of(
                SubscribeForPersistedEvents.of(THING_ID, resourcePath, 0L, Long.MAX_VALUE, null, dittoHeaders),
                RequestFromStreamingSubscription.of(THING_ID, resourcePath, "sub-1", 1L, dittoHeaders),
                CancelStreamingSubscription.of(THING_ID, resourcePath, "sub-1", dittoHeaders));
    }

}
