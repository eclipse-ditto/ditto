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
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.UnaryOperator;

import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.auth.AuthorizationSubject;
import org.eclipse.ditto.base.model.auth.DittoAuthorizationContextType;
import org.eclipse.ditto.base.model.headers.DittoHeaderDefinition;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.headers.DittoHeadersBuilder;
import org.eclipse.ditto.base.model.headers.IfEqual;
import org.eclipse.ditto.base.model.headers.entitytag.EntityTag;
import org.eclipse.ditto.base.model.headers.entitytag.EntityTagMatchers;
import org.eclipse.ditto.base.model.signals.Signal;
import org.eclipse.ditto.json.JsonKey;
import org.eclipse.ditto.policies.api.Permission;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.enforcement.config.NamespacePoliciesConfig;
import org.eclipse.ditto.policies.model.EffectedPermissions;
import org.eclipse.ditto.policies.model.Label;
import org.eclipse.ditto.policies.model.PoliciesModelFactory;
import org.eclipse.ditto.policies.model.PoliciesResourceType;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.Resource;
import org.eclipse.ditto.policies.model.SubjectIssuer;
import org.eclipse.ditto.policies.model.signals.commands.PolicyCommandResponse;
import org.eclipse.ditto.policies.model.signals.commands.exceptions.PolicyPreconditionFailedException;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicy;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicyImportEntries;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyPolicyImportEntriesResponse;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyResource;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifyResourceResponse;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrievePolicy;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrievePolicyEntries;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrievePolicyEntriesResponse;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrievePolicyEntry;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrievePolicyEntryResponse;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrievePolicyResponse;
import org.junit.Test;
import org.mockito.Mockito;

/**
 * Tests that {@link PolicyCommandEnforcement} neither returns entity tags of policy sub-resources which the requester
 * may not read completely nor lets the persistence evaluate the precondition headers {@code If-Match},
 * {@code If-None-Match} and {@code if-equal} against them, as they depend on the values of all fields of the
 * sub-resource.
 */
public final class PolicyCommandEnforcementEntityTagTest {

    private static final String PARTIAL = "partial";
    private static final String FULL = "full";
    private static final String ROOT_WRITER = "root-writer";
    private static final PolicyId POLICY_ID = PolicyId.of("org.eclipse.ditto", "entity-tags");
    private static final PolicyId IMPORTED_POLICY_ID = PolicyId.of("org.eclipse.ditto", "imported");
    private static final Label PUBLIC = Label.of("PUBLIC");
    private static final Label SECRET = Label.of("SECRET");
    private static final Resource SECRET_RESOURCE = Resource.newInstance(
            PoliciesResourceType.thingResource("/attributes/pin"),
            EffectedPermissions.newInstance(Collections.singleton(Permission.READ), Collections.emptySet()));

    private static final Policy POLICY = PoliciesModelFactory.newPolicyBuilder(POLICY_ID)
            .setRevision(3L)
            .forLabel(PUBLIC)
            .setSubject(SubjectIssuer.GOOGLE, "public-reader")
            .setGrantedPermissions(PoliciesResourceType.thingResource("/"), Permission.READ)
            .forLabel(SECRET)
            .setSubject(SubjectIssuer.GOOGLE, "pin-8308")
            .setResource(SECRET_RESOURCE)
            .forLabel("partial")
            .setSubject(SubjectIssuer.GOOGLE, PARTIAL)
            .setGrantedPermissions(PoliciesResourceType.policyResource("/entries/" + PUBLIC), Permission.READ)
            .setGrantedPermissions(PoliciesResourceType.policyResource("/entries/" + SECRET + "/resources"),
                    Permission.WRITE)
            .setGrantedPermissions(PoliciesResourceType.policyResource("/imports/" + IMPORTED_POLICY_ID + "/entries"),
                    Permission.READ, Permission.WRITE)
            .forLabel("root-writer")
            .setSubject(SubjectIssuer.GOOGLE, ROOT_WRITER)
            .setGrantedPermissions(PoliciesResourceType.policyResource("/"), Permission.WRITE)
            .setGrantedPermissions(PoliciesResourceType.policyResource("/entries/" + PUBLIC), Permission.READ)
            .forLabel("full")
            .setSubject(SubjectIssuer.GOOGLE, FULL)
            .setGrantedPermissions(PoliciesResourceType.policyResource("/"), Permission.READ, Permission.WRITE)
            .build();

