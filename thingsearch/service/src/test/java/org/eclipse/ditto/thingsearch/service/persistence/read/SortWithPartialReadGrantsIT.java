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
package org.eclipse.ditto.thingsearch.service.persistence.read;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.policies.model.PoliciesModelFactory;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.rql.query.SortDirection;
import org.eclipse.ditto.rql.query.SortOption;
import org.eclipse.ditto.rql.query.criteria.Criteria;
import org.eclipse.ditto.rql.query.expression.SortFieldExpression;
import org.eclipse.ditto.rql.query.expression.ThingsFieldExpressionFactory;
import org.eclipse.ditto.things.model.Feature;
import org.eclipse.ditto.things.model.Features;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.things.model.ThingsModelFactory;
import org.eclipse.ditto.thingsearch.service.common.model.ResultList;
import org.eclipse.ditto.thingsearch.service.persistence.TestConstants;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests that sorting does not reveal values which the requester may not read: a thing is only part of a sorted result
 * if the requester may read its sort values, and a thing whose sort value is an object is not part of a sorted result.
 */
public final class SortWithPartialReadGrantsIT extends AbstractReadPersistenceITBase {

    private static final String FEATURE_ID = "lamp";

    private static final ThingId THING_APPLE = thingId("apple");
    private static final ThingId THING_BANANA = thingId("banana");
    private static final ThingId THING_CHERRY = thingId("cherry");
    private static final ThingId THING_MANGO = thingId("mango");
    private static final ThingId THING_NO_SECRET = thingId("no-secret");

    /**
     * Things whose {@code attributes/secret} the subject {@link #SUBJECT_MIXED} may read.
     */
    private static final Set<ThingId> MIXED_READABLE = Set.of(THING_APPLE, THING_MANGO);

    /**
     * READ on thingId, policyId and attributes/public only.
     */
    private static final String SUBJECT_PUBLIC = "test:public";

    /**
     * READ on the whole thing, attributes/secret revoked.
     */
    private static final String SUBJECT_SECRET_REVOKED = "test:secret-revoked";

    /**
     * READ on the whole thing, attributes/config/pin revoked.
     */
    private static final String SUBJECT_PIN_REVOKED = "test:pin-revoked";

    /**
     * READ on the whole thing.
     */
    private static final String SUBJECT_FULL = "test:full";

    /**
     * READ on thingId and the property "on" of the feature only.
     */
    private static final String SUBJECT_FEATURE_PROPERTY = "test:feature-property";

    /**
     * READ on the whole thing; attributes/secret revoked in the things not in {@link #MIXED_READABLE}.
     */
    private static final String SUBJECT_MIXED = "test:mixed";

    private final ThingsFieldExpressionFactory ef =
            ThingsFieldExpressionFactory.of(Map.of("thingId", "_id", "policyId", "/policyId"));

    @Before
    public void createTestData() {
        persistThing(createThing(THING_APPLE, "apple-0003", 3));
        persistThing(createThing(THING_BANANA, "banana-0001", 1));
        persistThing(createThing(THING_CHERRY, "cherry-0005", 5));
        persistThing(createThing(THING_MANGO, "mango-0007", 7));
        persistThing(createThing(THING_NO_SECRET).setAttribute("public", JsonValue.of("pub")));
    }

    @Override
    Policy getPolicy(final ThingId thingId) {
        return policy(MIXED_READABLE.contains(thingId) || THING_NO_SECRET.equals(thingId));
    }

    @Test
    public void sortByFieldWithoutReadGrantFindsNothing() {
        assertThat(sortedFor(SUBJECT_PUBLIC, sortByAttribute("secret", SortDirection.ASC))).isEmpty();
        assertThat(sortedFor(SUBJECT_PUBLIC, sortByAttribute("secret", SortDirection.DESC))).isEmpty();
    }

    @Test
    public void sortByRevokedFieldFindsOnlyThingsWithoutTheField() {
        // the search index of 3.x only contains grants and revokes for paths present in a thing: the thing without
        // the revoked field is readable at the closest existing path ("attributes") and sorts as null
        assertThat(sortedFor(SUBJECT_SECRET_REVOKED, sortByAttribute("secret", SortDirection.ASC)))
                .containsExactly(THING_NO_SECRET);
        assertThat(sortedFor(SUBJECT_SECRET_REVOKED, sortByAttribute("secret", SortDirection.DESC)))
                .containsExactly(THING_NO_SECRET);
    }

    @Test
    public void filterOnReadableFieldDoesNotLiftSortRestriction() {
        final Criteria criteria = cf.fieldCriteria(ef.filterByAttribute("public"), cf.eq("pub"));

        assertThat(sortedFor(SUBJECT_PUBLIC, criteria, sortByAttribute("secret", SortDirection.ASC))).isEmpty();
    }

