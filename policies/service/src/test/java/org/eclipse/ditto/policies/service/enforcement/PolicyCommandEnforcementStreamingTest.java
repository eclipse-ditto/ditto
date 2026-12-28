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
package org.eclipse.ditto.policies.service.enforcement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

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
import org.eclipse.ditto.policies.enforcement.config.NamespacePoliciesConfig;
import org.eclipse.ditto.policies.model.PoliciesResourceType;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.Subject;
import org.eclipse.ditto.policies.model.SubjectId;
import org.eclipse.ditto.policies.model.SubjectIssuer;
import org.eclipse.ditto.policies.model.signals.commands.exceptions.PolicyNotAccessibleException;
import org.junit.Test;
import org.mockito.Mockito;

/**
 * Tests the authorization of {@link StreamingSubscriptionCommand}s by {@link PolicyCommandEnforcement}.
 */
public final class PolicyCommandEnforcementStreamingTest {

    private static final PolicyId POLICY_ID = PolicyId.of("org.eclipse.ditto", "template");
    private static final SubjectId READER = SubjectId.newInstance(SubjectIssuer.GOOGLE, "reader");
    private static final JsonPointer PUBLIC_ENTRY = JsonPointer.of("/entries/PUBLIC");

    private final PolicyCommandEnforcement underTest =
            new PolicyCommandEnforcement(id -> CompletableFuture.completedFuture(Optional.empty()),
                    emptyNamespacePoliciesConfig());

    @Test
    public void streamingIsAllowedWithReadOnWholePolicy() {
        final PolicyEnforcer policyEnforcer = PolicyEnforcer.of(Policy.newBuilder(POLICY_ID)
                .forLabel("READER")
                .setSubject(Subject.newInstance(READER))
                .setGrantedPermissions(PoliciesResourceType.policyResource("/"), Permission.READ)
                .build());

        for (final StreamingSubscriptionCommand<?> command : commandsFor(JsonPointer.empty())) {
            assertThat(authorize(command, policyEnforcer)).isSameAs(command);
        }
        for (final StreamingSubscriptionCommand<?> command : commandsFor(PUBLIC_ENTRY)) {
            assertThat(authorize(command, policyEnforcer)).isSameAs(command);
        }
    }

    @Test
    public void streamingIsRejectedWithReadOnRequestedPathOnly() {
        final PolicyEnforcer policyEnforcer = PolicyEnforcer.of(Policy.newBuilder(POLICY_ID)
                .forLabel("READER")
                .setSubject(Subject.newInstance(READER))
                .setGrantedPermissions(PoliciesResourceType.policyResource(PUBLIC_ENTRY), Permission.READ)
                .build());

        for (final StreamingSubscriptionCommand<?> command : commandsFor(PUBLIC_ENTRY)) {
            assertRejected(command, policyEnforcer);
        }
        for (final StreamingSubscriptionCommand<?> command : commandsFor(JsonPointer.empty())) {
            assertRejected(command, policyEnforcer);
        }
    }

    @Test
    public void streamingIsRejectedWithRevokedReadOnAnEntry() {
        final PolicyEnforcer policyEnforcer = PolicyEnforcer.of(Policy.newBuilder(POLICY_ID)
                .forLabel("READER")
                .setSubject(Subject.newInstance(READER))
                .setGrantedPermissions(PoliciesResourceType.policyResource("/"), Permission.READ)
                .setRevokedPermissions(PoliciesResourceType.policyResource("/entries/SECRET"), Permission.READ)
                .build());

        for (final StreamingSubscriptionCommand<?> command : commandsFor(PUBLIC_ENTRY)) {
            assertRejected(command, policyEnforcer);
        }
    }

    @Test
    public void streamingIsRejectedWithReadOnlyForOtherNamespace() {
        final PolicyEnforcer policyEnforcer = PolicyEnforcer.of(Policy.newBuilder(POLICY_ID)
                .forLabel("READER")
                .setSubject(Subject.newInstance(READER))
                .setGrantedPermissions(PoliciesResourceType.policyResource("/"), Permission.READ)
                .setNamespacesFor("READER", List.of("org.other"))
                .build());

        for (final StreamingSubscriptionCommand<?> command : commandsFor(JsonPointer.empty())) {
            assertRejected(command, policyEnforcer);
        }
    }

    private StreamingSubscriptionCommand<?> authorize(final StreamingSubscriptionCommand<?> command,
            final PolicyEnforcer policyEnforcer) {
        return (StreamingSubscriptionCommand<?>) underTest.authorizeSignal(command, policyEnforcer)
                .toCompletableFuture()
                .join();
    }

    private void assertRejected(final StreamingSubscriptionCommand<?> command, final PolicyEnforcer policyEnforcer) {
        assertThatExceptionOfType(PolicyNotAccessibleException.class)
                .as(command.getType() + " for path " + command.getResourcePath())
                .isThrownBy(() -> authorize(command, policyEnforcer));
    }

    private static List<StreamingSubscriptionCommand<?>> commandsFor(final JsonPointer resourcePath) {
        final DittoHeaders dittoHeaders = DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationContext.newInstance(DittoAuthorizationContextType.UNSPECIFIED,
                        AuthorizationSubject.newInstance(READER)))
                .build();
        return List.of(
                SubscribeForPersistedEvents.of(POLICY_ID, resourcePath, 0L, Long.MAX_VALUE, null, dittoHeaders),
                RequestFromStreamingSubscription.of(POLICY_ID, resourcePath, "sub-1", 1L, dittoHeaders),
                CancelStreamingSubscription.of(POLICY_ID, resourcePath, "sub-1", dittoHeaders));
    }

    private static NamespacePoliciesConfig emptyNamespacePoliciesConfig() {
        final NamespacePoliciesConfig config = Mockito.mock(NamespacePoliciesConfig.class);
        when(config.isEmpty()).thenReturn(true);
        when(config.getNamespacePolicies()).thenReturn(Collections.emptyMap());
        when(config.getRootPoliciesForNamespace(Mockito.anyString())).thenReturn(Collections.emptyList());
        when(config.getAllNamespaceRootPolicyIds()).thenReturn(Collections.emptySet());
        when(config.getNamespacesForRootPolicy(Mockito.any())).thenReturn(Collections.emptySet());
        return config;
    }

}