    private static final EntityTag ENTRIES_ETAG = EntityTag.fromEntity(POLICY.getEntriesSet()).orElseThrow();
    private static final EntityTagMatchers MATCHING = EntityTagMatchers.fromStrings(ENTRIES_ETAG.toString());
    private static final EntityTagMatchers WILDCARD = EntityTagMatchers.fromStrings("*");
    private static final EntityTag REVISION = EntityTag.fromString("\"rev:3\"");

    private final PolicyEnforcer policyEnforcer = PolicyEnforcer.of(POLICY);
    private final PolicyCommandEnforcement enforcement = new PolicyCommandEnforcement(
            policyId -> CompletableFuture.completedFuture(Optional.empty()), emptyNamespacePoliciesConfig());

    @Test
    public void conditionalHeadersOfPartialReaderAreNotForwardedToPersistence() {
        final Signal<?> authorized = authorize(RetrievePolicyEntries.of(POLICY_ID,
                headers(PARTIAL, b -> b.ifNoneMatch(MATCHING).ifMatch(MATCHING))));

        assertThat(authorized.getDittoHeaders().getIfNoneMatch()).isEmpty();
        assertThat(authorized.getDittoHeaders().getIfMatch()).isEmpty();
    }

    @Test
    public void conditionalHeadersOfFullReaderAreForwardedToPersistence() {
        final Signal<?> authorized = authorize(RetrievePolicyEntries.of(POLICY_ID,
                headers(FULL, b -> b.ifNoneMatch(MATCHING).ifMatch(MATCHING))));

        assertThat(authorized.getDittoHeaders().getIfNoneMatch()).contains(MATCHING);
        assertThat(authorized.getDittoHeaders().getIfMatch()).contains(MATCHING);
    }

    @Test
    public void wildcardConditionalHeadersOfPartialReaderAreForwardedToPersistence() {
        final Signal<?> authorized = authorize(RetrievePolicyEntries.of(POLICY_ID,
                headers(PARTIAL, b -> b.ifNoneMatch(WILDCARD).ifMatch(WILDCARD))));

        assertThat(authorized.getDittoHeaders().getIfNoneMatch()).contains(WILDCARD);
        assertThat(authorized.getDittoHeaders().getIfMatch()).contains(WILDCARD);
    }

    @Test
    public void onlyListedEntityTagsAreRemovedForPartialReader() {
        final Signal<?> authorized = authorize(RetrievePolicyEntries.of(POLICY_ID,
                headers(PARTIAL, b -> b.ifNoneMatch(MATCHING).ifMatch(WILDCARD).correlationId("my-correlation"))));

        assertThat(authorized.getDittoHeaders().getIfNoneMatch()).isEmpty();
        assertThat(authorized.getDittoHeaders().getIfMatch()).contains(WILDCARD);
        assertThat(authorized.getDittoHeaders().getCorrelationId()).contains("my-correlation");
    }

    @Test
    public void conditionalHeadersOfCompletelyReadableEntryAreForwardedForPartialReader() {
        final Signal<?> authorized = authorize(RetrievePolicyEntry.of(POLICY_ID, PUBLIC,
                headers(PARTIAL, b -> b.ifNoneMatch(MATCHING))));

        assertThat(authorized.getDittoHeaders().getIfNoneMatch()).contains(MATCHING);
    }

    @Test
    public void conditionalHeadersOnWholePolicyAreForwardedForPartialReader() {
        final EntityTagMatchers revision = EntityTagMatchers.fromStrings(REVISION.toString());
        final Signal<?> authorized = authorize(RetrievePolicy.of(POLICY_ID,
                headers(PARTIAL, b -> b.ifNoneMatch(revision))));

        assertThat(authorized.getDittoHeaders().getIfNoneMatch()).contains(revision);
    }