    @Test
    public void sortByReadableFieldFindsAllThings() {
        assertThat(sortedFor(SUBJECT_PUBLIC, sortByAttribute("public", SortDirection.ASC), thingIdAsc()))
                .containsExactly(THING_APPLE, THING_BANANA, THING_CHERRY, THING_MANGO, THING_NO_SECRET);
        assertThat(sortedFor(SUBJECT_SECRET_REVOKED, sortByAttribute("public", SortDirection.ASC), thingIdAsc()))
                .containsExactly(THING_APPLE, THING_BANANA, THING_CHERRY, THING_MANGO, THING_NO_SECRET);
    }

    @Test
    public void sortByThingIdIsNotRestricted() {
        assertThat(sortedFor(SUBJECT_FEATURE_PROPERTY, thingIdAsc()))
                .containsExactly(THING_APPLE, THING_BANANA, THING_CHERRY, THING_MANGO, THING_NO_SECRET);
    }

    @Test
    public void sortByFieldWithReadGrantSortsAllThingsIncludingAbsentValues() {
        assertThat(sortedFor(SUBJECT_FULL, sortByAttribute("secret", SortDirection.ASC)))
                .containsExactly(THING_NO_SECRET, THING_APPLE, THING_BANANA, THING_CHERRY, THING_MANGO);
        assertThat(sortedFor(SUBJECT_FULL, sortByAttribute("secret", SortDirection.DESC)))
                .containsExactly(THING_MANGO, THING_CHERRY, THING_BANANA, THING_APPLE, THING_NO_SECRET);
    }

    @Test
    public void sortByFieldReadableInSomeThingsFindsOnlyThose() {
        assertThat(sortedFor(SUBJECT_MIXED, sortByAttribute("secret", SortDirection.ASC)))
                .containsExactly(THING_NO_SECRET, THING_APPLE, THING_MANGO);
        assertThat(sortedFor(SUBJECT_MIXED, sortByAttribute("secret", SortDirection.DESC)))
                .containsExactly(THING_MANGO, THING_APPLE, THING_NO_SECRET);
    }

    @Test
    public void sortValuesOfResultPagesContainOnlyReadableValues() {
        final List<JsonValue> sortValues = new ArrayList<>();
        for (int size = 1; size <= 3; size++) {
            final ResultList<ThingId> page = sortedPageFor(SUBJECT_MIXED, size,
                    sortByAttribute("secret", SortDirection.ASC), thingIdAsc());
            page.lastResultSortValues().flatMap(values -> values.get(0)).ifPresent(sortValues::add);
        }

        assertThat(sortValues).containsExactly(JsonValue.nullLiteral(), JsonValue.of("apple-0003"));
    }

    @Test
    public void unreadableSortFieldYieldsNoSortValues() {
        final ResultList<ThingId> page =
                sortedPageFor(SUBJECT_PUBLIC, 1, sortByAttribute("secret", SortDirection.ASC), thingIdAsc());

        assertThat(page).isEmpty();
        assertThat(page.lastResultSortValues()).isEmpty();
    }

    @Test
    public void sortByObjectValueFindsNothing() {
        assertThat(sortedFor(SUBJECT_FULL, sortByAttribute("config", SortDirection.ASC)))
                .containsExactly(THING_NO_SECRET);
        assertThat(sortedFor(SUBJECT_PIN_REVOKED, sortByAttribute("config", SortDirection.ASC)))
                .containsExactly(THING_NO_SECRET);
        assertThat(sortedFor(SUBJECT_PIN_REVOKED, sortByAttribute("config", SortDirection.DESC)))
                .containsExactly(THING_NO_SECRET);
    }

    @Test
    public void sortByRevokedFieldInsideObjectFindsOnlyThingsWithoutTheField() {
        // see sortByRevokedFieldFindsOnlyThingsWithoutTheField
        assertThat(sortedFor(SUBJECT_PIN_REVOKED, sortByAttribute("config/pin", SortDirection.ASC)))
                .containsExactly(THING_NO_SECRET);
        assertThat(sortedFor(SUBJECT_FULL, sortByAttribute("config/pin", SortDirection.ASC)))
                .containsExactly(THING_NO_SECRET, THING_BANANA, THING_APPLE, THING_CHERRY, THING_MANGO);
    }

    @Test
    public void sortByFeatureFields() {
        final SortFieldExpression property = ef.sortByFeatureProperty(FEATURE_ID, "on");
        final SortFieldExpression desiredProperty = ef.sortByFeatureDesiredProperty(FEATURE_ID, "on");

        // the search index of 3.x only contains grants for paths present in a thing: the thing without the feature
        // is not readable at the closest existing path (the root) and is not part of the result
        assertThat(sortedFor(SUBJECT_FEATURE_PROPERTY, new SortOption(property, SortDirection.ASC), thingIdAsc()))
                .containsExactly(THING_BANANA, THING_APPLE, THING_CHERRY, THING_MANGO);
        assertThat(sortedFor(SUBJECT_FEATURE_PROPERTY, new SortOption(desiredProperty, SortDirection.ASC)))
                .isEmpty();
        assertThat(sortedFor(SUBJECT_FULL, new SortOption(desiredProperty, SortDirection.ASC), thingIdAsc()))
                .containsExactly(THING_NO_SECRET, THING_BANANA, THING_APPLE, THING_CHERRY, THING_MANGO);
    }

