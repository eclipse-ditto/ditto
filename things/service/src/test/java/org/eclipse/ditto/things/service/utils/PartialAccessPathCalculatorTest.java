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
package org.eclipse.ditto.things.service.utils;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.eclipse.ditto.base.model.auth.AuthorizationSubject;
import org.eclipse.ditto.json.JsonArray;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.ResourceKey;
import org.eclipse.ditto.policies.model.Subject;
import org.eclipse.ditto.policies.model.SubjectId;
import org.eclipse.ditto.policies.model.SubjectType;
import org.eclipse.ditto.policies.model.enforcers.trie.TrieBasedPolicyEnforcer;
import org.eclipse.ditto.things.model.FeatureProperties;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.things.model.ThingsModelFactory;
import org.junit.Test;

/**
 * Unit tests for {@link PartialAccessPathCalculator}.
 */
public final class PartialAccessPathCalculatorTest {

    private static final ThingId KNOWN_THING_ID = ThingId.of("org.eclipse.ditto.test:thing");
    private static final PolicyId KNOWN_POLICY_ID = PolicyId.of("org.eclipse.ditto.test:policy");

    private static final String SUBJECT_FULL_ACCESS = "test:full-access";
    private static final String SUBJECT_PARTIAL_ATTRIBUTES = "test:partial-attributes";
    private static final String SUBJECT_PARTIAL_FEATURES = "test:partial-features";

    @Test
    public void returnsEmptyMapWhenNoPartialSubjectsExist() {
        final Thing thing = createThingWithAttributesAndFeatures();
        final Policy policy = createPolicyWithFullAccess();
        final PolicyEnforcer enforcer = PolicyEnforcer.of(policy);

        final Map<String, List<JsonPointer>> result =
                PartialAccessPathCalculator.calculatePartialAccessPaths(enforcer, thing.toJson(), true);

        assertThat(result).isEmpty();
    }

    @Test
    public void calculatesPathsForPartialAccessSubjects() {
        final Thing thing = createThingWithAttributesAndFeatures();
        final Policy policy = createPolicyWithPartialAccess();
        final PolicyEnforcer enforcer = PolicyEnforcer.of(policy);

        final Map<String, List<JsonPointer>> result =
                PartialAccessPathCalculator.calculatePartialAccessPaths(enforcer, thing.toJson(), true);

        assertThat(result).hasSize(2);
        assertThat(result).containsKey(SUBJECT_PARTIAL_ATTRIBUTES);
        assertThat(result).containsKey(SUBJECT_PARTIAL_FEATURES);
        assertThat(result.get(SUBJECT_PARTIAL_ATTRIBUTES))
                .containsExactlyInAnyOrder(
                        JsonPointer.of("/attributes/public"),
                        JsonPointer.of("/attributes/shared"));
        assertThat(result.get(SUBJECT_PARTIAL_FEATURES))
                .containsExactlyInAnyOrder(
                        JsonPointer.of("/features/temperature/properties/value"),
                        JsonPointer.of("/features/humidity/properties/value"));
    }

    @Test
    public void omitsPartialSubjectWithoutAccessiblePathInTheThing() {
        final JsonObject thingWithoutFeatures = JsonObject.of("{\"attributes\":{\"public\":1,\"secret\":2}}");

        final Map<String, List<JsonPointer>> result = PartialAccessPathCalculator.calculatePartialAccessPaths(
                PolicyEnforcer.of(createPolicyWithPartialAccess()), thingWithoutFeatures, true);

        assertThat(result.get(SUBJECT_PARTIAL_ATTRIBUTES)).containsExactly(JsonPointer.of("/attributes/public"));
        assertThat(result).doesNotContainKey(SUBJECT_PARTIAL_FEATURES);
        assertThat(PartialAccessPathCalculator.getSubjectsWithRestrictedAccess(
                PolicyEnforcer.of(createPolicyWithPartialAccess())))
                .contains(AuthorizationSubject.newInstance(SUBJECT_PARTIAL_FEATURES));
    }

