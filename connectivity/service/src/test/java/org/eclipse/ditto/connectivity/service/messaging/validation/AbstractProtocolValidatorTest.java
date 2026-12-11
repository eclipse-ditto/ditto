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
package org.eclipse.ditto.connectivity.service.messaging.validation;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import org.apache.pekko.actor.ActorSystem;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.connectivity.model.Connection;
import org.eclipse.ditto.connectivity.model.ConnectionConfigurationInvalidException;
import org.eclipse.ditto.connectivity.model.ConnectionType;
import org.eclipse.ditto.connectivity.model.Source;
import org.eclipse.ditto.connectivity.model.Target;
import org.eclipse.ditto.connectivity.service.config.ConnectivityConfig;
import org.eclipse.ditto.placeholders.Placeholder;
import org.junit.Test;

/**
 * Tests the template validation of {@link AbstractProtocolValidator}.
 */
public final class AbstractProtocolValidatorTest {

    private static final AbstractProtocolValidator UNDER_TEST = new TestValidator();

    @Test
    public void validateTemplateWrapsOtherRuntimeExceptions() {
        assertThatExceptionOfType(ConnectionConfigurationInvalidException.class)
                .isThrownBy(() -> UNDER_TEST.validateTemplate("{{ failing:name }}", DittoHeaders.empty(),
                        new FailingPlaceholder()))
                .withCauseInstanceOf(IllegalStateException.class);
    }

    @Test
    public void validateTemplateAndReplaceWrapsOtherRuntimeExceptions() {
        assertThatExceptionOfType(ConnectionConfigurationInvalidException.class)
                .isThrownBy(() -> UNDER_TEST.validateTemplateAndReplace("{{ failing:name }}", DittoHeaders.empty(),
                        "dummy", new FailingPlaceholder()))
                .withCauseInstanceOf(IllegalStateException.class);
    }

    /**
     * Placeholder which fails with an exception that is not a DittoRuntimeException.
     */
    private static final class FailingPlaceholder implements Placeholder<Object> {

        @Override
        public String getPrefix() {
            return "failing";
        }

        @Override
        public List<String> getSupportedNames() {
            return Collections.singletonList("name");
        }

        @Override
        public boolean supports(final String name) {
            throw new IllegalStateException("placeholder failed");
        }

        @Override
        public List<String> resolveValues(final Object placeholderSource, final String name) {
            return Collections.emptyList();
        }

    }

    private static final class TestValidator extends AbstractProtocolValidator {

        @Override
        public ConnectionType type() {
            return ConnectionType.AMQP_10;
        }

        @Override
        public void validate(final Connection connection, final DittoHeaders dittoHeaders,
                final ActorSystem actorSystem, final ConnectivityConfig connectivityConfig) {
            // not needed for these tests
        }

        @Override
        protected void validateSource(final Source source, final DittoHeaders dittoHeaders,
                final Supplier<String> sourceDescription) {
            // not needed for these tests
        }

        @Override
        protected void validateTarget(final Target target, final DittoHeaders dittoHeaders,
                final Supplier<String> targetDescription) {
            // not needed for these tests
        }

    }

}