    @Test
    public void sortByPolicyId() {
        final SortOption policyId = new SortOption(ef.sortBy("policyId"), SortDirection.ASC);

        assertThat(sortedFor(SUBJECT_PUBLIC, policyId, thingIdAsc()))
                .containsExactly(THING_APPLE, THING_BANANA, THING_CHERRY, THING_MANGO, THING_NO_SECRET);
        assertThat(sortedFor(SUBJECT_FEATURE_PROPERTY, policyId, thingIdAsc())).isEmpty();
    }

    @Test
    public void everySortFieldMustBeReadable() {
        assertThat(sortedFor(SUBJECT_PUBLIC, sortByAttribute("public", SortDirection.ASC),
                sortByAttribute("secret", SortDirection.ASC))).isEmpty();
        assertThat(sortedFor(SUBJECT_MIXED, sortByAttribute("public", SortDirection.ASC),
                sortByAttribute("secret", SortDirection.ASC)))
                .containsExactly(THING_NO_SECRET, THING_APPLE, THING_MANGO);
    }

    private List<ThingId> sortedFor(final String subject, final SortOption... sortOptions) {
        return sortedFor(subject, cf.any(), sortOptions);
    }

    private List<ThingId> sortedFor(final String subject, final Criteria criteria, final SortOption... sortOptions) {
        return findAll(qbf.newBuilder(criteria).sort(List.of(sortOptions)).build(), List.of(subject));
    }

    private ResultList<ThingId> sortedPageFor(final String subject, final int size,
            final SortOption... sortOptions) {

        return findAll(qbf.newBuilder(cf.any()).sort(List.of(sortOptions)).size(size).build(), List.of(subject));
    }

    private SortOption sortByAttribute(final String key, final SortDirection direction) {
        return new SortOption(ef.sortByAttribute(key), direction);
    }

    private SortOption thingIdAsc() {
        return new SortOption(ef.sortByThingId(), SortDirection.ASC);
    }

    private Thing createThing(final ThingId thingId, final String secret, final int pin) {
        return createThing(thingId)
                .setAttributes(ThingsModelFactory.newAttributesBuilder()
                        .set("public", "pub")
                        .set("secret", secret)
                        .set("config", JsonObject.newBuilder().set("pin", pin).build())
                        .build())
                .setFeatures(Features.newBuilder()
                        .set(Feature.newBuilder()
                                .properties(JsonObject.newBuilder().set("on", pin).build())
                                .desiredProperties(JsonObject.newBuilder().set("on", pin).build())
                                .withId(FEATURE_ID)
                                .build())
                        .build());
    }

    private static ThingId thingId(final String name) {
        return TestConstants.thingId(TestConstants.Thing.NAMESPACE, name);
    }

    private static Policy policy(final boolean secretReadableForMixed) {
        final String mixedRevokes = secretReadableForMixed ? "" : """
                ,"thing:/attributes/secret": { "grant": [], "revoke": ["READ"] }""";
        return PoliciesModelFactory.newPolicy("""
                {
                  "policyId": "%s",
                  "revision": 1,
                  "entries": {
                    "PUBLIC": {
                      "subjects": { "%s": { "type": "generated" } },
                      "resources": {
                        "thing:/thingId": { "grant": ["READ"], "revoke": [] },
                        "thing:/policyId": { "grant": ["READ"], "revoke": [] },
                        "thing:/attributes/public": { "grant": ["READ"], "revoke": [] }
                      }
                    },
                    "SECRET_REVOKED": {
                      "subjects": { "%s": { "type": "generated" } },
                      "resources": {
                        "thing:/": { "grant": ["READ"], "revoke": [] },
                        "thing:/attributes/secret": { "grant": [], "revoke": ["READ"] }
                      }
                    },
                    "PIN_REVOKED": {
                      "subjects": { "%s": { "type": "generated" } },
                      "resources": {
                        "thing:/": { "grant": ["READ"], "revoke": [] },
                        "thing:/attributes/config/pin": { "grant": [], "revoke": ["READ"] }
                      }
                    },
                    "FULL": {
                      "subjects": { "%s": { "type": "generated" } },
                      "resources": {
                        "thing:/": { "grant": ["READ"], "revoke": [] }
                      }
                    },
                    "FEATURE_PROPERTY": {
                      "subjects": { "%s": { "type": "generated" } },
                      "resources": {
                        "thing:/thingId": { "grant": ["READ"], "revoke": [] },
                        "thing:/features/%s/properties/on": { "grant": ["READ"], "revoke": [] }
                      }
                    },
                    "MIXED": {
                      "subjects": { "%s": { "type": "generated" } },
                      "resources": {
                        "thing:/": { "grant": ["READ"], "revoke": [] }%s
                      }
                    }
                  }
                }
                """.formatted(POLICY_ID, SUBJECT_PUBLIC, SUBJECT_SECRET_REVOKED, SUBJECT_PIN_REVOKED, SUBJECT_FULL,
                SUBJECT_FEATURE_PROPERTY, FEATURE_ID, SUBJECT_MIXED, mixedRevokes));
    }

}
