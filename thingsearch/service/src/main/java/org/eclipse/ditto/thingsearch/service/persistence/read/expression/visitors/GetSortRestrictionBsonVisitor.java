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

import static java.util.Objects.requireNonNull;
import static org.eclipse.ditto.thingsearch.service.persistence.PersistenceConstants.DESIRED_PROPERTIES;
import static org.eclipse.ditto.thingsearch.service.persistence.PersistenceConstants.FIELD_ATTRIBUTES_PATH;
import static org.eclipse.ditto.thingsearch.service.persistence.PersistenceConstants.FIELD_DEFINITION;
import static org.eclipse.ditto.thingsearch.service.persistence.PersistenceConstants.FIELD_FEATURES_PATH;
import static org.eclipse.ditto.thingsearch.service.persistence.PersistenceConstants.FIELD_THING;
import static org.eclipse.ditto.thingsearch.service.persistence.PersistenceConstants.PROPERTIES;
import static org.eclipse.ditto.thingsearch.service.persistence.PersistenceConstants.SLASH;

import java.util.List;
import java.util.Optional;

import javax.annotation.Nullable;

import org.bson.BsonDocument;
import org.bson.BsonType;
import org.bson.conversions.Bson;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.rql.query.SortOption;
import org.eclipse.ditto.rql.query.expression.visitors.SortFieldExpressionVisitor;

import com.mongodb.client.model.Filters;

/**
 * Creates the filter that restricts a sorted search to the things whose sort values the requester may read.
 * <p>
 * Sorting reveals the order of the sort values, and the cursor of a result page contains the sort values of its last
 * thing. A thing is therefore only part of a sorted result if the requester has {@code READ} on the path of each sort
 * field, checked the same way as for a filter on that field. A thing whose sort value is an object is never part of a
 * sorted result: the order of objects is not defined, and comparing them would reveal fields inside the object which
 * the requester may not read.
 * </p>
 * <p>
 * Root level fields such as the thing ID and the namespace are readable for everyone who finds the thing and are not
 * restricted.
 * </p>
 */
public final class GetSortRestrictionBsonVisitor extends AbstractFieldBsonCreator
        implements SortFieldExpressionVisitor<Bson> {

    private static final BsonDocument NO_RESTRICTION = new BsonDocument();

    private GetSortRestrictionBsonVisitor(final List<String> authorizationSubjectIds) {
        super(requireNonNull(authorizationSubjectIds, "authorizationSubjectIds"));
    }

    /**
     * Creates the filter restricting a sorted search to the things whose sort values the requester may read.
     *
     * @param sortOptions the sort options of the search.
     * @param authorizationSubjectIds the authorization subjects of the requester, or {@code null} for a search
     * without authorization (sudo).
     * @return the filter, or an empty optional if the search needs no restriction.
     */
    public static Optional<Bson> apply(final List<SortOption> sortOptions,
            @Nullable final List<String> authorizationSubjectIds) {

        if (null == authorizationSubjectIds) {
            return Optional.empty();
        }
        final GetSortRestrictionBsonVisitor visitor = new GetSortRestrictionBsonVisitor(authorizationSubjectIds);
        final List<Bson> restrictions = sortOptions.stream()
                .map(sortOption -> sortOption.getSortExpression().acceptSortVisitor(visitor))
                .filter(restriction -> restriction != NO_RESTRICTION)
                .toList();
        if (restrictions.isEmpty()) {
            return Optional.empty();
        } else if (restrictions.size() == 1) {
            return Optional.of(restrictions.get(0));
        } else {
            return Optional.of(Filters.and(restrictions));
        }
    }

    @Override
    public Bson visitAttribute(final String key) {
        return restrict(FIELD_ATTRIBUTES_PATH + key);
    }

    @Override
    public Bson visitFeatureIdProperty(final String featureId, final String property) {
        return restrict(FIELD_FEATURES_PATH + featureId + PROPERTIES + property);
    }

    @Override
    public Bson visitFeatureDefinition(final String featureId) {
        return restrict(FIELD_FEATURES_PATH + featureId + SLASH + FIELD_DEFINITION);
    }

    @Override
    public Bson visitFeatureIdDesiredProperty(final CharSequence featureId, final CharSequence desiredProperty) {
        return restrict(FIELD_FEATURES_PATH + featureId + DESIRED_PROPERTIES + desiredProperty);
    }

    @Override
    Bson visitPointer(final String pointer) {
        return restrict(pointer);
    }

    @Override
    Bson visitRootLevelField(final String fieldName) {
        return NO_RESTRICTION;
    }

    private Bson restrict(final CharSequence key) {
        final JsonPointer pointer = JsonPointer.of(key);
        // $type also matches arrays containing an element of the type; $not also matches absent fields
        final Bson noObjectValue = Filters.not(Filters.type(toDottedPath(FIELD_THING, pointer), BsonType.DOCUMENT));
        return getAuthorizationBson(pointer)
                .map(authorizationBson -> Filters.and(authorizationBson, noObjectValue))
                .orElse(noObjectValue);
    }

}
