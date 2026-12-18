/*
 * Copyright (c) 2022 Contributors to the Eclipse Foundation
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
package org.eclipse.ditto.policies.enforcement.pre;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.eclipse.ditto.policies.enforcement.pre.PolicyImportsPreEnforcerTest.Policies.IMPORTED;
import static org.eclipse.ditto.policies.enforcement.pre.PolicyImportsPreEnforcerTest.Policies.IMPORTED_POLICY_ID;
import static org.eclipse.ditto.policies.enforcement.pre.PolicyImportsPreEnforcerTest.Policies.IMPORTING;
import static org.eclipse.ditto.policies.enforcement.pre.PolicyImportsPreEnforcerTest.Policies.IMPORTING_POLICY_ID;
import static org.eclipse.ditto.policies.enforcement.pre.PolicyImportsPreEnforcerTest.Policies.IMPORT_NOT_FOUND;
import static org.eclipse.ditto.policies.enforcement.pre.PolicyImportsPreEnforcerTest.Policies.IMPORT_NOT_FOUND_POLICY_ID;
import static org.eclipse.ditto.policies.enforcement.pre.PolicyImportsPreEnforcerTest.Policies.KNOWN_IDS;
import static org.eclipse.ditto.policies.enforcement.pre.PolicyImportsPreEnforcerTest.PolicyModifyCommandsProvider.Outcome.ERROR;
import static org.eclipse.ditto.policies.enforcement.pre.PolicyImportsPreEnforcerTest.PolicyModifyCommandsProvider.Outcome.SUCCESS;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.when;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.auth.AuthorizationModelFactory;
import org.eclipse.ditto.base.model.auth.AuthorizationSubject;
import org.eclipse.ditto.base.model.auth.DittoAuthorizationContextType;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.signals.Signal;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcerProvider;
import org.eclipse.ditto.policies.model.EffectedImports;
import org.eclipse.ditto.policies.model.ImportedLabels;
import org.eclipse.ditto.policies.model.Label;
import org.eclipse.ditto.policies.model.PoliciesModelFactory;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.PolicyImport;
import org.eclipse.ditto.policies.model.PolicyImportInvalidException;
import org.eclipse.ditto.policies.model.PolicyImports;
import org.eclipse.ditto.policies.model.signals.commands.exceptions.PolicyNotAccessibleException;
import org.eclipse.ditto.policies.model.EntryReference;
import org.eclipse.ditto.policies.model.signals.commands.modify.CreatePolicy;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicy;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicyEntryReferences;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicyImport;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicyImportEntries;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicyImports;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifySubject;
import org.eclipse.ditto.policies.model.signals.commands.modify.PolicyModifyCommand;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.ArgumentsProvider;
import org.junit.jupiter.params.provider.ArgumentsSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

/**
 * Tests {@link org.eclipse.ditto.policies.enforcement.pre.PolicyImportsPreEnforcer}.
 */
class PolicyImportsPreEnforcerTest {

    private static final AuthorizationContext AUTH_CONTEXT_SUBJECT_FORBIDDEN = AuthorizationModelFactory.newAuthContext(
            JsonObject.of("""
                        {
                            "type" : "unspecified",
                            "subjects" : ["ditto:subject2"]
                        }
                    """));
    private static final PolicyId OTHER_NAMESPACE_IMPORTED_POLICY_ID = PolicyId.of("org.other", "imported");
    private PolicyImportsPreEnforcer policyImportsPreEnforcer;