    @Test
    public void entityTagIsRemovedFromFilteredResponseOfPartialReader() {
        final PolicyCommandResponse<?> response = filter(RetrievePolicyEntriesResponse.of(POLICY_ID,
                POLICY.getEntriesSet(), headers(PARTIAL, b -> b.eTag(ENTRIES_ETAG))));

        assertThat(((RetrievePolicyEntriesResponse) response).getEntity().asObject().getKeys())
                .containsExactly(JsonKey.of(PUBLIC));
        assertThat(response.getDittoHeaders().getETag()).isEmpty();
    }

    @Test
    public void entityTagIsKeptForFullReader() {
        final PolicyCommandResponse<?> response = filter(RetrievePolicyEntriesResponse.of(POLICY_ID,
                POLICY.getEntriesSet(), headers(FULL, b -> b.eTag(ENTRIES_ETAG))));

        assertThat(response.getDittoHeaders().getETag()).contains(ENTRIES_ETAG);
    }

    @Test
    public void entityTagOfCompletelyReadableEntryIsKeptForPartialReader() {
        final EntityTag entryEtag = EntityTag.fromEntity(POLICY.getEntryFor(PUBLIC).orElseThrow()).orElseThrow();
        final PolicyCommandResponse<?> response = filter(RetrievePolicyEntryResponse.of(POLICY_ID,
                POLICY.getEntryFor(PUBLIC).orElseThrow(), headers(PARTIAL, b -> b.eTag(entryEtag))));

        assertThat(response.getDittoHeaders().getETag()).contains(entryEtag);
    }

    @Test
    public void revisionEntityTagOfWholePolicyIsKeptForPartialReader() {
        final PolicyCommandResponse<?> response = filter(RetrievePolicyResponse.of(POLICY_ID, POLICY,
                headers(PARTIAL, b -> b.eTag(REVISION))));

        assertThat(response.getDittoHeaders().getETag()).contains(REVISION);
    }

    @Test
    public void modifyOfWriteOnlyResourceWithEntityTagIsRejectedWithoutRevealingTheCurrentEntityTag() {
        final EntityTagMatchers guess = EntityTagMatchers.fromStrings("\"hash:00000000\"");
        final Throwable error = authorizationError(modifySecretResource(PARTIAL, b -> b.ifMatch(guess)));

        assertThat(error).isInstanceOf(PolicyPreconditionFailedException.class);
        assertThat(((PolicyPreconditionFailedException) error).getDittoHeaders().getETag()).isEmpty();
        assertThat(error.getMessage()).doesNotContain("hash:");
    }

    @Test
    public void modifyOfWriteOnlyResourceWithIfNoneMatchEntityTagIsRejected() {
        final Throwable error = authorizationError(modifySecretResource(PARTIAL, b -> b.ifNoneMatch(MATCHING)));

        assertThat(error).isInstanceOf(PolicyPreconditionFailedException.class);
    }

    @Test
    public void modifyOfWriteOnlyResourceWithWildcardIsForwarded() {
        final Signal<?> authorized = authorize(modifySecretResource(PARTIAL, b -> b.ifMatch(WILDCARD)));

        assertThat(authorized.getDittoHeaders().getIfMatch()).contains(WILDCARD);
    }

    @Test
    public void ifEqualOfModifyOnWriteOnlyResourceIsRemoved() {
        final Signal<?> authorized = authorize(modifySecretResource(PARTIAL, b -> b.ifEqual(IfEqual.SKIP)));

        assertThat(authorized.getDittoHeaders()).doesNotContainKey(DittoHeaderDefinition.IF_EQUAL.getKey());
    }

    @Test
    public void ifEqualOfModifyOnWholePolicyIsRemovedButRevisionEntityTagKeptForPartialReader() {
        final EntityTagMatchers revision = EntityTagMatchers.fromStrings(REVISION.toString());
        final Signal<?> authorized = authorize(ModifyPolicy.of(POLICY_ID, POLICY,
                headers(ROOT_WRITER, b -> b.ifEqual(IfEqual.SKIP).ifMatch(revision))));

        assertThat(authorized.getDittoHeaders()).doesNotContainKey(DittoHeaderDefinition.IF_EQUAL.getKey());
        assertThat(authorized.getDittoHeaders().getIfMatch()).contains(revision);
    }

