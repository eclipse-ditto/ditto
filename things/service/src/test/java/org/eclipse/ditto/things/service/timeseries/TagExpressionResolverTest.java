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
package org.eclipse.ditto.things.service.timeseries;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import org.eclipse.ditto.json.JsonArray;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.placeholders.UnresolvedPlaceholderException;
import org.junit.Test;

public final class TagExpressionResolverTest {

    private static final JsonObject THING_JSON = JsonObject.newBuilder()
            .set("attributes", JsonObject.newBuilder()
                    .set("floor", 2)
                    .set("floorText", "2")
                    .set("heated", true)
                    .set("building", "a")
                    .set("rooms", JsonArray.of(JsonValue.of(4), JsonValue.of(5)))
                    .set("labels", JsonArray.of(JsonValue.of("x"), JsonValue.of("y")))
                    .set("address", JsonObject.newBuilder().set("city", "Berlin").build())
                    .set("removed", JsonValue.nullLiteral())
                    .set("sparse", JsonArray.of(JsonValue.nullLiteral(), JsonValue.of(1)))
                    .build())
            .build();

    private final TagExpressionResolver underTest = new TagExpressionResolver(THING_JSON);

    @Test
    public void singlePlaceholderKeepsTheJsonType() {
        assertThat(resolve("attributes/floor", "{{ thing-json:attributes/floor }}")).contains(JsonValue.of(2));
        assertThat(resolve("attributes/heated", "{{thing-json:attributes/heated}}")).contains(JsonValue.of(true));
        assertThat(resolve("attributes/floorText", "{{ thing-json:attributes/floorText }}"))
                .contains(JsonValue.of("2"));
    }

    @Test
    public void aPrefixInTheApprovedPointerIsPartOfTheFieldName() {
        final String field = "thing-json:attributes/floor";
        assertThat(resolve(field, "{{ thing-json:" + field + " }}")).isEmpty();
    }

    @Test
    public void equivalentPointersPreserveTheNumericValue() {
        assertThat(resolve("attributes/floor", "{{ thing-json: /attributes/floor }}")).contains(JsonValue.of(2));
    }

    @Test
    public void arrayFieldResolvesToItsFirstElementLikeThePlaceholder() {
        assertThat(resolve("attributes/rooms", "{{ thing-json:attributes/rooms }}")).contains(JsonValue.of(4));
        assertThat(resolve("attributes/labels", "{{ thing-json:attributes/labels }}")).contains(JsonValue.of("x"));
        assertThat(resolve("attributes/labels", "{{ thing-json:attributes/labels }}-x")).contains(JsonValue.of("x-x"));
    }

    @Test
    public void expressionWithMoreThanThePlaceholderIsAString() {
        assertThat(resolve("attributes/floor", "floor-{{ thing-json:attributes/floor }}"))
                .contains(JsonValue.of("floor-2"));
        assertThat(resolve("attributes/building", "{{ thing-json:attributes/building | fn:upper() }}"))
                .contains(JsonValue.of("A"));
    }

    @Test
    public void objectFieldIsStoredAsJsonString() {
        assertThat(resolve("attributes/address", "{{ thing-json:attributes/address }}"))
                .contains(JsonValue.of("{\"city\":\"Berlin\"}"));
    }

    @Test
    public void missingOrNullFieldResolvesToNothing() {
        assertThat(resolve("attributes/unknown", "{{ thing-json:attributes/unknown }}")).isEmpty();
        assertThat(resolve("attributes/removed", "{{ thing-json:attributes/removed }}")).isEmpty();
    }

    @Test
    public void nullArrayElementIsAStringLikeInAnyOtherExpression() {
        assertThat(resolve("attributes/sparse", "{{ thing-json:attributes/sparse }}")).contains(JsonValue.of("null"));
        assertThat(resolve("attributes/sparse", "{{ thing-json:attributes/sparse }}-x"))
                .contains(JsonValue.of("null-x"));
    }

    @Test
    public void readingAnotherFieldFailsBeforeItsValueIsRead() {
        assertThatExceptionOfType(TagExpressionResolver.OtherFieldException.class)
                .isThrownBy(() -> underTest.resolve("{{ thing-json:attributes/building }}",
                        JsonPointer.of("attributes/floor")));
        assertThatExceptionOfType(TagExpressionResolver.OtherFieldException.class)
                .isThrownBy(() -> resolve("attributes/floor",
                        "{{ thing-json:attributes/floor }}-{{ thing-json:attributes/building }}"));
    }

    @Test
    public void aFunctionArgumentCannotReadAnotherField() {
        assertThat(resolveOrNothing("{{ thing-json:attributes/unknown | fn:default(thing-json:attributes/building) }}",
                "attributes/unknown")).isEmpty();
    }

    @Test
    public void quotedTextIsNotAFieldLookup() {
        assertThat(underTest.resolve("{{ thing-json:attributes/unknown | fn:default('thing-json:attributes/x') }}",
                JsonPointer.of("attributes/unknown"))).contains(JsonValue.of("thing-json:attributes/x"));
    }

    private java.util.Optional<JsonValue> resolve(final String field, final String expression) {
        return underTest.resolve(expression, JsonPointer.of(field));
    }

    private java.util.Optional<JsonValue> resolveOrNothing(final String expression, final String field) {
        try {
            return underTest.resolve(expression, JsonPointer.of(field));
        } catch (final RuntimeException e) {
            return java.util.Optional.empty();
        }
    }

    @Test
    public void unknownPlaceholderFails() {
        assertThatExceptionOfType(UnresolvedPlaceholderException.class)
                .isThrownBy(() -> resolve("attributes/floor", "{{ thing:id }}"));
    }

}