    @Test
    public void calculatesPathsForNullFeatureWithTrieEnforcer() {
        final String subject = "test:partial-null-feature";
        final Thing thing = ThingsModelFactory.newThingBuilder()
                .setId(KNOWN_THING_ID)
                .setFeature(ThingsModelFactory.nullFeature("null-feature"))
                .build();
        final Policy policy = Policy.newBuilder(KNOWN_POLICY_ID)
                .setSubjectFor("partial-null-feature", Subject.newInstance(
                        SubjectId.newInstance(subject), SubjectType.GENERATED))
                .setGrantedPermissionsFor("partial-null-feature",
                        ResourceKey.newInstance("thing", "/features/null-feature"), "READ")
                .build();
        final PolicyEnforcer enforcer = PolicyEnforcer.of(policy, TrieBasedPolicyEnforcer.newInstance(policy));

        final Map<String, List<JsonPointer>> result =
                PartialAccessPathCalculator.calculatePartialAccessPaths(enforcer, thing.toJson(), true);

        assertThat(result).containsEntry(subject, List.of(JsonPointer.of("/features")));
    }

    @Test
    public void excludesFullAccessSubjectsFromResult() {
        final Thing thing = createThingWithAttributesAndFeatures();
        final Policy policy = createPolicyWithMixedAccess();
        final PolicyEnforcer enforcer = PolicyEnforcer.of(policy);

        final Map<String, List<JsonPointer>> result =
                PartialAccessPathCalculator.calculatePartialAccessPaths(enforcer, thing.toJson(), true);

        assertThat(result).doesNotContainKey(SUBJECT_FULL_ACCESS);
        assertThat(result).containsKey(SUBJECT_PARTIAL_ATTRIBUTES);
    }

    @Test
    public void collapsesLeavesToAncestorWhenSubtreeFullyAccessible() {
        final FeatureProperties childA = FeatureProperties.newBuilder()
                .set("item1", JsonFactory.newObjectBuilder()
                        .set("x", 1).set("y", 2).set("z", 3).build())
                .set("item2", JsonFactory.newObjectBuilder()
                        .set("x", 4).set("y", 5).set("z", 6).build())
                .set("item3", JsonFactory.newObjectBuilder()
                        .set("x", 7).set("y", 8).set("z", 9).build())
                .build();
        // Sibling feature so the collapse stops at /features/featureA instead of walking up to /features.
        final FeatureProperties childB = FeatureProperties.newBuilder()
                .set("other", "value")
                .build();
        final Thing thing = ThingsModelFactory.newThingBuilder()
                .setId(KNOWN_THING_ID)
                .setFeature(ThingsModelFactory.newFeature("featureA", null, childA))
                .setFeature(ThingsModelFactory.newFeature("featureB", null, childB))
                .build();

        final String partialSubject = "test:partial-featureA";
        final Policy policy = Policy.newBuilder(KNOWN_POLICY_ID)
                .setSubjectFor("partial-featureA", Subject.newInstance(
                        SubjectId.newInstance(partialSubject), SubjectType.GENERATED))
                .setGrantedPermissionsFor("partial-featureA",
                        ResourceKey.newInstance("thing", "/features/featureA"), "READ")
                .build();
        final PolicyEnforcer enforcer = PolicyEnforcer.of(policy);

        final Map<String, List<JsonPointer>> result =
                PartialAccessPathCalculator.calculatePartialAccessPaths(enforcer, thing.toJson(), true);

        assertThat(result).containsKey(partialSubject);
        assertThat(result.get(partialSubject))
                .containsExactly(JsonPointer.of("/features/featureA"));
    }

    @Test
    public void collapseLeavesToAncestorsReturnsEmptyForEmptyInput() {
        final Thing thing = createThingWithAttributesAndFeatures();

        final var result = PartialAccessPathCalculator.collapseLeavesToAncestors(
                java.util.Set.of(), thing.toJson());

        assertThat(result).isEmpty();
    }

