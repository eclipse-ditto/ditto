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
package org.eclipse.ditto.connectivity.service.mapping.javascript;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;

import org.junit.Test;

/**
 * Unit tests for {@link SandboxedModuleSourceProvider}.
 */
public final class SandboxedModuleSourceProviderTest {

    private static final URI JAR_MODULE = URI.create(
            "jar:file:/opt/ditto/lib/long.jar!/META-INF/resources/webjars/long/4.0.0/dist/long.js");
    private static final URI MODULE_DIRECTORY = URI.create("file:/opt/ditto/modules/");
    private static final URI OTHER_DIRECTORY = URI.create("file:/opt/other/");

    private final SandboxedModuleSourceProvider underTest =
            new SandboxedModuleSourceProvider(List.of(JAR_MODULE, MODULE_DIRECTORY));

    @Test
    public void allowsModulesBelowModuleDirectory() {
        assertThat(underTest.isContainedInModulePaths(MODULE_DIRECTORY.resolve("protobuf"), MODULE_DIRECTORY))
                .isTrue();
        assertThat(underTest.isContainedInModulePaths(MODULE_DIRECTORY.resolve("lib/util"), MODULE_DIRECTORY))
                .isTrue();
        assertThat(underTest.isContainedInModulePaths(MODULE_DIRECTORY.resolve("./lib/../util"), MODULE_DIRECTORY))
                .isTrue();
    }

    @Test
    public void allowsRelativeModulesNextToJarModule() {
        assertThat(underTest.isContainedInModulePaths(URI.create("long"), JAR_MODULE)).isTrue();
        assertThat(underTest.isContainedInModulePaths(URI.create("long.js"), JAR_MODULE)).isTrue();
    }

    @Test
    public void rejectsAbsoluteModuleIds() {
        assertThat(underTest.isContainedInModulePaths(URI.create("file:///etc/passwd"), null)).isFalse();
        assertThat(underTest.isContainedInModulePaths(URI.create("http://internal-host/x"), null)).isFalse();
        // absolute module IDs "resolved" against a module path stay absolute:
        assertThat(underTest.isContainedInModulePaths(URI.create("file:///etc/passwd"), MODULE_DIRECTORY)).isFalse();
        assertThat(underTest.isContainedInModulePaths(URI.create("http://internal-host/x"), MODULE_DIRECTORY))
                .isFalse();
        assertThat(underTest.isContainedInModulePaths(URI.create("file:///etc/passwd"), JAR_MODULE)).isFalse();
        assertThat(underTest.isContainedInModulePaths(URI.create("http://internal-host/x"), JAR_MODULE)).isFalse();
    }

    @Test
    public void rejectsModulesOutsideModuleDirectory() {
        assertThat(underTest.isContainedInModulePaths(MODULE_DIRECTORY.resolve("/etc/passwd"), MODULE_DIRECTORY))
                .isFalse();
        assertThat(underTest.isContainedInModulePaths(MODULE_DIRECTORY.resolve("x/../../../etc/passwd"),
                MODULE_DIRECTORY)).isFalse();
        assertThat(underTest.isContainedInModulePaths(MODULE_DIRECTORY.resolve("%2e%2e/%2e%2e/etc/passwd"),
                MODULE_DIRECTORY)).isFalse();
        assertThat(underTest.isContainedInModulePaths(URI.create("file:/opt/ditto/modules-other/x"),
                MODULE_DIRECTORY)).isFalse();
        assertThat(underTest.isContainedInModulePaths(MODULE_DIRECTORY.resolve("x?y"), MODULE_DIRECTORY)).isFalse();
        assertThat(underTest.isContainedInModulePaths(MODULE_DIRECTORY.resolve("x#y"), MODULE_DIRECTORY)).isFalse();
    }

    @Test
    public void rejectsModulesOutsideJarModule() {
        assertThat(underTest.isContainedInModulePaths(URI.create("/META-INF/x"), JAR_MODULE)).isFalse();
        assertThat(underTest.isContainedInModulePaths(URI.create("../../x"), JAR_MODULE)).isFalse();
        assertThat(underTest.isContainedInModulePaths(URI.create("%2e%2e/x"), JAR_MODULE)).isFalse();
    }

    @Test
    public void rejectsModulePathsWhichAreNotConfigured() {
        assertThat(underTest.isContainedInModulePaths(OTHER_DIRECTORY.resolve("x"), OTHER_DIRECTORY)).isFalse();
    }

}
