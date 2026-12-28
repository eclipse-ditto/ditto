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

import org.eclipse.ditto.json.JsonPointer;
import org.junit.Test;

public final class TagRulesTest {

    @Test
    public void aKeyNamesTheThingFieldItRecords() {
        assertThat(TagRules.fieldOf("attributes/building")).contains(JsonPointer.of("/attributes/building"));
        assertThat(TagRules.fieldOf("/attributes/building")).contains(JsonPointer.of("/attributes/building"));
        assertThat(TagRules.fieldOf("env")).contains(JsonPointer.of("/env"));
        assertThat(TagRules.fieldOf("attributes/my room")).contains(JsonPointer.of("/attributes/my room"));
    }

    @Test
    public void aKeyMustBeAThingPath() {
        assertThat(TagRules.fieldOf("attributes//x")).isEmpty();
        assertThat(TagRules.fieldOf("/")).isEmpty();
        assertThat(TagRules.fieldOf("")).isEmpty();
    }
}