    @Test
    public void collapseMixedSubtreeEmitsAncestorForFullBranchAndLeavesForPartialBranch() {
        final FeatureProperties fullProps = FeatureProperties.newBuilder()
                .set("a", 1)
                .set("b", 2)
                .build();
        final FeatureProperties partialProps = FeatureProperties.newBuilder()
                .set("granted", "yes")
                .set("denied", "no")
                .build();
        final Thing thing = ThingsModelFactory.newThingBuilder()
                .setId(KNOWN_THING_ID)
                .setFeature(ThingsModelFactory.newFeature("full", null, fullProps))
                .setFeature(ThingsModelFactory.newFeature("partial", null, partialProps))
                .build();

        final String subject = "test:mixed-subject";
        final Policy policy = Policy.newBuilder(KNOWN_POLICY_ID)
                .setSubjectFor("mixed", Subject.newInstance(
                        SubjectId.newInstance(subject), SubjectType.GENERATED))
                .setGrantedPermissionsFor("mixed",
                        ResourceKey.newInstance("thing", "/features/full"), "READ")
                .setGrantedPermissionsFor("mixed",
                        ResourceKey.newInstance("thing", "/features/partial/properties/granted"), "READ")
                .build();
        final PolicyEnforcer enforcer = PolicyEnforcer.of(policy);

        final Map<String, List<JsonPointer>> result =
                PartialAccessPathCalculator.calculatePartialAccessPaths(enforcer, thing.toJson(), true);

        assertThat(result).containsKey(subject);
        assertThat(result.get(subject))
                .containsExactlyInAnyOrder(
                        JsonPointer.of("/features/full"),
                        JsonPointer.of("/features/partial/properties/granted"));
    }

    @Test
    public void doesNotCollapseWhenSubtreeOnlyPartiallyAccessible() {
        final FeatureProperties items = FeatureProperties.newBuilder()
                .set("item1", JsonFactory.newObjectBuilder().set("x", 1).set("y", 2).build())
                .set("item2", JsonFactory.newObjectBuilder().set("x", 3).set("y", 4).build())
                .build();
        final Thing thing = ThingsModelFactory.newThingBuilder()
                .setId(KNOWN_THING_ID)
                .setFeature(ThingsModelFactory.newFeature("featureA", null, items))
                .build();

        final String partialSubject = "test:partial-limited";
        final Policy policy = Policy.newBuilder(KNOWN_POLICY_ID)
                .setSubjectFor("partial-limited", Subject.newInstance(
                        SubjectId.newInstance(partialSubject), SubjectType.GENERATED))
                .setGrantedPermissionsFor("partial-limited",
                        ResourceKey.newInstance("thing", "/features/featureA/properties/item1"), "READ")
                .build();
        final PolicyEnforcer enforcer = PolicyEnforcer.of(policy);

        final Map<String, List<JsonPointer>> result =
                PartialAccessPathCalculator.calculatePartialAccessPaths(enforcer, thing.toJson(), true);

        assertThat(result).containsKey(partialSubject);
        assertThat(result.get(partialSubject))
                .containsExactly(JsonPointer.of("/features/featureA/properties/item1"));
    }

    @Test
    public void toIndexedJsonObjectReturnsEmptyStructureForEmptyMap() {
        final JsonObject result = PartialAccessPathCalculator.toIndexedJsonObject(Map.of());

        assertThat(result).isNotNull();
        assertThat(result.getValue(PartialAccessPathCalculator.SUBJECTS_FIELD_DEFINITION))
                .map(JsonArray.class::cast)
                .hasValueSatisfying(array -> assertThat(array).isEmpty());
        assertThat(result.getValue(PartialAccessPathCalculator.PATHS_FIELD_DEFINITION))
                .map(JsonObject.class::cast)
                .hasValueSatisfying(obj -> assertThat(obj).isEmpty());
    }

