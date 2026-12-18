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
package org.eclipse.ditto.thingsearch.service.persistence.read.expression.visitors;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.bson.BsonDocument;
import org.bson.conversions.Bson;
import org.eclipse.ditto.internal.utils.persistence.mongo.BsonUtil;
import org.eclipse.ditto.rql.query.SortDirection;
import org.eclipse.ditto.rql.query.SortOption;
import org.eclipse.ditto.rql.query.expression.SortFieldExpression;
import org.eclipse.ditto.rql.query.expression.ThingsFieldExpressionFactory;
import org.eclipse.ditto.thingsearch.service.persistence.PersistenceConstants;
import org.junit.Test;

/**
 * Unit tests for {@link GetSortRestrictionBsonVisitor}.
 */
public final class GetSortRestrictionBsonVisitorTest {

    private static final List<String> SUBJECTS = List.of("test:subject");
    private static final String GRANTED = PersistenceConstants.FIELD_GRANTED;
    private static final String REVOKED = PersistenceConstants.FIELD_REVOKED;

    private static final ThingsFieldExpressionFactory EF = ThingsFieldExpressionFactory.of(
            Map.of("thingId", "_id", "namespace", "_namespace", "policyId", "/policyId",
                    "_modified", "/_modified", "definition", "/definition"));

    @Test
    public void noRestrictionWithoutAuthorizationSubjects() {
        assertThat(GetSortRestrictionBsonVisitor.apply(sortOptions(EF.sortByAttribute("secret")), null)).isEmpty();
    }

    @Test
    public void noRestrictionWithoutSortOptions() {
        assertThat(GetSortRestrictionBsonVisitor.apply(List.of(), SUBJECTS)).isEmpty();
    }

    @Test
    public void noRestrictionForRootLevelFields() {
        assertThat(GetSortRestrictionBsonVisitor.apply(
                sortOptions(EF.sortByThingId(), EF.sortBy("namespace")), SUBJECTS)).isEmpty();
    }

    @Test
    public void attributeIsRestrictedToReadableNonObjectValues() {
        final String json = restrictionJson(EF.sortByAttribute("secret"));

        assertThat(json)
                .contains("\"p.attributes.secret." + REVOKED + "\": {\"$nin\": [\"test:subject\"]}")
                .contains("\"p.attributes.secret." + GRANTED + "\": {\"$in\": [\"test:subject\"]}")
                .contains("\"p.attributes." + REVOKED + "\": {\"$nin\": [\"test:subject\"]}")
                .contains("\"p." + GRANTED + "\": {\"$in\": [\"test:subject\"]}")
                .contains("\"t.attributes.secret\": {\"$not\": {\"$type\": 3}}");
    }

    @Test
    public void featureFieldsAreRestricted() {
        assertThat(restrictionJson(EF.sortByFeatureProperty("lamp", "on")))
                .contains("\"p.features.lamp.properties.on." + REVOKED + "\"")
                .contains("\"t.features.lamp.properties.on\": {\"$not\": {\"$type\": 3}}");
        assertThat(restrictionJson(EF.sortByFeatureDesiredProperty("lamp", "on")))
                .contains("\"p.features.lamp.desiredProperties.on." + REVOKED + "\"")
                .contains("\"t.features.lamp.desiredProperties.on\": {\"$not\": {\"$type\": 3}}");
    }

    @Test
    public void thingLevelPointerFieldsAreRestricted() {
        assertThat(restrictionJson(EF.sortBy("policyId")))
                .contains("\"p.policyId." + REVOKED + "\"")
                .contains("\"t.policyId\": {\"$not\": {\"$type\": 3}}");
        assertThat(restrictionJson(EF.sortBy("_modified")))
                .contains("\"p._modified." + REVOKED + "\"")
                .contains("\"t._modified\": {\"$not\": {\"$type\": 3}}");
        assertThat(restrictionJson(EF.sortByDefinition()))
                .contains("\"p.definition." + REVOKED + "\"");
    }

    @Test
    public void restrictedValuePathIsTheSortKeyAlsoForProblematicKeyCharacters() {
        for (final SortFieldExpression expression : List.of(EF.sortByAttribute("$my.attr"),
                EF.sortByFeatureProperty("~lamp.with.dots", "$on.off"),
                EF.sortByFeatureDesiredProperty("~lamp.with.dots", "$on.off"))) {

            final String sortKey = GetSortBsonVisitor.path(expression);

            assertThat(sortKey).doesNotContain("$");
            assertThat(restrictionJson(expression)).contains("\"" + sortKey + "\": {\"$not\": {\"$type\": 3}}");
        }
    }

    @Test
    public void everyRestrictedSortFieldIsRestricted() {
        final Optional<Bson> restriction = GetSortRestrictionBsonVisitor.apply(
                sortOptions(EF.sortByAttribute("a"), EF.sortByThingId(), EF.sortByAttribute("b")), SUBJECTS);

        assertThat(restriction).isPresent();
        final BsonDocument document = BsonUtil.toBsonDocument(restriction.get());
        assertThat(document.getArray("$and")).hasSize(2);
        assertThat(document.toJson()).contains("\"t.attributes.a\"").contains("\"t.attributes.b\"");
    }

    private static String restrictionJson(final SortFieldExpression expression) {
        final Optional<Bson> restriction =
                GetSortRestrictionBsonVisitor.apply(sortOptions(expression), SUBJECTS);
        assertThat(restriction).isPresent();
        return BsonUtil.toBsonDocument(restriction.get()).toJson();
    }

    private static List<SortOption> sortOptions(final SortFieldExpression... expressions) {
        return Arrays.stream(expressions)
                .map(expression -> new SortOption(expression, SortDirection.ASC))
                .toList();
    }

}
