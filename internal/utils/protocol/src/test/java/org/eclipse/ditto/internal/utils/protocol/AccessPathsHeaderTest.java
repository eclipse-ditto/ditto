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
package org.eclipse.ditto.internal.utils.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.ditto.json.JsonPointer;
import org.junit.Test;

/**
 * Unit test for {@link AccessPathsHeader}.
 */
public final class AccessPathsHeaderTest {

    private static final String HEADER =
            "{\"subjects\":[\"integration:a\",\"integration:b\"],\"paths\":{\"/attributes/x\":[0],\"/attributes/y\":[0,1]},\"root\":[1]}";

    @Test
    public void absentOrEmptyHeaderIsAbsent() {
        assertThat(AccessPathsHeader.parse(null)).isSameAs(AccessPathsHeader.ABSENT);
        assertThat(AccessPathsHeader.parse("")).isSameAs(AccessPathsHeader.ABSENT);
    }

    @Test
    public void parsesSubjectsPathsAndRoot() {
        final AccessPathsHeader header = AccessPathsHeader.parse(HEADER);

        assertThat(header.getMalformedReason()).isEmpty();
        assertThat(header.getPathsBySubject()).isEqualTo(Map.of(
                "integration:a", List.of(JsonPointer.of("/attributes/x"), JsonPointer.of("/attributes/y")),
                "integration:b", List.of(JsonPointer.of("/attributes/y"))));
        assertThat(header.getRootSubjects()).isEqualTo(Set.of("integration:b"));
    }

    @Test
    public void equalHeaderValueIsParsedOnlyOnce() {
        final AccessPathsHeader first = AccessPathsHeader.parse(HEADER);

        assertThat(AccessPathsHeader.parse(HEADER)).isSameAs(first);
        assertThat(AccessPathsHeader.parse(new String(HEADER))).isSameAs(first);
    }

    @Test
    public void differentHeaderValuesAreNotMixedUp() {
        for (int i = 0; i < 2_000; i++) {
            final String subject = "integration:subject-" + i;
            final AccessPathsHeader header =
                    AccessPathsHeader.parse("{\"subjects\":[\"" + subject + "\"],\"paths\":{\"/attributes/a\":[0]}}");

            assertThat(header.getPathsBySubject()).containsOnlyKeys(subject);
        }
    }

    @Test
    public void headerValuesWithEqualHashAreNotMixedUpAndStayCached() {
        // "Aa" and "BB" have the same String.hashCode, so both header values fall into the same cache set
        final String partial = "{\"subjects\":[\"integration:Aa\"],\"paths\":{\"/attributes/a\":[0]}}";
        final String revoked = "{\"subjects\":[\"integration:BB\"],\"paths\":{\"/attributes/a\":[0]}}";
        assertThat(partial.hashCode()).isEqualTo(revoked.hashCode());

        final AccessPathsHeader partialHeader = AccessPathsHeader.parse(partial);
        final AccessPathsHeader revokedHeader = AccessPathsHeader.parse(revoked);

        assertThat(partialHeader.getPathsBySubject()).containsOnlyKeys("integration:Aa");
        assertThat(revokedHeader.getPathsBySubject()).containsOnlyKeys("integration:BB");
        for (int i = 0; i < 3; i++) {
            assertThat(AccessPathsHeader.parse(new String(partial))).isSameAs(partialHeader);
            assertThat(AccessPathsHeader.parse(new String(revoked))).isSameAs(revokedHeader);
        }
    }

    @Test
    public void headerLongerThanCacheLimitIsParsedButNotCached() {
        final StringBuilder paths = new StringBuilder();
        for (int i = 0; paths.length() <= AccessPathsHeader.MAX_CACHED_HEADER_LENGTH; i++) {
            paths.append(i == 0 ? "" : ",").append("\"/attributes/attribute-").append(i).append("\":[0]");
        }
        final String large = "{\"subjects\":[\"integration:a\"],\"paths\":{" + paths + "}}";

        final AccessPathsHeader first = AccessPathsHeader.parse(large);
        final AccessPathsHeader second = AccessPathsHeader.parse(large);

        assertThat(first.getMalformedReason()).isEmpty();
        assertThat(first.getPathsBySubject().get("integration:a")).contains(JsonPointer.of("/attributes/attribute-0"));
        assertThat(second).isNotSameAs(first);
        assertThat(second.getPathsBySubject()).isEqualTo(first.getPathsBySubject());
    }

    @Test
    public void malformedHeaderStaysMalformed() {
        final String malformed = "{\"subjects\":[\"integration:a\"],\"paths\":{\"/attributes/x\":[1]}}";

        assertThat(AccessPathsHeader.parse(malformed).getMalformedReason()).contains("subject index out of range");
        assertThat(AccessPathsHeader.parse(malformed).getMalformedReason()).contains("subject index out of range");
        assertThat(AccessPathsHeader.parse(malformed).getPathsBySubject()).isEmpty();
    }

    @Test
    public void sharedPathsAreReadOnly() {
        final AccessPathsHeader header = AccessPathsHeader.parse(HEADER);

        assertThatExceptionOfType(UnsupportedOperationException.class)
                .isThrownBy(() -> header.getPathsBySubject().put("integration:c", List.of()));
        assertThatExceptionOfType(UnsupportedOperationException.class)
                .isThrownBy(() -> header.getPathsBySubject().get("integration:a").add(JsonPointer.of("/x")));
        assertThatExceptionOfType(UnsupportedOperationException.class)
                .isThrownBy(() -> header.getRootSubjects().add("integration:c"));
    }

}
