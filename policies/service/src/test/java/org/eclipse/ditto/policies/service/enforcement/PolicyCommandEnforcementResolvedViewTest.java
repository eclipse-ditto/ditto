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
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.auth.AuthorizationSubject;
import org.eclipse.ditto.base.model.auth.DittoAuthorizationContextType;
import org.eclipse.ditto.base.model.headers.DittoHeaderDefinition;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.json.JsonKey;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.policies.api.Permission;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.enforcement.config.NamespacePoliciesConfig;
import org.eclipse.ditto.policies.model.AllowedAddition;
import org.eclipse.ditto.policies.model.EffectedImports;
import org.eclipse.ditto.policies.model.EffectedPermissions;
import org.eclipse.ditto.policies.model.EntryReference;
import org.eclipse.ditto.policies.model.ImportableType;
import org.eclipse.ditto.policies.model.Label;
import org.eclipse.ditto.policies.model.PoliciesModelFactory;
import org.eclipse.ditto.policies.model.PoliciesResourceType;
import org.eclipse.ditto.policies.model.Permissions;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyBuilder;
import org.eclipse.ditto.policies.model.PolicyEntry;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.PolicyImport;
import org.eclipse.ditto.policies.model.PolicyImports;
import org.eclipse.ditto.policies.model.Resource;
import org.eclipse.ditto.policies.model.ResourceKey;
import org.eclipse.ditto.policies.model.Resources;
import org.eclipse.ditto.policies.model.Subject;
import org.eclipse.ditto.policies.model.SubjectId;
import org.eclipse.ditto.policies.model.SubjectIssuer;
import org.eclipse.ditto.policies.model.Subjects;
import org.eclipse.ditto.policies.model.signals.commands.PolicyCommandResponse;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrievePolicyEntryResponse;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrievePolicyResponse;
import org.junit.Test;
import org.mockito.Mockito;

/**
 * Regression tests for the source-side READ check in {@link PolicyCommandEnforcement#filterResponse} when
 * {@code policy-view=resolved} is requested. Locks in the protection against the disclosure leak where a caller
 * with broad READ on the importing policy could read full contents of imported / namespace-root source policies
 * they have no permission on. See PR review on #2429 / #2354.
 *
 * <p>Post-#2431 the ns-root entries appear in the merged policy under the rewritten label
 * {@code nsimported-<rootId>-<originalLabel>}; the assertions reflect that form.</p>
 */
public final class PolicyCommandEnforcementResolvedViewTest {

    private static final SubjectId VIEWER_ID = SubjectId.newInstance(SubjectIssuer.GOOGLE, "viewer");
    private static final SubjectId ADMIN_ID = SubjectId.newInstance(SubjectIssuer.GOOGLE, "admin");
    private static final Subject VIEWER = Subject.newInstance(VIEWER_ID);
    private static final Subject ADMIN = Subject.newInstance(ADMIN_ID);

    private static final ResourceKey POLICY_ROOT = PoliciesResourceType.policyResource("/");
    private static final ResourceKey THING_ROOT = PoliciesResourceType.thingResource("/");

    private static final PolicyId IMPORTING_ID = PolicyId.of("test.nsleak", "importing");
    private static final PolicyId DECLARED_SOURCE_ID = PolicyId.of("test.nsleak", "declared-source");
    private static final PolicyId INTERMEDIATE_ID = PolicyId.of("test.nsleak", "intermediate");
    private static final PolicyId NS_ROOT_ID = PolicyId.of("test.nsleak", "ns-root");
    private static final String IMPORTING_NAMESPACE = "test.nsleak";
    private static final PolicyId OTHER_NAMESPACE_SOURCE_ID = PolicyId.of("test.source", "source");

    private static final DittoHeaders RESOLVED_VIEW_HEADERS = DittoHeaders.newBuilder()
            .authorizationContext(AuthorizationContext.newInstance(DittoAuthorizationContextType.UNSPECIFIED,
                    AuthorizationSubject.newInstance(VIEWER_ID)))
            .putHeader(DittoHeaderDefinition.POLICY_VIEW.getKey(), "resolved")
            .correlationId("resolved-view-test")
            .build();

    /**
     * VIEWER has READ+WRITE on policy:/ of the importing policy and zero presence in the declared-import source.
     * Without the source-side check, the merged JSON exposes SECRET (with ADMIN's subject) in cleartext to VIEWER.
     * With the check, SECRET must be absent.
     */
    @Test
    public void resolvedViewDropsImportedEntriesWhenCallerLacksSourceSideRead() throws Exception {
        final Policy importing = Policy.newBuilder(IMPORTING_ID)
                .forLabel("VIEWER")
                .setSubject(VIEWER)
                .setGrantedPermissions(POLICY_ROOT, Permission.READ, Permission.WRITE)
                .setImportable(ImportableType.NEVER)
                .setPolicyImports(PolicyImports.newInstance(PoliciesModelFactory.newPolicyImport(
                        DECLARED_SOURCE_ID, EffectedImports.newInstance(Collections.emptyList()))))
                .build();
        final Policy declaredSource = Policy.newBuilder(DECLARED_SOURCE_ID)
                .forLabel("ADMIN")
                .setSubject(ADMIN)
                .setGrantedPermissions(POLICY_ROOT, Permission.READ, Permission.WRITE)
                .setImportable(ImportableType.NEVER)
                .forLabel("SECRET")
                .setSubject(ADMIN)
                .setGrantedPermissions(THING_ROOT, Permission.READ)
                .setImportable(ImportableType.IMPLICIT)
                .build();

        final JsonObject filteredEntries = runResolvedView(importing,
                policyResolver(importing, declaredSource), emptyNamespacePoliciesConfig());

        // Declared-import label format: imported-<sourceId>-<originalLabel>.
        final String secretLabel = "imported-" + DECLARED_SOURCE_ID + "-SECRET";
        assertThat(filteredEntries.contains(JsonPointer.of(secretLabel)))
                .as("imported SECRET entry must be hidden from caller without source-side READ")
                .isFalse();
        assertThat(filteredEntries.toString())
                .as("ADMIN subject must not leak via imported entry")
                .doesNotContain(ADMIN_ID.toString());
    }

    /**
     * VIEWER has READ+WRITE on policy:/ of the importing policy and zero presence in the namespace-root source.
     * Post-#2431 the ns-root entry would land in merged JSON under {@code nsimported-<rootId>-AUDIT}; the
     * source-side check must drop it because VIEWER has no READ on AUDIT in the ns-root.
     */
    @Test
    public void resolvedViewDropsNamespaceRootEntriesWhenCallerLacksSourceSideRead() throws Exception {
        final Policy importing = Policy.newBuilder(IMPORTING_ID)
                .forLabel("VIEWER")
                .setSubject(VIEWER)
                .setGrantedPermissions(POLICY_ROOT, Permission.READ, Permission.WRITE)
                .setImportable(ImportableType.NEVER)
                .build();
        final Policy nsRoot = Policy.newBuilder(NS_ROOT_ID)
                .forLabel("ADMIN")
                .setSubject(ADMIN)
                .setGrantedPermissions(POLICY_ROOT, Permission.READ, Permission.WRITE)
                .setImportable(ImportableType.NEVER)
                .forLabel("AUDIT")
                .setSubject(ADMIN)
                .setGrantedPermissions(THING_ROOT, Permission.READ)
                .setImportable(ImportableType.IMPLICIT)
                .build();

        final JsonObject filteredEntries = runResolvedView(importing,
                policyResolver(importing, nsRoot),
                namespacePoliciesConfigBinding(IMPORTING_NAMESPACE, NS_ROOT_ID));
        // Post-#2431 the ns-root entry's merged label is the rewritten nsimported-<rootId>-<originalLabel> form.
        final String auditLabel = PoliciesModelFactory.newNsImportedLabel(NS_ROOT_ID, "AUDIT").toString();
        assertThat(filteredEntries.contains(JsonPointer.of(auditLabel)))
                .as("namespace-root AUDIT entry must be hidden from caller without source-side READ")
                .isFalse();
        assertThat(filteredEntries.toString())
                .as("ADMIN subject must not leak via namespace-root entry")
                .doesNotContain(ADMIN_ID.toString());
    }

