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
package org.eclipse.ditto.timeseries.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.eclipse.ditto.base.model.exceptions.DittoJsonException;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonMissingFieldException;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.junit.Test;

import nl.jqno.equalsverifier.EqualsVerifier;

/**
 * Unit tests for {@link ImmutableWotTimeseriesAnnotation}.
 */
public final class ImmutableWotTimeseriesAnnotationTest {

    private static Map<String, String> sampleTags() {
        final Map<String, String> map = new LinkedHashMap<>();
        map.put("attributes/building", "{{ thing-json:attributes/building }}");
        map.put("environment", "production");
        return map;
    }

    @Test
    public void hashCodeAndEqualsContract() {
        EqualsVerifier.forClass(ImmutableWotTimeseriesAnnotation.class)
                .usingGetClass()
                .verify();
    }

    @Test
    public void factoryCreatesInstanceWithIngestAndTags() {
        final WotTimeseriesAnnotation underTest =
                WotTimeseriesAnnotation.of(Ingest.ALL, sampleTags());

        assertThat((Object) underTest.getIngest()).isEqualTo(Ingest.ALL);
        assertThat(underTest.isIngestEnabled()).isTrue();
        final Map<String, String> tags = underTest.getTags();
        assertThat(tags).containsAllEntriesOf(sampleTags());
    }

    @Test
    public void factoryAcceptsEmptyTags() {
        final WotTimeseriesAnnotation underTest =
                WotTimeseriesAnnotation.of(Ingest.NONE, Collections.emptyMap());

        assertThat(underTest.getTags()).isEmpty();
        assertThat(underTest.isIngestEnabled()).isFalse();
    }

    @Test
    public void factoryRejectsNullIngest() {
        assertThatNullPointerException().isThrownBy(() ->
                WotTimeseriesAnnotation.of(null, Collections.emptyMap()));
    }

    @Test
    public void factoryRejectsNullTags() {
        assertThatNullPointerException().isThrownBy(() ->
                WotTimeseriesAnnotation.of(Ingest.ALL, null));
    }

    @Test
    public void getTagsReturnsAnUnmodifiableMap() {
        final WotTimeseriesAnnotation underTest =
                WotTimeseriesAnnotation.of(Ingest.ALL, sampleTags());

        final Map<String, String> tags = underTest.getTags();
        assertThat(tags).isUnmodifiable();
    }

    @Test
    public void factoryDefensivelyCopiesTags() {
        final Map<String, String> mutable = new LinkedHashMap<>();
        mutable.put("attributes/building", "A");
        final WotTimeseriesAnnotation underTest =
                WotTimeseriesAnnotation.of(Ingest.ALL, mutable);

        mutable.put("attributes/floor", "9");

        assertThat(underTest.getTags()).containsOnlyKeys("attributes/building");
    }

    // --- toJson / fromJson round-trip ---

    @Test
    public void toJsonContainsIngestAndTags() {
        final WotTimeseriesAnnotation underTest =
                WotTimeseriesAnnotation.of(Ingest.ALL, sampleTags());

        final JsonObject json = underTest.toJson();

        assertThat(json.getValue("ingest")).contains(JsonValue.of("ALL"));
        assertThat(json.getValue("tags")).isPresent();
    }

    @Test
    public void toJsonOmitsTagsWhenEmpty() {
        final WotTimeseriesAnnotation underTest =
                WotTimeseriesAnnotation.of(Ingest.NONE, Collections.emptyMap());

        final JsonObject json = underTest.toJson();

        assertThat(json.contains("tags")).isFalse();
    }

    @Test
    public void roundTripPreservesAllFields() {
        final WotTimeseriesAnnotation original =
                WotTimeseriesAnnotation.of(Ingest.ALL, sampleTags());

        final WotTimeseriesAnnotation reconstructed =
                WotTimeseriesAnnotation.fromJson(original.toJson());

        assertThat(reconstructed).isEqualTo(original);
    }

