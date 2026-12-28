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

import java.util.List;

import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.policies.api.PoliciesValidator;
import org.eclipse.ditto.policies.model.PoliciesModelFactory;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicyEntryNamespaces;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicyEntryNamespacesResponse;
import org.eclipse.ditto.policies.model.signals.events.PolicyEntryNamespacesModified;
import org.eclipse.ditto.policies.service.common.config.DefaultPolicyConfig;
import org.eclipse.ditto.policies.service.persistence.TestConstants;
import org.junit.Before;
import org.junit.Test;

import com.typesafe.config.ConfigFactory;

/**
 * Unit test for {@link ModifyPolicyEntryNamespacesStrategy}.
 */
public final class ModifyPolicyEntryNamespacesStrategyTest extends AbstractPolicyCommandStrategyTest {

    private static final Policy POLICY_WITHOUT_IMPORTS = TestConstants.Policy.POLICY.toBuilder()
            .setPolicyImports(PoliciesModelFactory.emptyPolicyImports())
            .build();

    private ModifyPolicyEntryNamespacesStrategy underTest;

    @Before
    public void setUp() {
        underTest = new ModifyPolicyEntryNamespacesStrategy(
                DefaultPolicyConfig.of(ConfigFactory.load("policy-test")));
    }

    @Test
    public void restrictingOnlyAdminEntryToNamespaceOfPolicyIsAllowed() {
        final ModifyPolicyEntryNamespaces command = ModifyPolicyEntryNamespaces.of(TestConstants.Policy.POLICY_ID,
                TestConstants.Policy.LABEL, List.of("com.example"), DittoHeaders.empty());

        assertModificationResult(underTest, POLICY_WITHOUT_IMPORTS, command,
                PolicyEntryNamespacesModified.class,
                event -> assertThat(event.getNamespaces()).containsExactly("com.example"),
                ModifyPolicyEntryNamespacesResponse.class,
                response -> {
                });
    }

    @Test
    public void restrictingOnlyAdminEntryToOtherNamespaceIsRejected() {
        final DittoHeaders dittoHeaders = DittoHeaders.empty();
        final List<String> namespaces = List.of("com.example.*");
        final ModifyPolicyEntryNamespaces command = ModifyPolicyEntryNamespaces.of(TestConstants.Policy.POLICY_ID,
                TestConstants.Policy.LABEL, namespaces, dittoHeaders);
        final PoliciesValidator validator = PoliciesValidator.newInstance(
                POLICY_WITHOUT_IMPORTS.setNamespacesFor(TestConstants.Policy.LABEL, namespaces));
        assertThat(validator.isValid()).isFalse();

        assertErrorResult(underTest, POLICY_WITHOUT_IMPORTS, command,
                AbstractPolicyCommandStrategy.policyEntryInvalid(TestConstants.Policy.POLICY_ID,
                        TestConstants.Policy.LABEL, validator.getReason().orElseThrow(), dittoHeaders));
    }
}