    @Test
    public void toIndexedJsonObjectConvertsMapToIndexedFormat() {
        final Map<String, List<JsonPointer>> input = Map.of(
                SUBJECT_PARTIAL_ATTRIBUTES,
                List.of(JsonPointer.of("/attributes/public"), JsonPointer.of("/attributes/shared")),
                SUBJECT_PARTIAL_FEATURES,
                List.of(JsonPointer.of("/features/temperature/properties/value"))
        );

        final JsonObject result = PartialAccessPathCalculator.toIndexedJsonObject(input);

        assertThat(result).isNotNull();
        final JsonArray subjects = result.getValue(PartialAccessPathCalculator.SUBJECTS_FIELD_DEFINITION)
                .map(JsonArray.class::cast)
                .orElseThrow();
        assertThat(subjects).hasSize(2);
        assertThat(subjects).contains(JsonValue.of(SUBJECT_PARTIAL_ATTRIBUTES));
        assertThat(subjects).contains(JsonValue.of(SUBJECT_PARTIAL_FEATURES));

        final JsonObject paths = result.getValue(PartialAccessPathCalculator.PATHS_FIELD_DEFINITION)
                .map(JsonObject.class::cast)
                .orElseThrow();
        assertThat(paths).isNotEmpty();
        
        final int attributesIndex = findSubjectIndex(subjects, SUBJECT_PARTIAL_ATTRIBUTES);
        final int featuresIndex = findSubjectIndex(subjects, SUBJECT_PARTIAL_FEATURES);
        
        // Verify the structure exists and contains expected paths
        assertThat(paths.getKeys()).contains(
                JsonFactory.newKey("attributes/public"),
                JsonFactory.newKey("attributes/shared"),
                JsonFactory.newKey("features/temperature/properties/value"));
        
        // Verify values using JsonKey
        final JsonArray publicArray = paths.getValue(JsonFactory.newKey("attributes/public"))
                .map(JsonArray.class::cast)
                .orElseThrow();
        assertThat(publicArray).contains(JsonValue.of(attributesIndex));
        
        final JsonArray sharedArray = paths.getValue(JsonFactory.newKey("attributes/shared"))
                .map(JsonArray.class::cast)
                .orElseThrow();
        assertThat(sharedArray).contains(JsonValue.of(attributesIndex));
        
        final JsonArray featuresArray = paths.getValue(JsonFactory.newKey("features/temperature/properties/value"))
                .map(JsonArray.class::cast)
                .orElseThrow();
        assertThat(featuresArray).contains(JsonValue.of(featuresIndex));
    }

    @Test
    public void toIndexedJsonObjectHandlesMultipleSubjectsForSamePath() {
        final Map<String, List<JsonPointer>> input = Map.of(
                SUBJECT_PARTIAL_ATTRIBUTES,
                List.of(JsonPointer.of("/attributes/shared")),
                SUBJECT_PARTIAL_FEATURES,
                List.of(JsonPointer.of("/attributes/shared"))
        );

        final JsonObject result = PartialAccessPathCalculator.toIndexedJsonObject(input);

        final JsonObject paths = result.getValue(PartialAccessPathCalculator.PATHS_FIELD_DEFINITION)
                .map(JsonObject.class::cast)
                .orElseThrow();
        
        final JsonArray subjects = result.getValue(PartialAccessPathCalculator.SUBJECTS_FIELD_DEFINITION)
                .map(JsonArray.class::cast)
                .orElseThrow();
        final int attributesIndex = findSubjectIndex(subjects, SUBJECT_PARTIAL_ATTRIBUTES);
        final int featuresIndex = findSubjectIndex(subjects, SUBJECT_PARTIAL_FEATURES);
        
        assertThat(paths.getKeys()).contains(JsonFactory.newKey("attributes/shared"));
        final JsonArray sharedArray = paths.getValue(JsonFactory.newKey("attributes/shared"))
                .map(JsonArray.class::cast)
                .orElseThrow();
        assertThat(sharedArray).hasSize(2);
        assertThat(sharedArray).contains(JsonValue.of(attributesIndex), JsonValue.of(featuresIndex));
    }

    @Test
    public void structureHashIgnoresScalarValues() {
        final JsonObject a = JsonFactory.newObjectBuilder()
                .set("attributes", JsonFactory.newObjectBuilder().set("x", 1).set("y", "foo").build()).build();
        final JsonObject b = JsonFactory.newObjectBuilder()
                .set("attributes", JsonFactory.newObjectBuilder().set("x", 999).set("y", "bar").build()).build();
        assertThat(PartialAccessPathCalculator.structureHash(a))
                .isEqualTo(PartialAccessPathCalculator.structureHash(b));
    }