    /**
     * Customer-shaped 3-policy graph driven end-to-end through {@link PolicyCommandEnforcement#filterResponse}
     * for a resolved-view request: template defines per-resource access entries, an intermediate "main" policy
     * imports the template and uses local + import references to combine a manager subject with the template's
     * resources, and a leaf policy imports main with {@code transitiveImports=[template]} and no entries of its
     * own.
     *
     * <p>Verifies that the rebuilt response JSON contains main's per-resource access entries (with the
     * manager subject and template resources merged in via references) under the {@code imported-<mainId>-<label>}
     * prefix, that the EXPLICIT manager-only entry is not pulled into the leaf (leaf imports main with empty
     * entries list), and that none of these entries are dropped by the source-side READ filter — the viewer
     * has source-side READ on main via an IMPLICIT VIEWER entry that grants {@code policy:/ READ} to the
     * caller subject, and on the template via a non-importable VIEWER entry.</p>
     */
    @Test
    public void resolvedViewMergesTransitiveImportAndReferencesEndToEnd() throws Exception {
        final PolicyId leafId = IMPORTING_ID;
        final PolicyId mainId = PolicyId.of("test.nsleak", "main");
        final PolicyId templateId = PolicyId.of("test.nsleak", "template");

        final Label viewerLabel = Label.of("VIEWER");
        final Label managerLabel = Label.of("MANAGER");
        final Label roomAccessLabel = Label.of("ROOM_ACCESS");
        final Label buildingAccessLabel = Label.of("BUILDING_ACCESS");

        final ResourceKey roomThing = ResourceKey.newInstance("thing", JsonPointer.of("features/room"));
        final ResourceKey roomInbox = ResourceKey.newInstance("message", JsonPointer.of("features/room/inbox"));
        final ResourceKey buildingThing = ResourceKey.newInstance("thing", JsonPointer.of("features/building"));

        // --- template: resource-bearing entries, no subjects, allowedAdditions=[SUBJECTS]. ---
        final PolicyEntry templateRoom = PoliciesModelFactory.newPolicyEntry(roomAccessLabel,
                PoliciesModelFactory.emptySubjects(),
                Resources.newInstance(
                        Resource.newInstance(roomThing, EffectedPermissions.newInstance(
                                Permissions.newInstance(Permission.READ), Permissions.none())),
                        Resource.newInstance(roomInbox, EffectedPermissions.newInstance(
                                Permissions.newInstance(Permission.WRITE), Permissions.none()))),
                null, ImportableType.IMPLICIT,
                Collections.singleton(AllowedAddition.SUBJECTS), null);
        final PolicyEntry templateBuilding = PoliciesModelFactory.newPolicyEntry(buildingAccessLabel,
                PoliciesModelFactory.emptySubjects(),
                Resources.newInstance(
                        Resource.newInstance(buildingThing, EffectedPermissions.newInstance(
                                Permissions.newInstance(Permission.READ), Permissions.none()))),
                null, ImportableType.IMPLICIT,
                Collections.singleton(AllowedAddition.SUBJECTS), null);
        final Policy template = PoliciesModelFactory.newPolicyBuilder(templateId)
                .set(templateRoom)
                .set(templateBuilding)
                .set(PoliciesModelFactory.newPolicyEntry(viewerLabel, Subjects.newInstance(VIEWER),
                        Resources.newInstance(Resource.newInstance(POLICY_ROOT, EffectedPermissions.newInstance(
                                Permissions.newInstance(Permission.READ), Permissions.none()))),
                        ImportableType.NEVER))
                .build();

        // --- main: imports template; carries the manager subject in an EXPLICIT-only entry (not pulled
        //     into the leaf), per-resource IMPLICIT entries with references only, plus an IMPLICIT VIEWER
        //     entry granting the caller policy:/ READ so the source-side READ check passes for every entry. ---
        final SubjectId managerSubjectId = SubjectId.newInstance(SubjectIssuer.GOOGLE, "manager");
        final PolicyEntry mainViewer = PoliciesModelFactory.newPolicyEntry(viewerLabel,
                Subjects.newInstance(Subject.newInstance(VIEWER_ID)),
                Resources.newInstance(Resource.newInstance(POLICY_ROOT, EffectedPermissions.newInstance(
                        Permissions.newInstance(Permission.READ), Permissions.none()))),
                ImportableType.IMPLICIT);
        final PolicyEntry mainManager = PoliciesModelFactory.newPolicyEntry(managerLabel,
                Subjects.newInstance(Subject.newInstance(managerSubjectId)),
                PoliciesModelFactory.emptyResources(),
                ImportableType.EXPLICIT);
        final List<EntryReference> roomRefs = Arrays.asList(
                PoliciesModelFactory.newLocalEntryReference(managerLabel),
                PoliciesModelFactory.newEntryReference(templateId, roomAccessLabel));
        final List<EntryReference> buildingRefs = Arrays.asList(
                PoliciesModelFactory.newLocalEntryReference(managerLabel),
                PoliciesModelFactory.newEntryReference(templateId, buildingAccessLabel));
        final PolicyEntry mainRoom = PoliciesModelFactory.newPolicyEntry(roomAccessLabel,
                PoliciesModelFactory.emptySubjects(),
                PoliciesModelFactory.emptyResources(),
                null, ImportableType.IMPLICIT, null, roomRefs);
        final PolicyEntry mainBuilding = PoliciesModelFactory.newPolicyEntry(buildingAccessLabel,
                PoliciesModelFactory.emptySubjects(),
                PoliciesModelFactory.emptyResources(),
                null, ImportableType.IMPLICIT, null, buildingRefs);
        final Policy main = PoliciesModelFactory.newPolicyBuilder(mainId)
                .set(mainViewer)
                .set(mainManager)
                .set(mainRoom)
                .set(mainBuilding)
                .setPolicyImports(PolicyImports.newInstance(PoliciesModelFactory.newPolicyImport(
                        templateId, (EffectedImports) null)))
                .build();

        // --- leaf: imports main with empty entries list + transitiveImports=[template], no own entries. ---
        final EffectedImports leafImport = PoliciesModelFactory.newEffectedImportedLabels(
                Collections.emptyList(), Collections.singletonList(templateId));
        final Policy leaf = PoliciesModelFactory.newPolicyBuilder(leafId)
                .setPolicyImports(PolicyImports.newInstance(
                        PoliciesModelFactory.newPolicyImport(mainId, leafImport)))
                .build();

        final JsonObject filteredEntries = runResolvedView(leaf,
                policyResolver(leaf, main, template), emptyNamespacePoliciesConfig());

        // Per-resource entries from main appear under imported-<mainId>-<label> with references resolved:
        // manager's subject from the local reference + template's resources from the import reference.
        // Resource keys ("thing:/features/room") contain slashes that JsonPointer interprets as path
        // separators, so navigate level by level via getField rather than dotted pointer paths.
        final String mainPrefixedRoom = "imported-" + mainId + "-" + roomAccessLabel;
        assertThat(filteredEntries.getField(mainPrefixedRoom))
                .as("resolved leaf must expose main's ROOM_ACCESS under the imported-<mainId>- prefix")
                .isPresent();
        final JsonObject roomEntry = filteredEntries.getField(mainPrefixedRoom)
                .orElseThrow().getValue().asObject();
        final JsonObject roomSubjects = roomEntry.getField("subjects").orElseThrow().getValue().asObject();
        assertThat(roomSubjects.getField(managerSubjectId.toString()))
                .as("ROOM_ACCESS subject must be merged in from the local reference to MANAGER")
                .isPresent();
        // Resource keys carry '/' (e.g. "thing:/features/room"), which both getValue() and getField()
        // would parse as JsonPointer separators, so check membership via the literal key list instead.
        final List<String> roomResourceKeys = roomEntry.getField("resources").orElseThrow().getValue().asObject()
                .getKeys().stream().map(JsonKey::toString).toList();
        assertThat(roomResourceKeys)
                .as("ROOM_ACCESS must inherit template's resources")
                .contains("thing:/features/room", "message:/features/room/inbox");

        final String mainPrefixedBuilding = "imported-" + mainId + "-" + buildingAccessLabel;
        final JsonObject buildingEntry = filteredEntries.getField(mainPrefixedBuilding)
                .orElseThrow().getValue().asObject();
        final JsonObject buildingSubjects = buildingEntry.getField("subjects").orElseThrow().getValue().asObject();
        assertThat(buildingSubjects.getField(managerSubjectId.toString())).isPresent();
        final List<String> buildingResourceKeys = buildingEntry.getField("resources").orElseThrow().getValue()
                .asObject().getKeys().stream().map(JsonKey::toString).toList();
        assertThat(buildingResourceKeys).contains("thing:/features/building");

        // Bare template entries land transitively under imported-<mainId>-imported-<templateId>-<label>.
        // They carry the template's resources but no subjects (no contribution to enforcement).
        final String mainPrefixedTemplateRoom = "imported-" + mainId + "-imported-" + templateId
                + "-" + roomAccessLabel;
        assertThat(filteredEntries.getField(mainPrefixedTemplateRoom))
                .as("template's ROOM_ACCESS must be present as a transitive nested-prefix entry")
                .isPresent();

        // The EXPLICIT MANAGER entry is not selected (leaf's import has entries:[]), so it must not appear.
        final String mainPrefixedManager = "imported-" + mainId + "-" + managerLabel;
        assertThat(filteredEntries.getField(mainPrefixedManager))
                .as("EXPLICIT MANAGER entry must not leak through implicit-only import")
                .isNotPresent();

        // Source-side READ filter must NOT have dropped the imported entries — the viewer has READ on
        // policy:/ via main's VIEWER entry, which grants the source-side READ view on every entry in main.
        assertThat(filteredEntries.toString())
                .as("manager subject must be exposed because viewer has source-side READ on main")
                .contains(managerSubjectId.toString());
    }