    @Test
    public void fromJsonRejectsMissingIngest() {
        final JsonObject json = JsonFactory.newObjectBuilder().build();

        assertThatExceptionOfType(JsonMissingFieldException.class)
                .isThrownBy(() -> WotTimeseriesAnnotation.fromJson(json));
    }

    @Test
    public void fromJsonRejectsUnknownIngestValue() {
        final JsonObject json = JsonFactory.newObjectBuilder()
                .set("ingest", "OPPORTUNISTIC")
                .build();

        assertThatExceptionOfType(DittoJsonException.class)
                .isThrownBy(() -> WotTimeseriesAnnotation.fromJson(json))
                .withMessageContaining("OPPORTUNISTIC");
    }

    @Test
    public void fromJsonRejectsNonStringTagValue() {
        final JsonObject tagsJson = JsonFactory.newObjectBuilder().set("attributes/floor", 2).build();
        final JsonObject json = JsonFactory.newObjectBuilder()
                .set("ingest", "ALL")
                .set("tags", tagsJson)
                .build();

        assertThatExceptionOfType(DittoJsonException.class)
                .isThrownBy(() -> WotTimeseriesAnnotation.fromJson(json));
    }

    @Test
    public void fromJsonRejectsNullInput() {
        assertThatNullPointerException()
                .isThrownBy(() -> WotTimeseriesAnnotation.fromJson(null));
    }

    @Test
    public void fromJsonAcceptsAnnotationWithoutTags() {
        final JsonObject json = JsonFactory.newObjectBuilder().set("ingest", "ALL").build();

        final WotTimeseriesAnnotation underTest = WotTimeseriesAnnotation.fromJson(json);

        assertThat(underTest.getTags()).isEmpty();
    }

    // --- findInProperty ---

    @Test
    public void findInPropertyExtractsAnnotationFromPropertySchema() {
        final JsonObject propertySchema = JsonFactory.newObjectBuilder()
                .set("type", "number")
                .set("unit", "cel")
                .set(WotTimeseriesAnnotation.EXTENSION_KEY, JsonFactory.newObjectBuilder()
                        .set("ingest", "ALL")
                        .build())
                .build();

        final Optional<WotTimeseriesAnnotation> found =
                WotTimeseriesAnnotation.findInProperty(propertySchema);

        assertThat(found).isPresent();
        assertThat((Object) found.get().getIngest()).isEqualTo(Ingest.ALL);
    }

    @Test
    public void findInPropertyReturnsEmptyWhenAnnotationAbsent() {
        final JsonObject propertySchema = JsonFactory.newObjectBuilder()
                .set("type", "number")
                .build();

        final Optional<WotTimeseriesAnnotation> found =
                WotTimeseriesAnnotation.findInProperty(propertySchema);

        assertThat(found).isEmpty();
    }

    @Test
    public void findInPropertyIgnoresNonObjectAnnotationValue() {
        // A malformed model where the extension key is set to a string. We treat this as
        // "no annotation" rather than throwing, since the ThingModel-validator catches that case
        // separately.
        final JsonObject propertySchema = JsonFactory.newObjectBuilder()
                .set(WotTimeseriesAnnotation.EXTENSION_KEY, "not-an-object")
                .build();

        final Optional<WotTimeseriesAnnotation> found =
                WotTimeseriesAnnotation.findInProperty(propertySchema);

        assertThat(found).isEmpty();
    }

    @Test
    public void findInPropertyRejectsNullInput() {
        assertThatNullPointerException()
                .isThrownBy(() -> WotTimeseriesAnnotation.findInProperty(null));
    }

    @Test
    public void toStringIncludesAllFields() {
        final WotTimeseriesAnnotation underTest =
                WotTimeseriesAnnotation.of(Ingest.ALL, sampleTags());

        final String s = underTest.toString();

        assertThat(s).contains("ALL").contains("attributes/building");
    }