    @Test
    public void structureHashDiffersWhenLeafAddedOrRemoved() {
        final JsonObject a = JsonFactory.newObjectBuilder()
                .set("attributes", JsonFactory.newObjectBuilder().set("x", 1).build()).build();
        final JsonObject b = JsonFactory.newObjectBuilder()
                .set("attributes", JsonFactory.newObjectBuilder().set("x", 1).set("y", 2).build()).build();
        assertThat(PartialAccessPathCalculator.structureHash(a))
                .isNotEqualTo(PartialAccessPathCalculator.structureHash(b));
    }

    @Test
    public void structureHashDiffersWhenLeafRenamed() {
        final JsonObject a = JsonFactory.newObjectBuilder().set("x", 1).build();
        final JsonObject b = JsonFactory.newObjectBuilder().set("z", 1).build();
        assertThat(PartialAccessPathCalculator.structureHash(a))
                .isNotEqualTo(PartialAccessPathCalculator.structureHash(b));
    }

    @Test
    public void structureHashDistinguishesScalarFromNestedObject() {
        final JsonObject a = JsonFactory.newObjectBuilder().set("x", 1).build();
        final JsonObject b = JsonFactory.newObjectBuilder()
                .set("x", JsonFactory.newObjectBuilder().set("y", 1).build()).build();
        assertThat(PartialAccessPathCalculator.structureHash(a))
                .isNotEqualTo(PartialAccessPathCalculator.structureHash(b));
    }

    @Test
    public void structureHashDistinguishesNestingBoundaries() {
        // {a:{b}, c} vs {a:{b, c}} — identical key sequence, different nesting.
        final JsonObject a = JsonFactory.newObjectBuilder()
                .set("a", JsonFactory.newObjectBuilder().set("b", 1).build())
                .set("c", 2).build();
        final JsonObject b = JsonFactory.newObjectBuilder()
                .set("a", JsonFactory.newObjectBuilder().set("b", 1).set("c", 2).build()).build();
        assertThat(PartialAccessPathCalculator.structureHash(a))
                .isNotEqualTo(PartialAccessPathCalculator.structureHash(b));
    }

    @Test
    public void structureHashTreatsEmptyObjectAsLeafDistinctFromPopulated() {
        final JsonObject a = JsonFactory.newObjectBuilder()
                .set("x", JsonFactory.newObjectBuilder().build()).build();
        final JsonObject b = JsonFactory.newObjectBuilder()
                .set("x", JsonFactory.newObjectBuilder().set("y", 1).build()).build();
        assertThat(PartialAccessPathCalculator.structureHash(a))
                .isNotEqualTo(PartialAccessPathCalculator.structureHash(b));
    }

    @Test
    public void structureHashDiffersWhenFieldsOfObjectsInArraysDiffer() {
        final JsonObject a = JsonObject.of("{\"attributes\":{\"users\":[{\"name\":\"alice\"}]}}");
        final JsonObject b = JsonObject.of("{\"attributes\":{\"users\":[{\"name\":\"alice\",\"password\":\"x\"}]}}");
        final JsonObject c = JsonObject.of("{\"attributes\":{\"users\":[[{\"name\":\"alice\",\"password\":\"x\"}]]}}");
        final JsonObject d = JsonObject.of("{\"attributes\":{\"users\":\"alice\"}}");
        assertThat(java.util.stream.Stream.of(a, b, c, d).map(PartialAccessPathCalculator::structureHash).distinct())
                .hasSize(4);
    }

    @Test
    public void structureHashIgnoresValuesInArrays() {
        final JsonObject a = JsonObject.of("{\"users\":[{\"name\":\"alice\"},1,\"x\"]}");
        final JsonObject b = JsonObject.of("{\"users\":[{\"name\":\"bob\"},2,true]}");
        assertThat(PartialAccessPathCalculator.structureHash(a))
                .isEqualTo(PartialAccessPathCalculator.structureHash(b));
    }

    @Test
    public void hasSubjectsWithRestrictedAccessFalseForFullAccess() {
        assertThat(PartialAccessPathCalculator.hasSubjectsWithRestrictedAccess(
                PolicyEnforcer.of(createPolicyWithFullAccess()))).isFalse();
    }