    /**
     * Regression test for the production symptom captured in {@code /tmp/cit-rg-resolved-{before,after}.json}:
     * a leaf policy with seven imports — one of which uses {@code transitiveImports} into a "main" policy that
     * holds the manager subject in an {@code importable=explicit} entry and exposes resources only via
     * {@code importable=implicit} entries with local + import {@code references} — was returning a resolved
     * view that contained entries from six of the seven imports but was missing every entry contributed by the
     * {@code main} import.
     *
     * <p>Root cause: {@link PolicyCommandEnforcement#resolveSourceEnforcer} built each source enforcer with
     * {@link PolicyEnforcer#withResolvedImports} — without namespace-root policies. The source-side READ filter
     * inside {@link PolicyCommandEnforcement#mergeAndRestrictToSourceView} therefore evaluated the caller's
     * {@code policy:/entries/&lt;label&gt;} READ against the source's own subjects only. A caller whose READ on
     * main comes solely from the operator-configured namespace-root (e.g. a global devops admin) failed
     * the source-side READ check for every entry in main, and every {@code imported-&lt;mainId&gt;-…} entry was
     * stripped. Fix: source enforcers are now built with
     * {@link PolicyEnforcer#withResolvedImportsAndNamespacePolicies} so namespace-root subjects participate in
     * the source-side READ evaluation the same way they do in the importing-policy evaluation. The two existing
     * tests in this class pin the security invariant — a caller with no legitimate path to the source still
     * gets the entries dropped.</p>
     */
    @Test
    public void resolvedViewExposesImportedEntriesWhenCallerHasReadOnSourceViaNamespaceRoot() throws Exception {
        // Caller has no direct subject in 'main'; their access on main comes only from the namespace-root policy.
        // The leafId reused from IMPORTING_ID stays in the same "test.nsleak" namespace as main, so both are
        // covered by the same namespace-root binding below.
        final PolicyId leafId = IMPORTING_ID;
        final PolicyId mainId = PolicyId.of("test.nsleak", "main");
        final PolicyId templateId = PolicyId.of("test.nsleak", "template");
        final PolicyId nsRootId = PolicyId.of("global", "admin-access");

        final Label managerLabel = Label.of("MANAGER");
        final Label roomAccessLabel = Label.of("ROOM_ACCESS");
        final Label devopsLabel = Label.of("DEVOPS_ADMIN");
        final ResourceKey roomThing = ResourceKey.newInstance("thing", JsonPointer.of("features/room"));

        // --- namespace-root policy: grants the caller policy:/ READ+WRITE across the namespace. ---
        final SubjectId devopsId = SubjectId.newInstance(SubjectIssuer.GOOGLE, "devops-admin");
        final Policy nsRoot = Policy.newBuilder(nsRootId)
                .forLabel(devopsLabel)
                .setSubject(Subject.newInstance(devopsId))
                .setGrantedPermissions(POLICY_ROOT, Permission.READ, Permission.WRITE)
                .setGrantedPermissions(THING_ROOT, Permission.READ, Permission.WRITE)
                .setImportable(ImportableType.IMPLICIT)
                .build();

        // --- template: IMPLICIT access entry with resources, no subjects, allowedAdditions=[SUBJECTS]. ---
        final PolicyEntry templateRoom = PoliciesModelFactory.newPolicyEntry(roomAccessLabel,
                PoliciesModelFactory.emptySubjects(),
                Resources.newInstance(Resource.newInstance(roomThing, EffectedPermissions.newInstance(
                        Permissions.newInstance(Permission.READ), Permissions.none()))),
                null, ImportableType.IMPLICIT,
                Collections.singleton(AllowedAddition.SUBJECTS), null);
        final Policy template = PoliciesModelFactory.newPolicyBuilder(templateId)
                .set(templateRoom)
                .build();

        // --- main: imports template; manager subject lives in an EXPLICIT entry (never pulled into leaf via
        //     entries:[], but referenced locally by ROOM_ACCESS); resource access lives in an IMPLICIT entry
        //     with no own subjects/resources and only references. Crucially, NO entry in main grants the caller
        //     any policy:/ permission — the caller's source-side READ depends entirely on the namespace-root
        //     policy that the current resolveSourceEnforcer fails to merge in. ---
        final SubjectId managerId = SubjectId.newInstance(SubjectIssuer.GOOGLE, "manager");
        final PolicyEntry mainManager = PoliciesModelFactory.newPolicyEntry(managerLabel,
                Subjects.newInstance(Subject.newInstance(managerId)),
                PoliciesModelFactory.emptyResources(),
                ImportableType.EXPLICIT);
        final List<EntryReference> roomRefs = Arrays.asList(
                PoliciesModelFactory.newLocalEntryReference(managerLabel),
                PoliciesModelFactory.newEntryReference(templateId, roomAccessLabel));
        final PolicyEntry mainRoom = PoliciesModelFactory.newPolicyEntry(roomAccessLabel,
                PoliciesModelFactory.emptySubjects(),
                PoliciesModelFactory.emptyResources(),
                null, ImportableType.IMPLICIT, null, roomRefs);
        final Policy main = PoliciesModelFactory.newPolicyBuilder(mainId)
                .set(mainManager)
                .set(mainRoom)
                .setPolicyImports(PolicyImports.newInstance(PoliciesModelFactory.newPolicyImport(
                        templateId, (EffectedImports) null)))
                .build();

        // --- leaf: imports main with empty entries list + transitiveImports=[template], no own entries.
        //     The caller's only avenue to READ leaf is via the namespace-root binding configured below. ---
        final EffectedImports leafImport = PoliciesModelFactory.newEffectedImportedLabels(
                Collections.emptyList(), Collections.singletonList(templateId));
        final Policy leaf = PoliciesModelFactory.newPolicyBuilder(leafId)
                .setPolicyImports(PolicyImports.newInstance(
                        PoliciesModelFactory.newPolicyImport(mainId, leafImport)))
                .build();

        // --- Call as devops admin; bind the namespace test.nsleak to the namespace-root policy so the caller
        //     gets policy:/ READ+WRITE in leaf via the merged namespace entries. ---
        final DittoHeaders devopsHeaders = DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationContext.newInstance(DittoAuthorizationContextType.UNSPECIFIED,
                        AuthorizationSubject.newInstance(devopsId)))
                .putHeader(DittoHeaderDefinition.POLICY_VIEW.getKey(), "resolved")
                .correlationId("ns-admin-source-side-read-bug")
                .build();
        final Function<PolicyId, CompletionStage<Optional<Policy>>> resolver =
                policyResolver(leaf, main, template, nsRoot);
        final NamespacePoliciesConfig nsConfig =
                namespacePoliciesConfigBinding("test.nsleak", nsRootId);
        final PolicyCommandEnforcement enforcement = new PolicyCommandEnforcement(resolver, nsConfig);
        final PolicyEnforcer importingEnforcer = PolicyEnforcer
                .withResolvedImportsAndNamespacePolicies(leaf, resolver, nsConfig)
                .toCompletableFuture().get();
        final RetrievePolicyResponse rawResponse = RetrievePolicyResponse.of(leafId, leaf.toJson(), devopsHeaders);