    @Test
    public void timeIsEmptyByDefault() {
        final WotTimeseriesAnnotation underTest = WotTimeseriesAnnotation.of(Ingest.ALL, sampleTags());

        assertThat(underTest.getTime()).isEmpty();
        assertThat(underTest.resolveTimePath("env", TEMPERATURE)).isEmpty();
    }

    @Test
    public void fromJsonReadsTime() {
        final JsonObject json = JsonFactory.newObjectBuilder()
                .set("ingest", "ALL")
                .set("time", "../updatedAt")
                .build();

        assertThat(WotTimeseriesAnnotation.fromJson(json).getTime()).contains("../updatedAt");
    }

    @Test
    public void roundTripPreservesTime() {
        final WotTimeseriesAnnotation original = WotTimeseriesAnnotation.of(Ingest.ALL, sampleTags(),
                "features/{{ feature:id }}/properties/status/updatedAt");

        final JsonObject json = original.toJson();

        assertThat(json.getValue("time"))
                .contains(JsonValue.of("features/{{ feature:id }}/properties/status/updatedAt"));
        assertThat(WotTimeseriesAnnotation.fromJson(json)).isEqualTo(original);
    }

    @Test
    public void resolvesRelativeTimeAgainstTheAnnotatedProperty() {
        assertThat(timeOf("../updatedAt").resolveTimePath("env", TEMPERATURE))
                .contains(JsonPointer.of("/features/env/properties/status/updatedAt"));
        assertThat(timeOf("../../meta/measuredAt").resolveTimePath("env", TEMPERATURE))
                .contains(JsonPointer.of("/features/env/properties/meta/measuredAt"));
        assertThat(timeOf("../../../../../attributes/measuredAt").resolveTimePath("env", TEMPERATURE))
                .contains(JsonPointer.of("/attributes/measuredAt"));
    }

    @Test
    public void resolvesTimeFromTheThingRootWithTheFeatureId() {
        for (final String time : new String[] {"features/{{ feature:id }}/properties/status/updatedAt",
                "/features/{{feature:id}}/properties/status/updatedAt"}) {
            assertThat(timeOf(time).resolveTimePath("heating-2", JsonPointer.of("/features/heating-2/properties/x")))
                    .as(time)
                    .contains(JsonPointer.of("/features/heating-2/properties/status/updatedAt"));
        }
        assertThat(timeOf("attributes/measuredAt").resolveTimePath("env", TEMPERATURE))
                .contains(JsonPointer.of("/attributes/measuredAt"));
    }

    @Test
    public void resolvingRelativeTimeToNoAttributeOrFeaturePropertyFails() {
        for (final String time : new String[] {"../../../../../../updatedAt", "../../../../../thingId",
                "../../../definition", "../../../../env/properties"}) {
            assertThatExceptionOfType(IllegalArgumentException.class)
                    .as(time)
                    .isThrownBy(() -> timeOf(time).resolveTimePath("env", TEMPERATURE));
        }
    }

    @Test
    public void toJsonOmitsTimeWhenNotDeclared() {
        assertThat(WotTimeseriesAnnotation.of(Ingest.ALL, sampleTags()).toJson().contains("time")).isFalse();
    }

    @Test
    public void fromJsonRejectsTimeThatIsNoPropertyPath() {
        for (final JsonValue time : new JsonValue[] {
                JsonValue.of("{{ thing-json:features/env/properties/status/updatedAt }}"),
                JsonValue.of("{{ feature:id }}/updatedAt"),
                JsonValue.of("features/{{ thing:id }}/properties/updatedAt"),
                JsonValue.of("features/x{{ feature:id }}/properties/updatedAt"),
                JsonValue.of("status/updatedAt"),
                JsonValue.of("thingId"),
                JsonValue.of("attributes"),
                JsonValue.of("features/env"),
                JsonValue.of("features/env/definition"),
                JsonValue.of("features/{{ feature:id }}/properties"),
                JsonValue.of("/"),
                JsonValue.of(".."),
                JsonValue.of("../"),
                JsonValue.of("/../updatedAt"),
                JsonValue.of("./updatedAt"),
                JsonValue.of("../status/../updatedAt"),
                JsonValue.of("features//properties"),
                JsonValue.of("../status//updatedAt"),
                JsonValue.of(""),
                JsonValue.of(1),
                JsonValue.nullLiteral()}) {
            final JsonObject json = JsonFactory.newObjectBuilder().set("ingest", "ALL").set("time", time).build();

            assertThatExceptionOfType(DittoJsonException.class)
                    .as("time %s", time)
                    .isThrownBy(() -> WotTimeseriesAnnotation.fromJson(json));
        }
    }