    @Test
    public void preconditionHeadersOfFullReaderAreKeptOnModify() {
        final Signal<?> authorized = authorize(modifySecretResource(FULL,
                b -> b.ifMatch(MATCHING).ifEqual(IfEqual.SKIP)));

        assertThat(authorized.getDittoHeaders().getIfMatch()).contains(MATCHING);
        assertThat(authorized.getDittoHeaders().getIfEqual()).contains(IfEqual.SKIP);
    }

    @Test
    public void modifyImportEntriesWithEntityTagIsRejectedIfImportIsNotCompletelyReadable() {
        final Throwable error = authorizationError(ModifyPolicyImportEntries.of(POLICY_ID, IMPORTED_POLICY_ID,
                PoliciesModelFactory.newImportedEntries(Collections.singletonList(PUBLIC)),
                headers(PARTIAL, b -> b.ifMatch(MATCHING))));

        assertThat(error).isInstanceOf(PolicyPreconditionFailedException.class);
    }

    @Test
    public void entityTagOfModifyImportEntriesResponseIsRemovedIfImportIsNotCompletelyReadable() {
        final ModifyPolicyImportEntriesResponse response = ModifyPolicyImportEntriesResponse.modified(POLICY_ID,
                IMPORTED_POLICY_ID, headers(PARTIAL, b -> b.eTag(ENTRIES_ETAG)));

        assertThat(enforcement.shouldFilterCommandResponse(response)).isTrue();
        assertThat(filter(response).getDittoHeaders().getETag()).isEmpty();
    }

    @Test
    public void entityTagOfModifyImportEntriesResponseIsKeptForFullReader() {
        final ModifyPolicyImportEntriesResponse response = ModifyPolicyImportEntriesResponse.modified(POLICY_ID,
                IMPORTED_POLICY_ID, headers(FULL, b -> b.eTag(ENTRIES_ETAG)));

        assertThat(filter(response).getDittoHeaders().getETag()).contains(ENTRIES_ETAG);
    }

    @Test
    public void modifyResponsesCarryingTheSentValuesEntityTagAreNotFiltered() {
        assertThat(enforcement.shouldFilterCommandResponse(ModifyPolicyImportEntriesResponse.modified(POLICY_ID,
                IMPORTED_POLICY_ID, headers(PARTIAL, b -> b)))).isFalse();
        assertThat(enforcement.shouldFilterCommandResponse(ModifyResourceResponse.created(POLICY_ID, SECRET,
                SECRET_RESOURCE, headers(PARTIAL, b -> b.eTag(ENTRIES_ETAG))))).isFalse();
    }

    private Signal<?> authorize(final Signal<?> signal) {
        return enforcement.authorizeSignal(signal, policyEnforcer).toCompletableFuture().join();
    }

    private Throwable authorizationError(final Signal<?> signal) {
        final Throwable error = catchThrowable(() -> authorize(signal));
        return error instanceof CompletionException ? error.getCause() : error;
    }

    private PolicyCommandResponse<?> filter(final PolicyCommandResponse<?> response) {
        return enforcement.filterResponse(response, policyEnforcer).toCompletableFuture().join();
    }

    private static ModifyResource modifySecretResource(final String subject,
            final UnaryOperator<DittoHeadersBuilder<?, ?>> headersCustomizer) {

        return ModifyResource.of(POLICY_ID, SECRET, SECRET_RESOURCE, headers(subject, headersCustomizer));
    }

    private static DittoHeaders headers(final String subject,
            final UnaryOperator<DittoHeadersBuilder<?, ?>> headersCustomizer) {

        final DittoHeadersBuilder<?, ?> builder = DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationContext.newInstance(DittoAuthorizationContextType.UNSPECIFIED,
                        AuthorizationSubject.newInstance(SubjectIssuer.GOOGLE + ":" + subject)))
                .randomCorrelationId();
        return headersCustomizer.apply(builder).build();
    }

    private static NamespacePoliciesConfig emptyNamespacePoliciesConfig() {
        final NamespacePoliciesConfig config = Mockito.mock(NamespacePoliciesConfig.class);
        Mockito.when(config.isEmpty()).thenReturn(true);
        return config;
    }

}