    @BeforeEach
    void setUp() {
        PolicyEnforcerProvider policyEnforcerProvider = Mockito.mock(PolicyEnforcerProvider.class);

        when(policyEnforcerProvider.getPolicyEnforcer(IMPORTED_POLICY_ID))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(IMPORTED))));
        when(policyEnforcerProvider.getPolicyEnforcer(IMPORTING_POLICY_ID))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(IMPORTING))));
        when(policyEnforcerProvider.getPolicyEnforcer(IMPORT_NOT_FOUND_POLICY_ID))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(IMPORT_NOT_FOUND))));
        when(policyEnforcerProvider.getPolicyEnforcer(Policies.IMPORTED_WITH_ADDITIONS_POLICY_ID))
                .thenReturn(CompletableFuture.completedFuture(
                        Optional.of(PolicyEnforcer.of(Policies.IMPORTED_WITH_ADDITIONS))));
        when(policyEnforcerProvider.getPolicyEnforcer(argThat(id -> !KNOWN_IDS.contains(id))))
                .thenReturn(CompletableFuture.completedFuture(Optional.empty()));

        policyImportsPreEnforcer = new PolicyImportsPreEnforcer(policyEnforcerProvider);
    }

    @ParameterizedTest
    @ArgumentsSource(PolicyModifyCommandsProvider.class)
    void testSubjectAllowedToReadImportedPolicy(final PolicyModifyCommandsProvider.Outcome outcome,
            final PolicyModifyCommand<?> command) {
        final CompletableFuture<Signal<?>> applyFuture = policyImportsPreEnforcer.apply(command).toCompletableFuture();
        switch (outcome) {
            case SUCCESS -> {
                final Signal<?> signal = applyFuture.join();
                assertThat(signal).isSameAs(command);
            }
            case ERROR -> {
                assertThatExceptionOfType(CompletionException.class)
                        .isThrownBy(applyFuture::join)
                        .withCauseInstanceOf(PolicyNotAccessibleException.class)
                        .withMessageContaining(IMPORTED_POLICY_ID.toString());
            }
        }
    }

    @Test
    void testEnforcerOfImportedPolicyNotFound() {
        final DittoHeaders dittoHeaders =
                DittoHeaders.newBuilder().authorizationContext(AUTH_CONTEXT_SUBJECT_FORBIDDEN).build();

        final ModifyPolicy modifyPolicy = ModifyPolicy.of(IMPORT_NOT_FOUND_POLICY_ID, IMPORT_NOT_FOUND, dittoHeaders);

        final CompletableFuture<Signal<?>> signalFuture =
                policyImportsPreEnforcer.apply(modifyPolicy).toCompletableFuture();

        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(signalFuture::join)
                .withCauseInstanceOf(PolicyNotAccessibleException.class);
    }

    @Test
    void testRegularModifySubjectPassesThroughUnchanged() {
        // ModifySubject targeting a regular entry (not referencing an imported entry) should pass through
        final DittoHeaders dittoHeaders = DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationModelFactory.newAuthContext(
                        DittoAuthorizationContextType.UNSPECIFIED,
                        java.util.Collections.singletonList(
                                AuthorizationSubject.newInstance("ditto:admin"))))
                .build();

        final var subject = PoliciesModelFactory.newSubject(
                PoliciesModelFactory.newSubjectId("ditto:newuser"),
                PoliciesModelFactory.newSubjectType("test"));

        final var command = ModifySubject.of(
                Policies.IMPORTING_POLICY_ID,
                Label.of("DEFAULT"),
                subject,
                dittoHeaders);

        final CompletableFuture<Signal<?>> applyFuture =
                policyImportsPreEnforcer.apply(command).toCompletableFuture();

        final Signal<?> signal = applyFuture.join();
        assertThat(signal).isSameAs(command);
    }

    @Test
    void testModifyPolicyEntryReferencesWithImportRefValidatesAccess() {
        // Subject "ditto:implicit" has READ on the IMPLICIT entry of the imported policy
        final DittoHeaders dittoHeaders = DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationModelFactory.newAuthContext(
                        DittoAuthorizationContextType.UNSPECIFIED,
                        java.util.Collections.singletonList(
                                AuthorizationSubject.newInstance("ditto:implicit"))))
                .build();

        final List<EntryReference> references = List.of(
                PoliciesModelFactory.newEntryReference(IMPORTED_POLICY_ID, Label.of("IMPLICIT"))
        );

        final ModifyPolicyEntryReferences command = ModifyPolicyEntryReferences.of(
                IMPORTING_POLICY_ID, Label.of("DEFAULT"), references, dittoHeaders);

        final CompletableFuture<Signal<?>> applyFuture =
                policyImportsPreEnforcer.apply(command).toCompletableFuture();

        final Signal<?> signal = applyFuture.join();
        assertThat(signal).isSameAs(command);
    }

    @Test
    void testModifyPolicyEntryReferencesWithImportRefRejectsNoAccess() {
        // Subject "ditto:subject2" does NOT have READ on the IMPLICIT entry of the imported policy
        final DittoHeaders dittoHeaders = DittoHeaders.newBuilder()
                .authorizationContext(AUTH_CONTEXT_SUBJECT_FORBIDDEN)
                .build();

        final List<EntryReference> references = List.of(
                PoliciesModelFactory.newEntryReference(IMPORTED_POLICY_ID, Label.of("IMPLICIT"))
        );

        final ModifyPolicyEntryReferences command = ModifyPolicyEntryReferences.of(
                IMPORTING_POLICY_ID, Label.of("DEFAULT"), references, dittoHeaders);

        final CompletableFuture<Signal<?>> applyFuture =
                policyImportsPreEnforcer.apply(command).toCompletableFuture();

        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(applyFuture::join)
                .withCauseInstanceOf(PolicyNotAccessibleException.class)
                .withMessageContaining(IMPORTED_POLICY_ID.toString());
    }

    @Test
    void testModifyPolicyEntryReferencesWithOnlyLocalRefPassesThrough() {
        // A command with only local references should pass through without any import validation
        final DittoHeaders dittoHeaders = DittoHeaders.newBuilder()
                .authorizationContext(AUTH_CONTEXT_SUBJECT_FORBIDDEN)
                .build();

        final List<EntryReference> references = List.of(
                PoliciesModelFactory.newLocalEntryReference(Label.of("DEFAULT"))
        );

        final ModifyPolicyEntryReferences command = ModifyPolicyEntryReferences.of(
                IMPORTING_POLICY_ID, Label.of("DEFAULT"), references, dittoHeaders);

        final CompletableFuture<Signal<?>> applyFuture =
                policyImportsPreEnforcer.apply(command).toCompletableFuture();

        // Even with a forbidden subject, local-only refs pass through
        final Signal<?> signal = applyFuture.join();
        assertThat(signal).isSameAs(command);
    }

    @Test
    void importIsRejectedWhenReadOnImportedEntryIsOnlyForOtherNamespace() {
        final PolicyImportsPreEnforcer preEnforcer = preEnforcerFor(importedPolicyWithImplicitEntryFor("test"));
        final ModifyPolicyImport command = ModifyPolicyImport.of(IMPORTING_POLICY_ID,
                PolicyImport.newInstance(OTHER_NAMESPACE_IMPORTED_POLICY_ID, null), implicitSubjectHeaders());

        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(() -> preEnforcer.apply(command).toCompletableFuture().join())
                .withCauseInstanceOf(PolicyNotAccessibleException.class);
    }

    @Test
    void importIsAllowedWhenReadOnImportedEntryIsForNamespaceOfImportedPolicy() {
        final PolicyImportsPreEnforcer preEnforcer =
                preEnforcerFor(importedPolicyWithImplicitEntryFor(OTHER_NAMESPACE_IMPORTED_POLICY_ID.getNamespace()));
        final ModifyPolicyImport command = ModifyPolicyImport.of(IMPORTING_POLICY_ID,
                PolicyImport.newInstance(OTHER_NAMESPACE_IMPORTED_POLICY_ID, null), implicitSubjectHeaders());

        assertThat(preEnforcer.apply(command).toCompletableFuture().join()).isSameAs(command);
    }

    @Test
    void importReferenceIsRejectedWhenReadOnReferencedEntryIsOnlyForOtherNamespace() {
        final PolicyImportsPreEnforcer preEnforcer = preEnforcerFor(importedPolicyWithImplicitEntryFor("test"));
        final ModifyPolicyEntryReferences command = ModifyPolicyEntryReferences.of(IMPORTING_POLICY_ID,
                Label.of("DEFAULT"),
                List.of(PoliciesModelFactory.newEntryReference(OTHER_NAMESPACE_IMPORTED_POLICY_ID,
                        Label.of("IMPLICIT"))),
                implicitSubjectHeaders());

        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(() -> preEnforcer.apply(command).toCompletableFuture().join())
                .withCauseInstanceOf(PolicyNotAccessibleException.class);
    }

    @Test
    void modifyPolicyImportEntriesIsRejectedWithoutReadOnExplicitEntry() {
        // "ditto:implicit" may read the implicit entries of the imported policy, but not its explicit entry
        final ModifyPolicyImportEntries command = ModifyPolicyImportEntries.of(IMPORTING_POLICY_ID,
                IMPORTED_POLICY_ID, ImportedLabels.newInstance("EXPLICIT"), implicitSubjectHeaders());

        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(() -> policyImportsPreEnforcer.apply(command).toCompletableFuture().join())
                .withCauseInstanceOf(PolicyNotAccessibleException.class)
                .withMessageContaining(IMPORTED_POLICY_ID.toString());
    }

    @Test
    void modifyPolicyImportEntriesIsAllowedWithReadOnExplicitEntry() {
        final ModifyPolicyImportEntries command = ModifyPolicyImportEntries.of(IMPORTING_POLICY_ID,
                IMPORTED_POLICY_ID, ImportedLabels.newInstance("EXPLICIT"),
                PolicyModifyCommandsProvider.getDittoHeaders(Set.of("implicit", "explicit")));

        assertThat(policyImportsPreEnforcer.apply(command).toCompletableFuture().join()).isSameAs(command);
    }

    @Test
    void unreadableImportedEntryGivesSameErrorAsMissingPolicy() {
        final PolicyNotAccessibleException missingPolicyError = errorOf(ModifyPolicyImport.of(IMPORTING_POLICY_ID,
                PolicyImport.newInstance(Policies.MISSING_POLICY_ID,
                        EffectedImports.newInstance(List.of(Label.of("EXPLICIT")))),
                implicitSubjectHeaders()));
        final PolicyNotAccessibleException unreadableEntryError = errorOf(ModifyPolicyImport.of(IMPORTING_POLICY_ID,
                PolicyImport.newInstance(IMPORTED_POLICY_ID,
                        EffectedImports.newInstance(List.of(Label.of("EXPLICIT")))),
                implicitSubjectHeaders()));

        assertSameErrorExceptForPolicyId(unreadableEntryError, missingPolicyError);
    }

    @ParameterizedTest
    @ValueSource(strings = {"EXPLICIT", "NEVER", "DEFAULT", "DOES_NOT_EXIST"})
    void referenceToEntryWithoutReadGivesSameErrorAsMissingPolicy(final String referencedLabel) {
        // "ditto:implicit" may only read the IMPLICIT entry: whether the referenced entry exists, is not importable
        // or is not readable must not make a difference
        final PolicyNotAccessibleException missingPolicyError =
                errorOf(referencesCommand(Policies.MISSING_POLICY_ID, referencedLabel, implicitSubjectHeaders()));
        final PolicyNotAccessibleException error =
                errorOf(referencesCommand(IMPORTED_POLICY_ID, referencedLabel, implicitSubjectHeaders()));

        assertSameErrorExceptForPolicyId(error, missingPolicyError);
    }

    @Test
    void referenceToEntryWithoutAnyPermissionGivesSameErrorAsMissingPolicy() {
        final DittoHeaders headers = DittoHeaders.newBuilder().authorizationContext(AUTH_CONTEXT_SUBJECT_FORBIDDEN)
                .build();
        final PolicyNotAccessibleException missingPolicyError =
                errorOf(referencesCommand(Policies.MISSING_POLICY_ID, "NEVER", headers));
        final PolicyNotAccessibleException error = errorOf(referencesCommand(IMPORTED_POLICY_ID, "NEVER", headers));

        assertSameErrorExceptForPolicyId(error, missingPolicyError);
    }

    @Test
    void referenceToNeverImportableEntryIsRejectedAsInvalidForReader() {
        // "ditto:admin" may read the whole imported policy, so it may learn that the entry is not importable
        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(() -> policyImportsPreEnforcer.apply(
                                referencesCommand(IMPORTED_POLICY_ID, "NEVER", adminHeaders()))
                        .toCompletableFuture()
                        .join())
                .withCauseInstanceOf(PolicyImportInvalidException.class)
                .withMessageContaining("importable='never'");
    }

    @Test
    void referenceToMissingEntryIsRejectedAsInvalidForReader() {
        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(() -> policyImportsPreEnforcer.apply(
                                referencesCommand(IMPORTED_POLICY_ID, "DOES_NOT_EXIST", adminHeaders()))
                        .toCompletableFuture()
                        .join())
                .withCauseInstanceOf(PolicyImportInvalidException.class)
                .withMessageContaining("does not exist");
    }

    @Test
    void importWithoutImportedEntriesGivesSameErrorAsMissingPolicyWithoutRead() {
        // nothing would be imported: no implicit entries, no labels; the caller may read nothing of that policy
        final PolicyImportsPreEnforcer preEnforcer = preEnforcerFor(importedPolicyWithoutImplicitEntries());
        final DittoHeaders headers = implicitSubjectHeaders();

        final PolicyNotAccessibleException error = errorOf(preEnforcer, ModifyPolicyImport.of(IMPORTING_POLICY_ID,
                PolicyImport.newInstance(OTHER_NAMESPACE_IMPORTED_POLICY_ID, null), headers));
        final PolicyNotAccessibleException missingPolicyError =
                errorOf(preEnforcer, ModifyPolicyImport.of(IMPORTING_POLICY_ID,
                        PolicyImport.newInstance(Policies.MISSING_POLICY_ID, null), headers));

        assertThat(error.getMessage()).contains(OTHER_NAMESPACE_IMPORTED_POLICY_ID.toString());
        assertThat(error.getHttpStatus()).isEqualTo(missingPolicyError.getHttpStatus());
        assertThat(error.getErrorCode()).isEqualTo(missingPolicyError.getErrorCode());
        assertThat(error.getDescription()).isEqualTo(missingPolicyError.getDescription());
        assertThat(error.getMessage().replace(OTHER_NAMESPACE_IMPORTED_POLICY_ID.toString(), "<id>"))
                .isEqualTo(missingPolicyError.getMessage().replace(Policies.MISSING_POLICY_ID.toString(), "<id>"));
    }

    @Test
    void modifyPolicyImportEntriesWithoutLabelsIsRejectedWithoutRead() {
        final PolicyImportsPreEnforcer preEnforcer = preEnforcerFor(importedPolicyWithoutImplicitEntries());
        final ModifyPolicyImportEntries command = ModifyPolicyImportEntries.of(IMPORTING_POLICY_ID,
                OTHER_NAMESPACE_IMPORTED_POLICY_ID, ImportedLabels.none(), implicitSubjectHeaders());

        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(() -> preEnforcer.apply(command).toCompletableFuture().join())
                .withCauseInstanceOf(PolicyNotAccessibleException.class)
                .withMessageContaining(OTHER_NAMESPACE_IMPORTED_POLICY_ID.toString());
    }

    @Test
    void importWithoutImportedEntriesIsAllowedWithReadOnSomeEntry() {
        final PolicyImportsPreEnforcer preEnforcer = preEnforcerFor(importedPolicyWithoutImplicitEntries());
        final DittoHeaders headers = PolicyModifyCommandsProvider.getDittoHeaders(Set.of("explicit"));
        final ModifyPolicyImport modifyPolicyImport = ModifyPolicyImport.of(IMPORTING_POLICY_ID,
                PolicyImport.newInstance(OTHER_NAMESPACE_IMPORTED_POLICY_ID, null), headers);
        final ModifyPolicyImportEntries modifyPolicyImportEntries = ModifyPolicyImportEntries.of(IMPORTING_POLICY_ID,
                OTHER_NAMESPACE_IMPORTED_POLICY_ID, ImportedLabels.none(), headers);

        assertThat(preEnforcer.apply(modifyPolicyImport).toCompletableFuture().join()).isSameAs(modifyPolicyImport);
        assertThat(preEnforcer.apply(modifyPolicyImportEntries).toCompletableFuture().join())
                .isSameAs(modifyPolicyImportEntries);
    }

    @Test
    void importWithoutImportedEntriesIsRejectedWithReadOnlyForOtherNamespace() {
        final PolicyImportsPreEnforcer preEnforcer =
                preEnforcerFor(importedPolicyWithoutImplicitEntries("org.yet.another"));
        final ModifyPolicyImport command = ModifyPolicyImport.of(IMPORTING_POLICY_ID,
                PolicyImport.newInstance(OTHER_NAMESPACE_IMPORTED_POLICY_ID, null),
                PolicyModifyCommandsProvider.getDittoHeaders(Set.of("explicit")));

        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(() -> preEnforcer.apply(command).toCompletableFuture().join())
                .withCauseInstanceOf(PolicyNotAccessibleException.class);
    }

    private static ModifyPolicyEntryReferences referencesCommand(final PolicyId referencedPolicyId,
            final String referencedLabel, final DittoHeaders dittoHeaders) {
        return ModifyPolicyEntryReferences.of(IMPORTING_POLICY_ID, Label.of("DEFAULT"),
                List.of(PoliciesModelFactory.newEntryReference(referencedPolicyId, Label.of(referencedLabel))),
                dittoHeaders);
    }

    private PolicyNotAccessibleException errorOf(final PolicyModifyCommand<?> command) {
        return errorOf(policyImportsPreEnforcer, command);
    }

    private static PolicyNotAccessibleException errorOf(final PolicyImportsPreEnforcer preEnforcer,
            final PolicyModifyCommand<?> command) {
        final CompletableFuture<Signal<?>> future = preEnforcer.apply(command).toCompletableFuture();
        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(future::join)
                .withCauseInstanceOf(PolicyNotAccessibleException.class);
        return (PolicyNotAccessibleException) future.handle((signal, error) -> error.getCause()).join();
    }

    private static void assertSameErrorExceptForPolicyId(final PolicyNotAccessibleException actual,
            final PolicyNotAccessibleException expected) {
        assertThat(actual.getHttpStatus()).isEqualTo(expected.getHttpStatus());
        assertThat(actual.getErrorCode()).isEqualTo(expected.getErrorCode());
        assertThat(actual.getDescription()).isEqualTo(expected.getDescription());
        assertThat(actual.getMessage().replace(IMPORTED_POLICY_ID.toString(), "<id>"))
                .isEqualTo(expected.getMessage().replace(Policies.MISSING_POLICY_ID.toString(), "<id>"));
        assertThat(actual.getDittoHeaders()).isEqualTo(expected.getDittoHeaders());
    }

    private static DittoHeaders adminHeaders() {
        return DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationModelFactory.newAuthContext(
                        DittoAuthorizationContextType.UNSPECIFIED,
                        List.of(AuthorizationSubject.newInstance("ditto:admin"))))
                .build();
    }

    private static Policy importedPolicyWithImplicitEntryFor(final String namespace) {
        return PoliciesModelFactory.newPolicy("""
                {
                    "policyId": "%s",
                    "entries" : {
                        "IMPLICIT" : {
                            "subjects": { "ditto:implicit" : { "type": "test" } },
                            "resources": { "policy:/entries/IMPLICIT": { "grant": [ "READ" ], "revoke": [] } },
                            "importable": "implicit",
                            "namespaces": [ "%s" ]
                        }
                    }
                }
                """.formatted(OTHER_NAMESPACE_IMPORTED_POLICY_ID, namespace));
    }

    private static Policy importedPolicyWithoutImplicitEntries() {
        return importedPolicyWithoutImplicitEntries(OTHER_NAMESPACE_IMPORTED_POLICY_ID.getNamespace());
    }

    private static Policy importedPolicyWithoutImplicitEntries(final String namespaceOfExplicitEntry) {
        return PoliciesModelFactory.newPolicy("""
                {
                    "policyId": "%s",
                    "entries" : {
                        "EXPLICIT" : {
                            "subjects": { "ditto:explicit" : { "type": "test" } },
                            "resources": { "policy:/entries/EXPLICIT": { "grant": [ "READ" ], "revoke": [] } },
                            "importable": "explicit",
                            "namespaces": [ "%s" ]
                        },
                        "NEVER" : {
                            "subjects": { "ditto:admin" : { "type": "test" } },
                            "resources": { "policy:/": { "grant": [ "READ", "WRITE" ], "revoke": [] } },
                            "importable": "never"
                        }
                    }
                }
                """.formatted(OTHER_NAMESPACE_IMPORTED_POLICY_ID, namespaceOfExplicitEntry));
    }

    private static PolicyImportsPreEnforcer preEnforcerFor(final Policy importedPolicy) {
        final PolicyEnforcerProvider provider = Mockito.mock(PolicyEnforcerProvider.class);
        when(provider.getPolicyEnforcer(argThat(id -> !OTHER_NAMESPACE_IMPORTED_POLICY_ID.equals(id))))
                .thenReturn(CompletableFuture.completedFuture(Optional.empty()));
        when(provider.getPolicyEnforcer(OTHER_NAMESPACE_IMPORTED_POLICY_ID))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(importedPolicy))));
        return new PolicyImportsPreEnforcer(provider);
    }

    private static DittoHeaders implicitSubjectHeaders() {
        return DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationModelFactory.newAuthContext(
                        DittoAuthorizationContextType.UNSPECIFIED,
                        List.of(AuthorizationSubject.newInstance("ditto:implicit"))))
                .build();
    }

    @Test
    void testCreatePolicyRejectsImportReferenceToUndeclaredImport() {
        // CreatePolicy carrying an entry with an import-ref pointing at a policy that is NOT in
        // the policy's `imports` list must be rejected synchronously by the pre-enforcer
        // (PolicyImportInvalidException, HTTP 400). The check uses the imports list from the
        // command itself — no cache lookup. Build a policy with NO imports declared so the
        // whole-import authorization step has nothing to enforce, isolating the entry-ref check.
        final DittoHeaders dittoHeaders = DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationModelFactory.newAuthContext(
                        DittoAuthorizationContextType.UNSPECIFIED,
                        java.util.Collections.singletonList(
                                AuthorizationSubject.newInstance("ditto:admin"))))
                .build();

        final PolicyId undeclaredImport = PolicyId.of("test:not.declared");
        final Policy policyWithUndeclaredRef = IMPORTING.toBuilder()
                .setPolicyImports(PoliciesModelFactory.newPolicyImports(java.util.Collections.emptyList()))
                .setReferencesFor("DEFAULT", List.of(
                        PoliciesModelFactory.newEntryReference(undeclaredImport, Label.of("anything"))))
                .build();

        final CreatePolicy command = CreatePolicy.of(policyWithUndeclaredRef, dittoHeaders);

        final CompletableFuture<Signal<?>> applyFuture =
                policyImportsPreEnforcer.apply(command).toCompletableFuture();

        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(applyFuture::join)
                .withCauseInstanceOf(PolicyImportInvalidException.class)
                .withMessageContaining(undeclaredImport.toString());
    }

    @Test
    void testModifyPolicyRejectsImportReferenceToUndeclaredImport() {
        // Same check, ModifyPolicy code path. The pre-enforcer enumerates the policy's imports
        // synchronously (not from cache) and rejects entry references targeting policies outside
        // that list.
        final DittoHeaders dittoHeaders = DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationModelFactory.newAuthContext(
                        DittoAuthorizationContextType.UNSPECIFIED,
                        java.util.Collections.singletonList(
                                AuthorizationSubject.newInstance("ditto:admin"))))
                .build();

        final PolicyId undeclaredImport = PolicyId.of("test:not.declared");
        final Policy policyWithUndeclaredRef = IMPORTING.toBuilder()
                .setPolicyImports(PoliciesModelFactory.newPolicyImports(java.util.Collections.emptyList()))
                .setReferencesFor("DEFAULT", List.of(
                        PoliciesModelFactory.newEntryReference(undeclaredImport, Label.of("anything"))))
                .build();

        final ModifyPolicy command =
                ModifyPolicy.of(IMPORTING_POLICY_ID, policyWithUndeclaredRef, dittoHeaders);

        final CompletableFuture<Signal<?>> applyFuture =
                policyImportsPreEnforcer.apply(command).toCompletableFuture();

        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(applyFuture::join)
                .withCauseInstanceOf(PolicyImportInvalidException.class)
                .withMessageContaining(undeclaredImport.toString());
    }

    @Test
    void testCreatePolicyAcceptsImportReferenceToDeclaredImport() {
        // CreatePolicy with an import reference targeting a policy that IS in the imports list
        // must pass through. The auth context must satisfy both whole-import authorization
        // (READ on EXPLICIT — required because the IMPORTING policy declares
        // imports.entries=["EXPLICIT"] — and on IMPLICIT — pulled in implicitly) and the
        // single-reference check (READ on IMPLICIT, the entry-ref target). `ditto:admin` has
        // READ on policy:/ in the imported policy (via the DEFAULT entry), which covers both.
        final DittoHeaders dittoHeaders = DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationModelFactory.newAuthContext(
                        DittoAuthorizationContextType.UNSPECIFIED,
                        java.util.Collections.singletonList(
                                AuthorizationSubject.newInstance("ditto:admin"))))
                .build();

        final Policy policyWithDeclaredRef = IMPORTING.toBuilder()
                .setReferencesFor("DEFAULT", List.of(
                        PoliciesModelFactory.newEntryReference(IMPORTED_POLICY_ID, Label.of("IMPLICIT"))))
                .build();

        final CreatePolicy command = CreatePolicy.of(policyWithDeclaredRef, dittoHeaders);

        final CompletableFuture<Signal<?>> applyFuture =
                policyImportsPreEnforcer.apply(command).toCompletableFuture();

        final Signal<?> signal = applyFuture.join();
        assertThat(signal).isSameAs(command);
    }

    @Test
    void testModifyPolicyEntryReferencesWithMixedRefsValidatesOnlyImportRefs() {
        // Subject "ditto:implicit" has READ on IMPLICIT entry -> import ref passes
        // The local reference should be ignored by the pre-enforcer
        final DittoHeaders dittoHeaders = DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationModelFactory.newAuthContext(
                        DittoAuthorizationContextType.UNSPECIFIED,
                        java.util.Collections.singletonList(
                                AuthorizationSubject.newInstance("ditto:implicit"))))
                .build();

        final List<EntryReference> references = List.of(
                PoliciesModelFactory.newEntryReference(IMPORTED_POLICY_ID, Label.of("IMPLICIT")),
                PoliciesModelFactory.newLocalEntryReference(Label.of("DEFAULT"))
        );

        final ModifyPolicyEntryReferences command = ModifyPolicyEntryReferences.of(
                IMPORTING_POLICY_ID, Label.of("DEFAULT"), references, dittoHeaders);

        final CompletableFuture<Signal<?>> applyFuture =
                policyImportsPreEnforcer.apply(command).toCompletableFuture();

        final Signal<?> signal = applyFuture.join();
        assertThat(signal).isSameAs(command);
    }

    static class PolicyModifyCommandsProvider implements ArgumentsProvider {

        public static final Set<Set<String>> ALL_SUBJECTS =
                Set.of(Set.of("implicit"), Set.of("explicit"), Set.of("never"), Set.of("implicit", "explicit"),
                        Set.of("implicit", "never"), Set.of("explicit", "never"),
                        Set.of("implicit", "explicit", "never"));

        private PolicyModifyCommandsProvider() {
        }

        private static DittoHeaders getDittoHeaders(final Set<String> subjects) {

            final AuthorizationContext authContext =
                    AuthorizationModelFactory.newAuthContext(DittoAuthorizationContextType.UNSPECIFIED,
                            subjects.stream()
                                    .map(s -> "ditto:" + s)
                                    .map(AuthorizationSubject::newInstance)
                                    .collect(Collectors.toList()));

            return DittoHeaders.newBuilder().authorizationContext(authContext).build();
        }

        private static Policy getPolicy(final Set<String> importedLabels) {
            final EffectedImports effectedImports = EffectedImports.newInstance(
                    importedLabels.stream().map(Label::of).collect(Collectors.toList()));

            final PolicyImport policyImport = PolicyImport.newInstance(IMPORTED_POLICY_ID, effectedImports);
            final PolicyImports policyImports = PolicyImports.newInstance(policyImport);

            return IMPORTING.toBuilder().setPolicyImports(policyImports).build();
        }

        @Override
        public Stream<? extends Arguments> provideArguments(ExtensionContext context) {

            return Stream.of(
                    // no labels defined (import all implicit entries)
                    of(
                            // imported labels
                            Set.of(),
                            // combinations of subjects allowed to modify
                            Set.of(
                                    Set.of("implicit"),
                                    Set.of("explicit", "implicit"),
                                    Set.of("never", "implicit"),
                                    Set.of("explicit", "implicit", "never")
                            )
                    ),

                    // only explicit label defined (import implicit + explicit entries)
                    of(Set.of("EXPLICIT"),
                            Set.of(Set.of("explicit", "implicit"), Set.of("explicit", "implicit", "never"))),

                    // only never labels defined (import implicit + never entries)
                    of(Set.of("NEVER"),
                            Set.of(Set.of("implicit", "never"), Set.of("explicit", "implicit", "never"))),

                    // only implicit + explicit labels defined (import implicit + explicit entries)
                    of(Set.of("IMPLICIT", "EXPLICIT"),
                            Set.of(Set.of("implicit", "explicit"), Set.of("explicit", "implicit", "never"))),

                    // only implicit + never labels defined (import implicit + never entries)
                    of(Set.of("IMPLICIT", "NEVER"),
                            Set.of(Set.of("implicit", "never"), Set.of("explicit", "implicit", "never"))),

                    // only explicit + never labels defined (import explicit + never entries)
                    of(Set.of("EXPLICIT", "NEVER"),
                            Set.of(Set.of("explicit", "implicit", "never"))),

                    // implicit + explicit + never labels defined (import implicit + explicit + never entries)
                    of(Set.of("IMPLICIT", "EXPLICIT", "NEVER"),
                            Set.of(Set.of("explicit", "implicit", "never")))
            ).reduce(Stream::concat).orElseThrow();
        }

        private static Stream<Arguments> of(final Set<String> imports, final Set<Set<String>> subjectsWithAccess) {
            final Set<Set<String>> subjectsWithoutSuccess = new HashSet<>(ALL_SUBJECTS);
            subjectsWithoutSuccess.removeAll(subjectsWithAccess);
            return Stream.concat(
                    // expect SUCCESS for subjects with access
                    subjectsWithAccess.stream()
                            .map(PolicyModifyCommandsProvider::getDittoHeaders)
                            .flatMap(headers -> buildCommands(SUCCESS, getPolicy(imports), headers)),
                    // expect ERROR for all other combinations of subjects
                    subjectsWithoutSuccess.stream()
                            .map(PolicyModifyCommandsProvider::getDittoHeaders)
                            .flatMap(headers -> buildCommands(ERROR, getPolicy(imports), headers))
            );
        }

        private static Stream<Arguments> buildCommands(final Outcome outcome, final Policy policy,
                final DittoHeaders dittoHeaders) {
            final PolicyId policyId = policy.getEntityId().orElseThrow();
            return Stream.of(
                    Arguments.of(outcome, CreatePolicy.of(policy, dittoHeaders)),
                    Arguments.of(outcome, ModifyPolicy.of(policyId, policy, dittoHeaders)),
                    Arguments.of(outcome, ModifyPolicyImports.of(policyId, policy.getPolicyImports(), dittoHeaders)),
                    Arguments.of(outcome, ModifyPolicyImport.of(policyId,
                            policy.getPolicyImports().getPolicyImport(IMPORTED_POLICY_ID).orElseThrow(), dittoHeaders)),
                    Arguments.of(outcome, ModifyPolicyImportEntries.of(policyId, IMPORTED_POLICY_ID,
                            policy.getPolicyImports().getPolicyImport(IMPORTED_POLICY_ID).orElseThrow()
                                    .getEffectedImports().orElseThrow().getImportedLabels(), dittoHeaders))
            );
        }

        enum Outcome {
            SUCCESS,
            ERROR
        }
    }

    static class Policies {

        static final Policy IMPORTING = PoliciesModelFactory.newPolicy("""
                {
                    "policyId": "test:importing",
                    "entries" : {
                        "DEFAULT" : {
                            "subjects": {
                                "ditto:admin" : { "type": "test" }
                            },
                            "resources": {
                                "policy:/": { "grant": [ "READ", "WRITE" ], "revoke": [] }
                            }
                        }
                    },
                    "imports": {
                        "test:imported": { "entries": [ "EXPLICIT" ] }
                    }
                }
                """);
        static final Policy IMPORTED = PoliciesModelFactory.newPolicy("""
                {
                    "policyId": "test:imported",
                    "entries" : {
                        "DEFAULT" : {
                            "subjects": {
                                "ditto:admin" : { "type": "test" }
                            },
                            "resources": {
                                "policy:/": { "grant": [ "READ", "WRITE" ], "revoke": [] }
                            },
                            "importable":"never"
                        },
                        "EXPLICIT" : {
                            "subjects": {
                                "ditto:explicit": { "type": "test" }
                            },
                            "resources": {
                                "policy:/entries/EXPLICIT": { "grant": [ "READ" ], "revoke": [] }
                            },
                            "importable": "explicit"
                        },
                        "IMPLICIT" : {
                            "subjects": {
                                "ditto:implicit" : { "type": "test" }
                            },
                            "resources": {
                                "policy:/entries/IMPLICIT": { "grant": [ "READ" ], "revoke": [] }
                            },
                            "importable": "implicit",
                            "allowedAdditions": ["subjects", "resources"]
                        },
                        "NEVER" : {
                            "subjects": {
                                "ditto:never" : { "type": "test" }
                            },
                            "resources": {
                                "policy:/entries/NEVER": { "grant": [ "READ" ], "revoke": [] }
                            },
                            "importable": "never"
                        }
                    }
                }
                """);
        static final Policy IMPORTED_WITH_ADDITIONS = PoliciesModelFactory.newPolicy("""
                {
                    "policyId": "test:imported.with.additions",
                    "entries" : {
                        "DEFAULT" : {
                            "subjects": {
                                "ditto:admin" : { "type": "test" }
                            },
                            "resources": {
                                "policy:/": { "grant": [ "READ", "WRITE" ], "revoke": [] }
                            },
                            "importable":"never"
                        },
                        "IMPLICIT" : {
                            "subjects": {
                                "ditto:implicit" : { "type": "test" }
                            },
                            "resources": {
                                "policy:/entries/IMPLICIT": { "grant": [ "READ" ], "revoke": [] }
                            },
                            "importable": "implicit",
                            "allowedAdditions": [ "subjects" ]
                        }
                    }
                }
                """);
        static final Policy IMPORT_NOT_FOUND = PoliciesModelFactory.newPolicy("""
                {
                    "policyId": "test:import.not.found",
                    "entries" : {
                        "DEFAULT" : {
                            "subjects": {
                                "ditto:subject1" : { "type": "test" }
                            },
                            "resources": {
                                "policy:/": { "grant": [ "READ", "WRITE" ], "revoke": [] }
                            }
                        }
                    },
                    "imports": {
                        "test:notfound": { "entries": [ "IMPORT" ] }
                    }
                }
                """);
        static final PolicyId IMPORTING_POLICY_ID = IMPORTING.getEntityId().orElseThrow();
        static final PolicyId IMPORTED_POLICY_ID = IMPORTED.getEntityId().orElseThrow();
        static final PolicyId IMPORTED_WITH_ADDITIONS_POLICY_ID =
                IMPORTED_WITH_ADDITIONS.getEntityId().orElseThrow();
        static final PolicyId IMPORT_NOT_FOUND_POLICY_ID = IMPORT_NOT_FOUND.getEntityId().orElseThrow();
        static final PolicyId MISSING_POLICY_ID = PolicyId.of("test:missing");

        static final Collection<PolicyId> KNOWN_IDS =
                List.of(IMPORTED_POLICY_ID, IMPORTING_POLICY_ID, IMPORT_NOT_FOUND_POLICY_ID,
                        IMPORTED_WITH_ADDITIONS_POLICY_ID);
    }
}