    @Test
    public void ingestIntervalIsEmptyForNamedModes() {
        assertThat(WotTimeseriesAnnotation.of(Ingest.ALL, sampleTags()).getIngestInterval()).isEmpty();
        assertThat(WotTimeseriesAnnotation.fromJson(JsonFactory.newObjectBuilder().set("ingest", "NONE").build())
                .getIngestInterval()).isEmpty();
    }

    @Test
    public void fromJsonReadsIngestIntervalInEveryUnit() {
        assertThat(intervalOf("30s")).isEqualTo(Duration.ofSeconds(30));
        assertThat(intervalOf("15m")).isEqualTo(Duration.ofMinutes(15));
        assertThat(intervalOf("6h")).isEqualTo(Duration.ofHours(6));
        assertThat(intervalOf("1d")).isEqualTo(Duration.ofDays(1));
    }

    @Test
    public void ingestIntervalEnablesIngestion() {
        final WotTimeseriesAnnotation underTest =
                WotTimeseriesAnnotation.fromJson(JsonFactory.newObjectBuilder().set("ingest", "6h").build());

        assertThat((Object) underTest.getIngest()).isEqualTo(Ingest.ALL);
        assertThat(underTest.isIngestEnabled()).isTrue();
    }

    @Test
    public void fromJsonRejectsInvalidIngestIntervals() {
        for (final String invalid : new String[]{"0h", "-6h", "6", "h", "6H", "6 h", " 6h", "1.5h", "06h", "6w",
                "PT6H", "6hh", "1234567890s", ""}) {
            final JsonObject json = JsonFactory.newObjectBuilder().set("ingest", invalid).build();

            assertThatExceptionOfType(DittoJsonException.class)
                    .as("ingest <%s>", invalid)
                    .isThrownBy(() -> WotTimeseriesAnnotation.fromJson(json));
        }
    }

    @Test
    public void toJsonWritesIngestIntervalInTheLargestWholeUnit() {
        assertThat(ingestJsonOf(Duration.ofHours(6))).isEqualTo("6h");
        assertThat(ingestJsonOf(Duration.ofHours(24))).isEqualTo("1d");
        assertThat(ingestJsonOf(Duration.ofMinutes(90))).isEqualTo("90m");
        assertThat(ingestJsonOf(Duration.ofSeconds(61))).isEqualTo("61s");
    }

    @Test
    public void roundTripPreservesIngestInterval() {
        final WotTimeseriesAnnotation original =
                WotTimeseriesAnnotation.of(Ingest.ALL, Duration.ofHours(6), null, sampleTags(), "../measuredAt");

        assertThat(WotTimeseriesAnnotation.fromJson(original.toJson())).isEqualTo(original);
    }

    @Test
    public void factoryRejectsIngestIntervalThatIsNoPositiveWholeNumberOfSeconds() {
        for (final Duration invalid : new Duration[]{Duration.ZERO, Duration.ofHours(-6), Duration.ofMillis(1500)}) {
            assertThatExceptionOfType(IllegalArgumentException.class)
                    .as("interval %s", invalid)
                    .isThrownBy(() -> WotTimeseriesAnnotation.of(Ingest.ALL, invalid, null, sampleTags(), null));
        }
    }

    @Test
    public void factoryWithoutIngestIntervalStoresEveryValue() {
        final WotTimeseriesAnnotation underTest =
                WotTimeseriesAnnotation.of(Ingest.ALL, null, null, sampleTags(), null);

        assertThat(underTest.getIngestInterval()).isEmpty();
        assertThat(underTest.toJson().getValue("ingest")).contains(JsonValue.of("ALL"));
    }

