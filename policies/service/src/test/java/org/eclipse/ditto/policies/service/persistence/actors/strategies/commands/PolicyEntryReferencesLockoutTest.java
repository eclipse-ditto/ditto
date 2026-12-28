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
package org.eclipse.ditto.policies.service.persistence.actors.strategies.commands;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.Set;

import javax.annotation.Nullable;

import org.eclipse.ditto.base.model.exceptions.DittoRuntimeException;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.signals.commands.Command;
import org.eclipse.ditto.internal.utils.persistentactors.commands.CommandStrategy;
import org.eclipse.ditto.internal.utils.persistentactors.results.ResultVisitor;
import org.eclipse.ditto.policies.model.AllowedAddition;
import org.eclipse.ditto.policies.model.EffectedPermissions;
import org.eclipse.ditto.policies.model.EntryReference;
import org.eclipse.ditto.policies.model.ImportableType;
import org.eclipse.ditto.policies.model.Label;
import org.eclipse.ditto.policies.model.Permissions;
import org.eclipse.ditto.policies.model.PoliciesModelFactory;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyEntry;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.Resource;
import org.eclipse.ditto.policies.model.ResourceKey;
import org.eclipse.ditto.policies.model.Subject;
import org.eclipse.ditto.policies.model.SubjectType;
import org.eclipse.ditto.policies.model.signals.commands.exceptions.PolicyEntryModificationInvalidException;
import org.eclipse.ditto.policies.model.signals.commands.modify.DeletePolicyEntryAllowedAdditions;
import org.eclipse.ditto.policies.model.signals.commands.modify.DeletePolicyEntryReferences;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicyEntryAllowedAdditions;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicyEntryReferences;
import org.eclipse.ditto.policies.service.common.config.DefaultPolicyConfig;
import org.eclipse.ditto.policies.service.common.config.PolicyConfig;
import org.eclipse.ditto.policies.service.persistence.TestConstants;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com.typesafe.config.ConfigFactory;

/**
 * Tests that modifying the references or allowed additions of policy entries cannot remove the last subject with
 * WRITE on {@code policy:/} through the namespaces the resolved entries take on.
 */
public final class PolicyEntryReferencesLockoutTest extends AbstractPolicyCommandStrategyTest {

    private static final PolicyConfig POLICY_CONFIG = DefaultPolicyConfig.of(ConfigFactory.load("policy-test"));
    private static final PolicyId POLICY_ID = TestConstants.Policy.POLICY_ID;
    private static final Label ADMIN = Label.of("ADMIN");
    private static final Label TEMPLATE = Label.of("TEMPLATE");
    private static final String OTHER_NAMESPACE = "org.example";

    @Test
    public void referencingEntryForOtherNamespaceFromOnlyAdminEntryIsRejected() {
        final Policy policy = policy(admin(null, List.of()), template(List.of(OTHER_NAMESPACE), null));

        assertRejected(new ModifyPolicyEntryReferencesStrategy(POLICY_CONFIG), policy,
                ModifyPolicyEntryReferences.of(POLICY_ID, ADMIN, List.of(localReference()), DittoHeaders.empty()));
    }

    @Test
    public void referencingEntryForNamespaceOfPolicyFromOnlyAdminEntryIsAllowed() {
        final Policy policy = policy(admin(null, List.of()), template(List.of(POLICY_ID.getNamespace()), null));

        assertAccepted(new ModifyPolicyEntryReferencesStrategy(POLICY_CONFIG), policy,
                ModifyPolicyEntryReferences.of(POLICY_ID, ADMIN, List.of(localReference()), DittoHeaders.empty()));
    }

    @Test
    public void deletingReferencesWhichStripOwnNamespacesOfOnlyAdminEntryIsRejected() {
        final Policy policy = policy(admin(List.of(OTHER_NAMESPACE), List.of(localReference())),
                template(null, Set.of(AllowedAddition.SUBJECTS, AllowedAddition.RESOURCES)));

        assertRejected(new DeletePolicyEntryReferencesStrategy(POLICY_CONFIG), policy,
                DeletePolicyEntryReferences.of(POLICY_ID, ADMIN, DittoHeaders.empty()));
    }

