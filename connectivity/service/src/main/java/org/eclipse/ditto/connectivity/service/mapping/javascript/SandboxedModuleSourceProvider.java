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

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import javax.annotation.Nullable;

import org.mozilla.javascript.commonjs.module.provider.ModuleSource;
import org.mozilla.javascript.commonjs.module.provider.UrlModuleSourceProvider;

/**
 * A {@link UrlModuleSourceProvider} which only loads CommonJS modules located below one of the configured module
 * paths.
 * <p>
 * Rhino's {@code Require} in sandboxed mode checks whether a module is contained in the sandbox only <em>after</em>
 * it was loaded and compiled. So without this provider, {@code require("file:///etc/passwd")} or
 * {@code require("http://internal-host/")} would read the file or send the HTTP request before the module is rejected,
 * and the compile error would contain the first line of the loaded content.
 * This provider rejects such module IDs before any connection is opened: modules which are not located below one of
 * the configured module paths, and module paths resolving to a directory (served as directory listing by
 * {@code java.net.URL}), are treated as not existing.
 * </p>
 */
final class SandboxedModuleSourceProvider extends UrlModuleSourceProvider {

    private static final long serialVersionUID = 1L;

    private final Set<URI> modulePaths;

    /**
     * Creates a new provider only loading modules from below the passed {@code modulePaths}.
     *
     * @param modulePaths the module paths: directories ({@code file:} URIs) or module files inside jars ({@code jar:}
     * URIs) from which modules may be loaded.
     */
    SandboxedModuleSourceProvider(final List<URI> modulePaths) {
        super(modulePaths, null);
        this.modulePaths = Set.copyOf(modulePaths);
    }

    @Override
    protected ModuleSource loadFromUri(final URI uri, @Nullable final URI base, final Object validator)
            throws IOException, URISyntaxException {

        if (isContainedInModulePaths(uri, base)) {
            return super.loadFromUri(uri, base, validator);
        }
        // treat modules outside the module paths as not existing - Rhino's "Require" then reports "module not found"
        return null;
    }

    @Override
    protected ModuleSource loadFromActualUri(final URI uri, @Nullable final URI base, final Object validator)
            throws IOException {

        if (isDirectoryOrOtherNonRegularFile(uri, base)) {
            // e.g. require('.') or require('') resolve to a module directory, for which java.net.URL serves a
            // directory listing - which must not be evaluated as module
            return null;
        }
        return super.loadFromActualUri(uri, base, validator);
    }

    private static boolean isDirectoryOrOtherNonRegularFile(final URI uri, @Nullable final URI base)
            throws IOException {

        final URL url = new URL(null == base ? null : base.toURL(), uri.toString());
        if (!"file".equals(url.getProtocol())) {
            return false;
        }
        try {
            return !Files.isRegularFile(Path.of(url.toURI()));
        } catch (final URISyntaxException | IllegalArgumentException e) {
            return true;
        }
    }

    /**
     * Checks whether the module with the passed {@code uri} - resolved against the passed {@code base} the way
     * {@link UrlModuleSourceProvider} does - is located below one of the configured module paths.
     *
     * @param uri the URI of the module (without the {@code .js} extension which may be added by Rhino).
     * @param base the module path the URI was resolved against, {@code null} for absolute module IDs.
     * @return whether the module may be loaded.
     */
    boolean isContainedInModulePaths(final URI uri, @Nullable final URI base) {
        if (null == base || !modulePaths.contains(base)) {
            // absolute module IDs (e.g. "file:///etc/passwd", "http://host/") and paths not configured by Ditto
            return false;
        }
        if (null != uri.getRawQuery() || null != uri.getRawFragment()) {
            return false;
        }
        final String path = uri.getPath();
        if (null == path || containsParentSegment(path)) {
            // also checks the decoded path, so that e.g. "%2e%2e" can't be used to leave the module path
            return false;
        }
        final boolean result;
        if (uri.isAbsolute()) {
            // the module ID was resolved against a hierarchical module path (directory), e.g. "file:/modules/"
            result = !base.isOpaque() &&
                    uri.getScheme().equals(base.getScheme()) &&
                    uri.normalize().toString().startsWith(withTrailingSlash(base.normalize().toString()));
        } else {
            // the module ID is relative to an opaque module path (e.g. a "jar:" URI of a bundled library), the
            // module is resolved by java.net.URL against that path
            result = base.isOpaque() && !path.startsWith("/") && !path.contains("\\") && !path.contains(":");
        }
        return result;
    }

    private static boolean containsParentSegment(final String path) {
        for (final String segment : path.split("[/\\\\]")) {
            if ("..".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private static String withTrailingSlash(final String uriString) {
        return uriString.endsWith("/") ? uriString : uriString + "/";
    }

}