        final PolicyCommandResponse<?> filtered = enforcement.filterResponse(rawResponse, importingEnforcer)
                .toCompletableFuture().get();
        final JsonObject filteredEntries = ((RetrievePolicyResponse) filtered).getEntity()
                .asObject().getValue("entries").orElseThrow().asObject();

        // The namespace-root entry must appear (the caller can read leaf at all only via this entry).
        final String nsImportedDevops = "nsimported-" + nsRootId + "-" + devopsLabel;
        assertThat(filteredEntries.getField(nsImportedDevops))
                .as("namespace-root admin entry must be exposed in the resolved view")
                .isPresent();

        // EXPECTED (currently failing): main's IMPLICIT ROOM_ACCESS — with manager subject merged from the local
        // reference and template's resource merged from the import reference — must appear in the resolved view.
        // ACTUAL: stripped, because resolveSourceEnforcer builds main without namespace-policy merge so the caller's
        // namespace-root-granted READ is invisible to the source-side READ check.
        final String mainPrefixedRoom = "imported-" + mainId + "-" + roomAccessLabel;
        assertThat(filteredEntries.getField(mainPrefixedRoom))
                .as("main's IMPLICIT ROOM_ACCESS must be exposed — caller has READ on every policy in the " +
                        "namespace via the namespace-root admin entry, so the source-side READ filter " +
                        "must NOT drop main's contributed entries")
                .isPresent();
        final JsonObject roomEntry = filteredEntries.getField(mainPrefixedRoom)
                .orElseThrow().getValue().asObject();
        final JsonObject roomSubjects = roomEntry.getField("subjects").orElseThrow().getValue().asObject();
        assertThat(roomSubjects.getField(managerId.toString()))
                .as("manager subject must be merged in from main's local reference to MANAGER")
                .isPresent();
        final List<String> roomResourceKeys = roomEntry.getField("resources").orElseThrow().getValue().asObject()
                .getKeys().stream().map(JsonKey::toString).toList();
        assertThat(roomResourceKeys)
                .as("template's resource must be merged in via the import reference")
                .contains("thing:/features/room");
    }

    /**
     * VIEWER owns the importing policy but may only read the {@code subjects} of SECRET in the declared-import
     * source. The imported SECRET entry must be restricted to exactly what a direct read of the source returns,
     * instead of being disclosed completely because VIEWER has READ on {@code policy:/} of the importing policy.
     */
    @Test
    public void resolvedViewRestrictsImportedEntryToPartialReadGrantInSource() throws Exception {
        final Policy importing = importingPolicy(true);
        final Policy declaredSource = sourcePolicyWithViewerAccess(DECLARED_SOURCE_ID,
                Resource.newInstance(PoliciesResourceType.policyResource("/entries/SECRET/subjects"),
                        EffectedPermissions.newInstance(Permissions.newInstance(Permission.READ),
                                Permissions.none())));
        final Function<PolicyId, CompletionStage<Optional<Policy>>> resolver =
                policyResolver(importing, declaredSource);

        final JsonObject filteredEntries = runResolvedView(importing, resolver, emptyNamespacePoliciesConfig());

        final JsonObject importedSecret = getEntry(filteredEntries, "imported-" + DECLARED_SOURCE_ID + "-SECRET");
        assertThat(importedSecret.getKeys()).containsExactly(JsonKey.of("subjects"));
        assertThat(importedSecret).isEqualTo(
                directReadOfEntry(declaredSource, "SECRET", resolver, emptyNamespacePoliciesConfig()));
        assertThat(filteredEntries.getValue(JsonKey.of("VIEWER")))
                .as("own entries of the importing policy are not restricted by the source")
                .contains(importing.getEntryFor("VIEWER").orElseThrow().toJson());
    }

    @Test
    public void resolvedViewDropsImportedEntryReadableOnlyThroughSourceEntryForNamespaceOfImportingPolicy()
            throws Exception {

        final JsonObject filteredEntries = runResolvedViewWithSourceInOtherNamespace(IMPORTING_NAMESPACE);

        assertThat(filteredEntries.contains(JsonPointer.of("imported-" + OTHER_NAMESPACE_SOURCE_ID + "-SECRET")))
                .as("VIEWER may not read the source, as its only grant there is not for the namespace of the source")
                .isFalse();
        assertThat(filteredEntries.contains(JsonPointer.of("VIEWER"))).isTrue();
    }

    @Test
    public void resolvedViewKeepsImportedEntryReadableThroughSourceEntryForNamespaceOfSource() throws Exception {
        final JsonObject filteredEntries =
                runResolvedViewWithSourceInOtherNamespace(OTHER_NAMESPACE_SOURCE_ID.getNamespace());

        assertThat(filteredEntries.contains(JsonPointer.of("imported-" + OTHER_NAMESPACE_SOURCE_ID + "-SECRET")))
                .isTrue();
    }

    private static JsonObject runResolvedViewWithSourceInOtherNamespace(final String namespaceOfViewerAccess)
            throws Exception {

        final Policy importing = importingPolicy(false).toBuilder()
                .setPolicyImports(importOf(OTHER_NAMESPACE_SOURCE_ID))
                .build();
        final Policy source = sourcePolicyWithViewerAccess(OTHER_NAMESPACE_SOURCE_ID,
                Resource.newInstance(POLICY_ROOT, EffectedPermissions.newInstance(
                        Permissions.newInstance(Permission.READ), Permissions.none())))
                .setNamespacesFor("VIEWER_ACCESS", List.of(namespaceOfViewerAccess));

        return runResolvedView(importing, policyResolver(importing, source), emptyNamespacePoliciesConfig());
    }

    /**
     * VIEWER may read the whole declared-import source except the {@code resources} of SECRET, which are revoked.
     * The revoke must also apply to the imported SECRET entry in the resolved view.
     */
    @Test
    public void resolvedViewRestrictsImportedEntryToRevokedReadInSource() throws Exception {
        final Policy importing = importingPolicy(true);
        final Policy declaredSource = sourcePolicyWithViewerAccess(DECLARED_SOURCE_ID,
                Resource.newInstance(POLICY_ROOT, EffectedPermissions.newInstance(
                        Permissions.newInstance(Permission.READ), Permissions.none())),
                Resource.newInstance(PoliciesResourceType.policyResource("/entries/SECRET/resources"),
                        EffectedPermissions.newInstance(Permissions.none(),
                                Permissions.newInstance(Permission.READ))));
        final Function<PolicyId, CompletionStage<Optional<Policy>>> resolver =
                policyResolver(importing, declaredSource);

        final JsonObject filteredEntries = runResolvedView(importing, resolver, emptyNamespacePoliciesConfig());

        final JsonObject importedSecret = getEntry(filteredEntries, "imported-" + DECLARED_SOURCE_ID + "-SECRET");
        assertThat(importedSecret.contains(JsonKey.of("resources")))
                .as("revoked resources of SECRET must not be disclosed")
                .isFalse();
        assertThat(importedSecret.contains(JsonKey.of("subjects"))).isTrue();
        assertThat(importedSecret).isEqualTo(
                directReadOfEntry(declaredSource, "SECRET", resolver, emptyNamespacePoliciesConfig()));
    }

    /**
     * Same as {@link #resolvedViewRestrictsImportedEntryToPartialReadGrantInSource()} for an entry contributed by
     * a namespace-root policy instead of a declared import.
     */
    @Test
    public void resolvedViewRestrictsNamespaceRootEntryToPartialReadGrantInSource() throws Exception {
        final Policy importing = importingPolicy(false);
        final Policy nsRoot = sourcePolicyWithViewerAccess(NS_ROOT_ID,
                Resource.newInstance(PoliciesResourceType.policyResource("/entries/SECRET/subjects"),
                        EffectedPermissions.newInstance(Permissions.newInstance(Permission.READ),
                                Permissions.none())));
        final Function<PolicyId, CompletionStage<Optional<Policy>>> resolver = policyResolver(importing, nsRoot);
        final NamespacePoliciesConfig nsConfig = namespacePoliciesConfigBinding(IMPORTING_NAMESPACE, NS_ROOT_ID);

        final JsonObject filteredEntries = runResolvedView(importing, resolver, nsConfig);

        final JsonObject nsImportedSecret = getEntry(filteredEntries,
                PoliciesModelFactory.newNsImportedLabel(NS_ROOT_ID, "SECRET").toString());
        assertThat(nsImportedSecret.getKeys()).containsExactly(JsonKey.of("subjects"));
        assertThat(nsImportedSecret).isEqualTo(directReadOfEntry(nsRoot, "SECRET", resolver, nsConfig));
    }

    /**
     * VIEWER has READ only on a path below SECRET which does not exist in the entry. Nothing of the entry is
     * readable, so the imported entry must be dropped completely, not shown as an empty object revealing its label.
     */
    @Test
    public void resolvedViewDropsImportedEntryWithoutReadableField() throws Exception {
        final Policy importing = importingPolicy(true);
        final Policy declaredSource = sourcePolicyWithViewerAccess(DECLARED_SOURCE_ID,
                Resource.newInstance(PoliciesResourceType.policyResource("/entries/SECRET/nonexistent"),
                        EffectedPermissions.newInstance(Permissions.newInstance(Permission.READ),
                                Permissions.none())));

        final JsonObject filteredEntries = runResolvedView(importing,
                policyResolver(importing, declaredSource), emptyNamespacePoliciesConfig());

        assertThat(filteredEntries.contains(JsonKey.of("imported-" + DECLARED_SOURCE_ID + "-SECRET")))
                .as("imported SECRET entry without any readable field must be dropped")
                .isFalse();
        assertThat(filteredEntries.toString()).doesNotContain(ADMIN_ID.toString());
    }

    /**
     * A {@code fields} selector pointing directly to the non-readable part of an imported entry must not bypass the
     * source-side view.
     */
    @Test
    public void resolvedViewFieldsSelectorDoesNotBypassSourceView() throws Exception {
        final Policy importing = importingPolicy(true);
        final Policy declaredSource = sourcePolicyWithViewerAccess(DECLARED_SOURCE_ID,
                Resource.newInstance(PoliciesResourceType.policyResource("/entries/SECRET/subjects"),
                        EffectedPermissions.newInstance(Permissions.newInstance(Permission.READ),
                                Permissions.none())));
        final String secretLabel = "imported-" + DECLARED_SOURCE_ID + "-SECRET";
        final DittoHeaders headersWithFields = RESOLVED_VIEW_HEADERS.toBuilder()
                .putHeader(DittoHeaderDefinition.POLICY_VIEW_FIELDS_SELECTOR.getKey(),
                        "entries/" + secretLabel + "/resources")
                .build();

        final JsonObject entity = runResolvedViewEntity(importing, policyResolver(importing, declaredSource),
                emptyNamespacePoliciesConfig(), headersWithFields);

        assertThat(entity.getValue(JsonPointer.of("entries").addLeaf(JsonKey.of(secretLabel))
                .addLeaf(JsonKey.of("resources"))))
                .as("resources of SECRET must not be returned via a fields selector")
                .isEmpty();
        assertThat(entity.toString()).doesNotContain("thing:/");
    }

    /**
     * The importing policy imports an intermediate policy with {@code transitiveImports} of the source. The caller
     * may read the intermediate policy completely, but the resources of SECRET are revoked in the source. The
     * transitively imported SECRET entry must not disclose them.
     */
    @Test
    public void resolvedViewRestrictsTransitivelyImportedEntryToSource() throws Exception {
        final Policy source = sourcePolicyWithRevokedSecretResources(DECLARED_SOURCE_ID);
        final Policy intermediate = viewerReadablePolicy(INTERMEDIATE_ID, importOf(DECLARED_SOURCE_ID));
        final Policy importing = viewerReadablePolicy(IMPORTING_ID, PolicyImports.newInstance(
                PoliciesModelFactory.newPolicyImport(INTERMEDIATE_ID, PoliciesModelFactory.newEffectedImportedLabels(
                        Collections.emptyList(), Collections.singletonList(DECLARED_SOURCE_ID)))));

        final JsonObject filteredEntries = runResolvedView(importing,
                policyResolver(importing, intermediate, source), emptyNamespacePoliciesConfig());

        final JsonObject transitiveSecret = getEntry(filteredEntries,
                "imported-" + INTERMEDIATE_ID + "-imported-" + DECLARED_SOURCE_ID + "-SECRET");
        assertThat(transitiveSecret.contains(JsonKey.of("subjects"))).isTrue();
        assertNoResources(transitiveSecret);
    }

    /**
     * A namespace-root policy imports the source. The caller may read the namespace-root policy completely, but the
     * resources of SECRET are revoked in the source. The SECRET entry contributed via the namespace-root policy
     * must not disclose them.
     */
    @Test
    public void resolvedViewRestrictsImportsOfNamespaceRootToSource() throws Exception {
        final Policy source = sourcePolicyWithRevokedSecretResources(DECLARED_SOURCE_ID);
        final Policy nsRoot = Policy.newBuilder(NS_ROOT_ID)
                .forLabel("VIEWER")
                .setSubject(VIEWER)
                .setGrantedPermissions(POLICY_ROOT, Permission.READ)
                .setImportable(ImportableType.NEVER)
                .setPolicyImports(importOf(DECLARED_SOURCE_ID))
                .build();
        final Policy importing = importingPolicy(false);

        final JsonObject filteredEntries = runResolvedView(importing, policyResolver(importing, nsRoot, source),
                namespacePoliciesConfigBinding(IMPORTING_NAMESPACE, NS_ROOT_ID));

        final JsonObject secretViaNsRoot = getEntry(filteredEntries, PoliciesModelFactory.newNsImportedLabel(
                NS_ROOT_ID, "imported-" + DECLARED_SOURCE_ID + "-SECRET").toString());
        assertThat(secretViaNsRoot.contains(JsonKey.of("subjects"))).isTrue();
        assertNoResources(secretViaNsRoot);
    }

    /**
     * An own entry of the importing policy references SECRET of the source. Resolving the reference must only copy
     * the content of SECRET the caller may read in the source.
     */
    @Test
    public void resolvedViewRestrictsContentCopiedByReferencesToSource() throws Exception {
        final Policy source = sourcePolicyWithRevokedSecretResources(DECLARED_SOURCE_ID);
        final SubjectId localSubjectId = SubjectId.newInstance(SubjectIssuer.GOOGLE, "local");
        final Policy importing = importingPolicy(true)
                .setEntry(PoliciesModelFactory.newPolicyEntry(Label.of("LOCAL"),
                        Subjects.newInstance(Subject.newInstance(localSubjectId)),
                        PoliciesModelFactory.emptyResources(), null, ImportableType.NEVER, null,
                        Collections.singletonList(
                                PoliciesModelFactory.newEntryReference(DECLARED_SOURCE_ID, Label.of("SECRET")))));

        final JsonObject filteredEntries = runResolvedView(importing, policyResolver(importing, source),
                emptyNamespacePoliciesConfig());

        final JsonObject local = getEntry(filteredEntries, "LOCAL");
        assertThat(local.getValue(JsonKey.of("subjects")).map(JsonValue::asObject).orElseThrow().getKeys())
                .as("own subject and the readable subject of SECRET are kept")
                .containsExactlyInAnyOrder(JsonKey.of(localSubjectId), JsonKey.of(ADMIN_ID));
        assertNoResources(local);
        assertNoResources(getEntry(filteredEntries, "imported-" + DECLARED_SOURCE_ID + "-SECRET"));
    }

    /**
     * An entry of an imported policy references SECRET of the source the imported policy imports. The caller may
     * read the imported policy completely, but the resources of SECRET are revoked in the source. The referencing
     * entry must not carry them into the resolved view.
     */
    @Test
    public void resolvedViewRestrictsContentCopiedByReferencesWithinImportedPolicy() throws Exception {
        final Policy source = sourcePolicyWithRevokedSecretResources(DECLARED_SOURCE_ID);
        final Policy intermediate = viewerReadablePolicy(INTERMEDIATE_ID, importOf(DECLARED_SOURCE_ID))
                .setEntry(PoliciesModelFactory.newPolicyEntry(Label.of("ACCESS"),
                        PoliciesModelFactory.emptySubjects(), PoliciesModelFactory.emptyResources(), null,
                        ImportableType.IMPLICIT, null, Collections.singletonList(
                                PoliciesModelFactory.newEntryReference(DECLARED_SOURCE_ID, Label.of("SECRET")))));
        final Policy importing = viewerReadablePolicy(IMPORTING_ID, PolicyImports.newInstance(
                PoliciesModelFactory.newPolicyImport(INTERMEDIATE_ID, PoliciesModelFactory.newEffectedImportedLabels(
                        Collections.emptyList(), Collections.singletonList(DECLARED_SOURCE_ID)))));

        final JsonObject filteredEntries = runResolvedView(importing,
                policyResolver(importing, intermediate, source), emptyNamespacePoliciesConfig());

        final JsonObject access = getEntry(filteredEntries, "imported-" + INTERMEDIATE_ID + "-ACCESS");
        assertThat(access.toString()).contains(ADMIN_ID.toString());
        assertNoResources(access);
    }

    /**
     * Every policy is loaded only once per resolved view, so a source which is not found cannot contribute entries
     * which are then not restricted because the source is not found for the source-side view.
     */
    @Test
    public void resolvedViewLoadsSourceOnlyOnceAndOmitsItIfNotFound() throws Exception {
        final Policy source = sourcePolicyWithRevokedSecretResources(DECLARED_SOURCE_ID);
        final Policy importing = importingPolicy(true);
        final Function<PolicyId, CompletionStage<Optional<Policy>>> stableResolver =
                policyResolver(importing, source);
        final AtomicInteger sourceLookups = new AtomicInteger();
        final Function<PolicyId, CompletionStage<Optional<Policy>>> resolverMissingSourceOnce = id -> {
            if (DECLARED_SOURCE_ID.equals(id) && sourceLookups.incrementAndGet() == 1) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            return stableResolver.apply(id);
        };
        final PolicyEnforcer importingEnforcer = PolicyEnforcer
                .withResolvedImportsAndNamespacePolicies(importing, stableResolver, emptyNamespacePoliciesConfig())
                .toCompletableFuture().get();

        final PolicyCommandResponse<?> filtered =
                new PolicyCommandEnforcement(resolverMissingSourceOnce, emptyNamespacePoliciesConfig())
                        .filterResponse(RetrievePolicyResponse.of(IMPORTING_ID, importing.toJson(),
                                RESOLVED_VIEW_HEADERS), importingEnforcer)
                        .toCompletableFuture().get();

        assertThat(sourceLookups).hasValue(1);
        final JsonObject filteredEntries = ((RetrievePolicyResponse) filtered).getEntity().asObject()
                .getValue("entries").orElseThrow().asObject();
        assertThat(filteredEntries.contains(JsonKey.of("imported-" + DECLARED_SOURCE_ID + "-SECRET"))).isFalse();
        assertThat(filteredEntries.toString()).doesNotContain(ADMIN_ID.toString());
    }

    /**
     * An EXPLICIT importable entry which is not selected by the import must not appear in the resolved view, even
     * if the caller may read it in the source.
     */
    @Test
    public void resolvedViewOmitsUnselectedExplicitEntry() throws Exception {
        final Policy source = Policy.newBuilder(DECLARED_SOURCE_ID)
                .forLabel("VIEWER_ACCESS")
                .setSubject(VIEWER)
                .setGrantedPermissions(POLICY_ROOT, Permission.READ)
                .setImportable(ImportableType.NEVER)
                .forLabel("SECRET")
                .setSubject(ADMIN)
                .setGrantedPermissions(THING_ROOT, Permission.READ)
                .setImportable(ImportableType.EXPLICIT)
                .build();
        final Policy importing = importingPolicy(true);

        final JsonObject filteredEntries = runResolvedView(importing, policyResolver(importing, source),
                emptyNamespacePoliciesConfig());

        assertThat(filteredEntries.contains(JsonKey.of("imported-" + DECLARED_SOURCE_ID + "-SECRET"))).isFalse();
        assertThat(filteredEntries.toString()).doesNotContain(ADMIN_ID.toString());
    }

    /**
     * An own entry of the requested policy references another own entry, whose resources the caller may not read.
     * Resolving the local reference must not copy them into the referencing entry.
     */
    @Test
    public void resolvedViewRestrictsContentCopiedByLocalReferences() throws Exception {
        final SubjectId localSubjectId = SubjectId.newInstance(SubjectIssuer.GOOGLE, "local");
        final Policy importing = Policy.newBuilder(IMPORTING_ID)
                .forLabel("VIEWER")
                .setSubject(VIEWER)
                .setGrantedPermissions(POLICY_ROOT, Permission.READ)
                .setRevokedPermissions(PoliciesResourceType.policyResource("/entries/HIDDEN/resources"),
                        Permission.READ)
                .setImportable(ImportableType.NEVER)
                .forLabel("HIDDEN")
                .setSubject(ADMIN)
                .setGrantedPermissions(THING_ROOT, Permission.READ, Permission.WRITE)
                .setImportable(ImportableType.IMPLICIT)
                .build()
                .setEntry(PoliciesModelFactory.newPolicyEntry(Label.of("LOCAL"),
                        Subjects.newInstance(Subject.newInstance(localSubjectId)),
                        PoliciesModelFactory.emptyResources(), null, ImportableType.NEVER, null,
                        Collections.singletonList(PoliciesModelFactory.newLocalEntryReference(Label.of("HIDDEN")))));

        final JsonObject filteredEntries = runResolvedView(importing, policyResolver(importing),
                emptyNamespacePoliciesConfig());

        final JsonObject local = getEntry(filteredEntries, "LOCAL");
        assertThat(local.getValue(JsonKey.of("subjects")).map(JsonValue::asObject).orElseThrow().getKeys())
                .as("own subject and the readable subject of HIDDEN are kept")
                .containsExactlyInAnyOrder(JsonKey.of(localSubjectId), JsonKey.of(ADMIN_ID));
        assertNoResources(local);
        assertNoResources(getEntry(filteredEntries, "HIDDEN"));
    }

    /**
     * Own entries without {@code references} contain no content of other entries; the resolved view must return them
     * exactly as the original view does, also when the caller may read only parts of a subject.
     */
    @Test
    public void resolvedViewKeepsOwnEntriesWithoutReferencesAsInOriginalView() throws Exception {
        final Policy importing = Policy.newBuilder(IMPORTING_ID)
                .forLabel("VIEWER")
                .setSubject(VIEWER)
                .setGrantedPermissions(POLICY_ROOT, Permission.READ)
                .setRevokedPermissions(PoliciesResourceType.policyResource("/entries/OWN/subjects/" + ADMIN_ID +
                        "/type"), Permission.READ)
                .setImportable(ImportableType.NEVER)
                .forLabel("OWN")
                .setSubject(ADMIN)
                .setGrantedPermissions(THING_ROOT, Permission.READ)
                .setImportable(ImportableType.NEVER)
                .build();
        final Function<PolicyId, CompletionStage<Optional<Policy>>> resolver = policyResolver(importing);
        final PolicyEnforcer enforcer = PolicyEnforcer
                .withResolvedImportsAndNamespacePolicies(importing, resolver, emptyNamespacePoliciesConfig())
                .toCompletableFuture().get();
        final DittoHeaders originalViewHeaders = RESOLVED_VIEW_HEADERS.toBuilder()
                .removeHeader(DittoHeaderDefinition.POLICY_VIEW.getKey())
                .build();
        final PolicyCommandResponse<?> originalView =
                new PolicyCommandEnforcement(resolver, emptyNamespacePoliciesConfig())
                        .filterResponse(RetrievePolicyResponse.of(IMPORTING_ID, importing.toJson(),
                                originalViewHeaders), enforcer)
                        .toCompletableFuture().get();
        final JsonObject originalEntries = ((RetrievePolicyResponse) originalView).getEntity().asObject()
                .getValue("entries").orElseThrow().asObject();

        final JsonObject filteredEntries = runResolvedView(importing, resolver, emptyNamespacePoliciesConfig());

        assertThat(getEntry(filteredEntries, "OWN")).isEqualTo(getEntry(originalEntries, "OWN"));
    }

    private static Policy viewerReadablePolicy(final PolicyId policyId, final PolicyImports policyImports) {
        return Policy.newBuilder(policyId)
                .forLabel("VIEWER")
                .setSubject(VIEWER)
                .setGrantedPermissions(POLICY_ROOT, Permission.READ)
                .setImportable(ImportableType.NEVER)
                .setPolicyImports(policyImports)
                .build();
    }

    private static PolicyImports importOf(final PolicyId importedPolicyId) {
        return PolicyImports.newInstance(PoliciesModelFactory.newPolicyImport(importedPolicyId,
                EffectedImports.newInstance(Collections.emptyList())));
    }

    /**
     * Creates a source policy in which VIEWER may read everything except the resources of the SECRET entry.
     */
    private static Policy sourcePolicyWithRevokedSecretResources(final PolicyId sourceId) {
        return sourcePolicyWithViewerAccess(sourceId,
                Resource.newInstance(POLICY_ROOT, EffectedPermissions.newInstance(
                        Permissions.newInstance(Permission.READ), Permissions.none())),
                Resource.newInstance(PoliciesResourceType.policyResource("/entries/SECRET/resources"),
                        EffectedPermissions.newInstance(Permissions.none(),
                                Permissions.newInstance(Permission.READ))));
    }

    private static void assertNoResources(final JsonObject entry) {
        assertThat(entry.getValue(JsonKey.of("resources")).map(JsonValue::asObject).orElseGet(JsonObject::empty))
                .as("entry must not disclose resources: %s", entry)
                .isEmpty();
    }

    private static Policy importingPolicy(final boolean withDeclaredImport) {
        final PolicyBuilder builder = Policy.newBuilder(IMPORTING_ID)
                .forLabel("VIEWER")
                .setSubject(VIEWER)
                .setGrantedPermissions(POLICY_ROOT, Permission.READ, Permission.WRITE)
                .setImportable(ImportableType.NEVER)
                .exitLabel();
        if (withDeclaredImport) {
            builder.setPolicyImports(PolicyImports.newInstance(PoliciesModelFactory.newPolicyImport(
                    DECLARED_SOURCE_ID, EffectedImports.newInstance(Collections.emptyList()))));
        }
        return builder.build();
    }

    /**
     * Creates a source policy with an IMPLICIT importable SECRET entry for ADMIN and a non-importable entry which
     * gives VIEWER the passed access on the source policy.
     */
    private static Policy sourcePolicyWithViewerAccess(final PolicyId sourceId, final Resource... viewerAccess) {
        return Policy.newBuilder(sourceId)
                .forLabel("ADMIN")
                .setSubject(ADMIN)
                .setGrantedPermissions(POLICY_ROOT, Permission.READ, Permission.WRITE)
                .setImportable(ImportableType.NEVER)
                .forLabel("SECRET")
                .setSubject(ADMIN)
                .setGrantedPermissions(THING_ROOT, Permission.READ)
                .setImportable(ImportableType.IMPLICIT)
                .exitLabel()
                .set(PoliciesModelFactory.newPolicyEntry("VIEWER_ACCESS", Subjects.newInstance(VIEWER),
                        Resources.newInstance(Arrays.asList(viewerAccess)), ImportableType.NEVER))
                .build();
    }

    private static JsonObject getEntry(final JsonObject entries, final String label) {
        return entries.getValue(JsonKey.of(label))
                .map(JsonValue::asObject)
                .orElseThrow(() -> new AssertionError("Expected entry <" + label + "> in " + entries));
    }

    /**
     * Returns the entry as VIEWER gets it from a direct {@code RetrievePolicyEntry} on the source policy.
     */
    private static JsonObject directReadOfEntry(final Policy source, final String label,
            final Function<PolicyId, CompletionStage<Optional<Policy>>> resolver,
            final NamespacePoliciesConfig namespacePoliciesConfig) throws Exception {
        final PolicyCommandEnforcement enforcement =
                new PolicyCommandEnforcement(resolver, namespacePoliciesConfig);
        final PolicyEnforcer sourceEnforcer = PolicyEnforcer
                .withResolvedImportsAndNamespacePolicies(source, resolver, namespacePoliciesConfig)
                .toCompletableFuture().get();
        final DittoHeaders originalViewHeaders = RESOLVED_VIEW_HEADERS.toBuilder()
                .removeHeader(DittoHeaderDefinition.POLICY_VIEW.getKey())
                .build();
        final RetrievePolicyEntryResponse rawResponse = RetrievePolicyEntryResponse.of(
                source.getEntityId().orElseThrow(), source.getEntryFor(label).orElseThrow(), originalViewHeaders);

        final PolicyCommandResponse<?> filtered = enforcement.filterResponse(rawResponse, sourceEnforcer)
                .toCompletableFuture().get();

        return ((RetrievePolicyEntryResponse) filtered).getEntity().asObject();
    }

    /**
     * Drives {@link PolicyCommandEnforcement#filterResponse} end-to-end for a resolved-view request and returns the
     * filtered {@code entries} JSON object so each test can assert on it. The importing-policy enforcer passed to
     * {@code filterResponse} is built via {@link PolicyEnforcer#withResolvedImportsAndNamespacePolicies} with the
     * same resolver + namespace config the production cache loader uses, mirroring runtime behaviour exactly.
     */
    private static JsonObject runResolvedView(final Policy importing,
            final Function<PolicyId, CompletionStage<Optional<Policy>>> resolver,
            final NamespacePoliciesConfig namespacePoliciesConfig) throws Exception {
        return runResolvedViewEntity(importing, resolver, namespacePoliciesConfig, RESOLVED_VIEW_HEADERS)
                .getValue("entries").orElseThrow().asObject();
    }

    private static JsonObject runResolvedViewEntity(final Policy importing,
            final Function<PolicyId, CompletionStage<Optional<Policy>>> resolver,
            final NamespacePoliciesConfig namespacePoliciesConfig,
            final DittoHeaders dittoHeaders) throws Exception {
        final PolicyCommandEnforcement enforcement =
                new PolicyCommandEnforcement(resolver, namespacePoliciesConfig);
        final PolicyEnforcer importingEnforcer = PolicyEnforcer
                .withResolvedImportsAndNamespacePolicies(importing, resolver, namespacePoliciesConfig)
                .toCompletableFuture().get();
        final RetrievePolicyResponse rawResponse = RetrievePolicyResponse.of(IMPORTING_ID,
                importing.toJson(), dittoHeaders);

        final PolicyCommandResponse<?> filtered = enforcement.filterResponse(rawResponse, importingEnforcer)
                .toCompletableFuture().get();

        final RetrievePolicyResponse retrieveResp = (RetrievePolicyResponse) filtered;
        return retrieveResp.getEntity().asObject();
    }

    private static Function<PolicyId, CompletionStage<Optional<Policy>>> policyResolver(final Policy... policies) {
        return id -> {
            for (final Policy policy : policies) {
                if (policy.getEntityId().filter(pid -> pid.equals(id)).isPresent()) {
                    return CompletableFuture.completedFuture(Optional.of(policy));
                }
            }
            return CompletableFuture.completedFuture(Optional.empty());
        };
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

    private static NamespacePoliciesConfig namespacePoliciesConfigBinding(final String namespace,
            final PolicyId nsRootPolicyId) {
        final NamespacePoliciesConfig config = Mockito.mock(NamespacePoliciesConfig.class);
        when(config.isEmpty()).thenReturn(false);
        when(config.getRootPoliciesForNamespace(namespace)).thenReturn(List.of(nsRootPolicyId));
        when(config.getRootPoliciesForNamespace(Mockito.argThat(ns -> !namespace.equals(ns))))
                .thenReturn(Collections.emptyList());
        when(config.getAllNamespaceRootPolicyIds()).thenReturn(Collections.singleton(nsRootPolicyId));
        return config;
    }
}