    @Test
    public void allowingNamespacesAdditionsOfOnlyAdminEntryForOtherNamespaceIsRejected() {
        final Policy policy = policy(admin(List.of(OTHER_NAMESPACE), List.of(localReference())),
                template(null, Set.of(AllowedAddition.SUBJECTS, AllowedAddition.RESOURCES)));

        assertRejected(new ModifyPolicyEntryAllowedAdditionsStrategy(POLICY_CONFIG), policy,
                ModifyPolicyEntryAllowedAdditions.of(POLICY_ID, TEMPLATE,
                        Set.of(AllowedAddition.SUBJECTS, AllowedAddition.RESOURCES, AllowedAddition.NAMESPACES),
                        DittoHeaders.empty()));
    }

    @Test
    public void allowedAdditionsWhichStillStripOwnNamespacesOfOnlyAdminEntryAreAllowed() {
        final Policy policy = policy(admin(List.of(OTHER_NAMESPACE), List.of(localReference())),
                template(null, Set.of(AllowedAddition.RESOURCES)));

        assertAccepted(new ModifyPolicyEntryAllowedAdditionsStrategy(POLICY_CONFIG), policy,
                ModifyPolicyEntryAllowedAdditions.of(POLICY_ID, TEMPLATE,
                        Set.of(AllowedAddition.SUBJECTS, AllowedAddition.RESOURCES), DittoHeaders.empty()));
    }

    @Test
    public void deletingAllowedAdditionsWhichStripOwnNamespacesOfOnlyAdminEntryIsRejected() {
        final Policy policy = policy(admin(List.of(OTHER_NAMESPACE), List.of(localReference())),
                template(null, Set.of(AllowedAddition.SUBJECTS, AllowedAddition.RESOURCES)));

        assertRejected(new DeletePolicyEntryAllowedAdditionsStrategy(POLICY_CONFIG), policy,
                DeletePolicyEntryAllowedAdditions.of(POLICY_ID, TEMPLATE, DittoHeaders.empty()));
    }

    private static Policy policy(final PolicyEntry admin, final PolicyEntry template) {
        return PoliciesModelFactory.newPolicyBuilder(POLICY_ID).set(admin).set(template).build();
    }

    private static PolicyEntry admin(@Nullable final List<String> namespaces,
            final List<EntryReference> references) {

        return PoliciesModelFactory.newPolicyEntry(ADMIN,
                List.of(Subject.newInstance(TestConstants.Policy.SUPPORT_SUBJECT_ID, SubjectType.GENERATED)),
                List.of(resource("policy", "READ", "WRITE")),
                namespaces, ImportableType.IMPLICIT, null, references.isEmpty() ? null : references);
    }

    private static PolicyEntry template(@Nullable final List<String> namespaces,
            @Nullable final Set<AllowedAddition> allowedAdditions) {

        return PoliciesModelFactory.newPolicyEntry(TEMPLATE,
                List.of(Subject.newInstance("integration:template", SubjectType.GENERATED)),
                List.of(resource("thing", "READ")),
                namespaces, ImportableType.IMPLICIT, allowedAdditions);
    }

    private static EntryReference localReference() {
        return PoliciesModelFactory.newLocalEntryReference(TEMPLATE);
    }

    private static Resource resource(final String type, final String... permissions) {
        return Resource.newInstance(ResourceKey.newInstance(type, "/"),
                EffectedPermissions.newInstance(Permissions.newInstance(permissions[0],
                        List.of(permissions).subList(1, permissions.length).toArray(String[]::new)),
                        Permissions.none()));
    }

    private static <C extends Command<?>> void assertRejected(final CommandStrategy<C, Policy, PolicyId, ?> underTest,
            final Policy policy, final C command) {

        final Dummy<?> mock = Dummy.mock();
        applyStrategy(underTest, getDefaultContext(), policy, command).accept((ResultVisitor) mock, null);
        final ArgumentCaptor<DittoRuntimeException> error = ArgumentCaptor.forClass(DittoRuntimeException.class);
        verify(mock).onError(error.capture(), eq(command));
        assertThat(error.getValue()).isInstanceOf(PolicyEntryModificationInvalidException.class);
    }

    private static <C extends Command<?>> void assertAccepted(final CommandStrategy<C, Policy, PolicyId, ?> underTest,
            final Policy policy, final C command) {

        final Dummy<?> mock = Dummy.mock();
        applyStrategy(underTest, getDefaultContext(), policy, command).accept((ResultVisitor) mock, null);
        verify(mock).onMutation(any(), any(), any(), anyBoolean(), eq(false), eq(null));
    }

}