    @Test
    public void hasSubjectsWithRestrictedAccessTrueForPartialAccess() {
        assertThat(PartialAccessPathCalculator.hasSubjectsWithRestrictedAccess(
                PolicyEnforcer.of(createPolicyWithPartialAccess()))).isTrue();
    }

    @Test
    public void hasSubjectsWithRestrictedAccessTrueForMixedAccess() {
        assertThat(PartialAccessPathCalculator.hasSubjectsWithRestrictedAccess(
                PolicyEnforcer.of(createPolicyWithMixedAccess()))).isTrue();
    }

    private static Thing createThingWithAttributesAndFeatures() {
        return ThingsModelFactory.newThingBuilder()
                .setId(KNOWN_THING_ID)
                .setAttribute(JsonPointer.of("public"), JsonFactory.newValue("public-value"))
                .setAttribute(JsonPointer.of("private"), JsonFactory.newValue("private-value"))
                .setAttribute(JsonPointer.of("shared"), JsonFactory.newValue("shared-value"))
                .setFeature(ThingsModelFactory.newFeature("temperature", null,
                        FeatureProperties.newBuilder()
                                .set("value", JsonFactory.newValue(25.5))
                                .set("unit", JsonFactory.newValue("celsius"))
                                .build()))
                .setFeature(ThingsModelFactory.newFeature("humidity", null,
                        FeatureProperties.newBuilder()
                                .set("value", JsonFactory.newValue(60.0))
                                .set("unit", JsonFactory.newValue("percent"))
                                .build()))
                .build();
    }

    private static Policy createPolicyWithFullAccess() {
        return Policy.newBuilder(KNOWN_POLICY_ID)
                .setSubjectFor("full", Subject.newInstance(
                        SubjectId.newInstance(SUBJECT_FULL_ACCESS), SubjectType.GENERATED))
                .setGrantedPermissionsFor("full", ResourceKey.newInstance("thing", "/"), "READ", "WRITE")
                .build();
    }

    private static Policy createPolicyWithPartialAccess() {
        return Policy.newBuilder(KNOWN_POLICY_ID)
                .setSubjectFor("partial-attributes", Subject.newInstance(
                        SubjectId.newInstance(SUBJECT_PARTIAL_ATTRIBUTES), SubjectType.GENERATED))
                .setGrantedPermissionsFor("partial-attributes",
                        ResourceKey.newInstance("thing", "/attributes/public"), "READ")
                .setGrantedPermissionsFor("partial-attributes",
                        ResourceKey.newInstance("thing", "/attributes/shared"), "READ")
                .setSubjectFor("partial-features", Subject.newInstance(
                        SubjectId.newInstance(SUBJECT_PARTIAL_FEATURES), SubjectType.GENERATED))
                .setGrantedPermissionsFor("partial-features",
                        ResourceKey.newInstance("thing", "/features/temperature/properties/value"), "READ")
                .setGrantedPermissionsFor("partial-features",
                        ResourceKey.newInstance("thing", "/features/humidity/properties/value"), "READ")
                .build();
    }

    private static Policy createPolicyWithMixedAccess() {
        return Policy.newBuilder(KNOWN_POLICY_ID)
                .setSubjectFor("full", Subject.newInstance(
                        SubjectId.newInstance(SUBJECT_FULL_ACCESS), SubjectType.GENERATED))
                .setGrantedPermissionsFor("full", ResourceKey.newInstance("thing", "/"), "READ", "WRITE")
                .setSubjectFor("partial-attributes", Subject.newInstance(
                        SubjectId.newInstance(SUBJECT_PARTIAL_ATTRIBUTES), SubjectType.GENERATED))
                .setGrantedPermissionsFor("partial-attributes",
                        ResourceKey.newInstance("thing", "/attributes/public"), "READ")
                .build();
    }

    private static int findSubjectIndex(final JsonArray subjects, final String subjectId) {
        for (int i = 0; i < subjects.getSize(); i++) {
            final JsonValue value = subjects.get(i).orElse(null);
            if (value != null && value.isString() && value.asString().equals(subjectId)) {
                return i;
            }
        }
        throw new AssertionError("Subject not found: " + subjectId);
    }
}
