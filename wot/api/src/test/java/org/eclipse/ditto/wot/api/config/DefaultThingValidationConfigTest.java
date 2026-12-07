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
package org.eclipse.ditto.wot.api.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.Test;

import com.typesafe.config.ConfigFactory;

import nl.jqno.equalsverifier.EqualsVerifier;

/**
 * Unit test for {@link DefaultThingValidationConfig}.
 */
public final class DefaultThingValidationConfigTest {

    @Test
    public void testHashCodeAndEquals() {
        EqualsVerifier.forClass(DefaultThingValidationConfig.class)
                .usingGetClass()
                .verify();
    }

    @Test
    public void definitionChangeOutsideMigrationIsAllowedByDefault() {
        final DefaultThingValidationConfig underTest =
                DefaultThingValidationConfig.of(ConfigFactory.parseString("thing { }"));

        assertThat(underTest.isForbidThingDefinitionChangeOutsideMigration()).isFalse();
        assertThat(underTest.isForbidThingDescriptionDeletion()).isTrue();
    }

    @Test
    public void definitionChangeOutsideMigrationCanBeForbidden() {
        final DefaultThingValidationConfig underTest = DefaultThingValidationConfig.of(ConfigFactory.parseString(
                "thing.forbid.thing-definition-change-outside-migration = true"));

        assertThat(underTest.isForbidThingDefinitionChangeOutsideMigration()).isTrue();
    }

}