    @Test
    public void retentionIsEmptyByDefault() {
        assertThat(WotTimeseriesAnnotation.of(Ingest.ALL, sampleTags()).getRetention()).isEmpty();
        assertThat(WotTimeseriesAnnotation.fromJson(JsonFactory.newObjectBuilder().set("ingest", "ALL").build())
                .getRetention()).isEmpty();
    }

    @Test
    public void fromJsonReadsRetention() {
        final WotTimeseriesAnnotation underTest = WotTimeseriesAnnotation.fromJson(JsonFactory.newObjectBuilder()
                .set("ingest", "6h")
                .set("retention", "3650d")
                .build());

        assertThat(underTest.getRetention()).contains(Duration.ofDays(3650));
        assertThat(underTest.getIngestInterval()).contains(Duration.ofHours(6));
    }

    @Test
    public void fromJsonRejectsInvalidRetention() {
        for (final JsonValue invalid : new JsonValue[]{JsonValue.of("0d"), JsonValue.of("10y"), JsonValue.of("P10Y"),
                JsonValue.of(""), JsonValue.of(3650), JsonValue.nullLiteral(), JsonValue.of(true)}) {
            final JsonObject json = JsonFactory.newObjectBuilder().set("ingest", "ALL").set("retention", invalid)
                    .build();

            assertThatExceptionOfType(DittoJsonException.class)
                    .as("retention %s", invalid)
                    .isThrownBy(() -> WotTimeseriesAnnotation.fromJson(json));
        }
    }

    @Test
    public void roundTripPreservesRetention() {
        final WotTimeseriesAnnotation original =
                WotTimeseriesAnnotation.of(Ingest.ALL, null, Duration.ofDays(365), sampleTags(), "../measuredAt");

        assertThat(original.toJson().getValue("retention")).contains(JsonValue.of("365d"));
        assertThat(WotTimeseriesAnnotation.fromJson(original.toJson())).isEqualTo(original);
    }

    @Test
    public void retentionWithNoneIsKeptButIngestIntervalWithNoneIsRejected() {
        assertThat(WotTimeseriesAnnotation.of(Ingest.NONE, null, Duration.ofDays(1), sampleTags(), null)
                .getRetention()).contains(Duration.ofDays(1));
        assertThatExceptionOfType(IllegalArgumentException.class).isThrownBy(() ->
                WotTimeseriesAnnotation.of(Ingest.NONE, Duration.ofHours(6), null, sampleTags(), null));
    }

    @Test
    public void factoryRejectsRetentionThatIsNoPositiveWholeNumberOfSeconds() {
        for (final Duration invalid : new Duration[]{Duration.ZERO, Duration.ofDays(-1), Duration.ofMillis(10)}) {
            assertThatExceptionOfType(IllegalArgumentException.class)
                    .as("retention %s", invalid)
                    .isThrownBy(() -> WotTimeseriesAnnotation.of(Ingest.ALL, null, invalid, sampleTags(), null));
        }
    }

    private static Duration intervalOf(final String ingest) {
        return WotTimeseriesAnnotation.fromJson(JsonFactory.newObjectBuilder().set("ingest", ingest).build())
                .getIngestInterval()
                .orElseThrow(AssertionError::new);
    }

    private static String ingestJsonOf(final Duration interval) {
        return WotTimeseriesAnnotation.of(Ingest.ALL, interval, null, Collections.<String, String>emptyMap(), null)
                .toJson()
                .getValueOrThrow(WotTimeseriesAnnotation.JsonFields.INGEST);
    }

    private static final JsonPointer TEMPERATURE = JsonPointer.of("/features/env/properties/status/temperature");

    private static WotTimeseriesAnnotation timeOf(final String time) {
        return WotTimeseriesAnnotation.of(Ingest.ALL, Collections.<String, String>emptyMap(), time);
    }
}
