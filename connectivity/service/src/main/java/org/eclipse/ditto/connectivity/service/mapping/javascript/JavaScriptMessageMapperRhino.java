/*
 * Copyright (c) 2017 Contributors to the Eclipse Foundation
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
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import javax.annotation.Nullable;

import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.connectivity.api.ExternalMessage;
import org.eclipse.ditto.connectivity.model.Connection;
import org.eclipse.ditto.connectivity.model.MessageMapperConfigurationFailedException;
import org.eclipse.ditto.connectivity.service.config.javascript.JavaScriptConfig;
import org.eclipse.ditto.connectivity.service.config.mapping.MappingConfig;
import org.eclipse.ditto.connectivity.service.mapping.AbstractMessageMapper;
import org.eclipse.ditto.connectivity.service.mapping.MessageMapper;
import org.eclipse.ditto.connectivity.service.mapping.MessageMapperConfiguration;
import org.eclipse.ditto.protocol.Adaptable;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.commonjs.module.RequireBuilder;
import org.mozilla.javascript.commonjs.module.provider.SoftCachingModuleScriptProvider;

import com.typesafe.config.Config;

import org.apache.pekko.actor.ActorSystem;

/**
 * This mapper executes its mapping methods on the <b>current thread</b>. The caller should be aware of that.
 */
final class JavaScriptMessageMapperRhino extends AbstractMessageMapper {

    private static final String PAYLOAD_MAPPER_ALIAS = "JavaScript";

    private static final String WEBJARS_PATH = "/META-INF/resources/webjars";

    private static final String WEBJARS_BYTEBUFFER = WEBJARS_PATH + "/bytebuffer/5.0.1/dist/bytebuffer.js";
    private static final String WEBJARS_LONG = WEBJARS_PATH + "/long/3.2.0/dist/long.min.js";

    static final String DITTO_SCOPE_SCRIPT = "/javascript/ditto-scope.js";
    static final String INCOMING_SCRIPT = "/javascript/incoming-mapping.js";
    static final String OUTGOING_SCRIPT = "/javascript/outgoing-mapping.js";

    @Nullable private ContextFactory contextFactory;
    @Nullable private JavaScriptMessageMapperConfiguration configuration;

    private MappingFunction<ExternalMessage, List<Adaptable>> incomingMapping = DefaultIncomingMapping.get();
    private MappingFunction<Adaptable, List<ExternalMessage>> outgoingMapping = DefaultOutgoingMapping.get();

    /**
     * Constructs a new instance of JavaScriptMessageMapperRhino extension.
     *
     * @param actorSystem the actor system in which to load the extension.
     * @param config the configuration for this extension.
     */
    JavaScriptMessageMapperRhino(final ActorSystem actorSystem, final Config config) {
        super(actorSystem, config);
    }

    private JavaScriptMessageMapperRhino(final JavaScriptMessageMapperRhino copyFromMapper) {
        super(copyFromMapper);
        this.contextFactory = copyFromMapper.contextFactory;
        this.configuration = copyFromMapper.configuration;
        this.incomingMapping = copyFromMapper.incomingMapping;
        this.outgoingMapping = copyFromMapper.outgoingMapping;
    }

    @Override
    public String getAlias() {
        return PAYLOAD_MAPPER_ALIAS;
    }

    /**
     * "incomingScript" and "outgoingScript" are mandatory.
     */
    @Override
    public boolean isConfigurationMandatory() {
        return true;
    }

    @Override
    public MessageMapper createNewMapperInstance() {
        return new JavaScriptMessageMapperRhino(this);
    }

    @Override
    public void doConfigure(final Connection connection, final MappingConfig mappingConfig, final MessageMapperConfiguration options) {
        configuration =
                new ImmutableJavaScriptMessageMapperConfiguration.Builder(options.getId(), options.getProperties(),
                        Collections.emptyMap(), Collections.emptyMap()).build();

        final JavaScriptConfig javaScriptConfig = mappingConfig.getJavaScriptConfig();
        final int maxScriptSizeBytes = javaScriptConfig.getMaxScriptSizeBytes();
        final Integer incomingScriptSize = configuration.getIncomingScript().map(String::length).orElse(0);
        final Integer outgoingScriptSize = configuration.getOutgoingScript().map(String::length).orElse(0);

        if (incomingScriptSize > maxScriptSizeBytes || outgoingScriptSize > maxScriptSizeBytes) {
            throw MessageMapperConfigurationFailedException
                    .newBuilder("The script size was bigger than the allowed <" + maxScriptSizeBytes + "> bytes: " +
                            "incoming script size was <" + incomingScriptSize + "> bytes, " +
                            "outgoing script size was <" + outgoingScriptSize + "> bytes")
                    .build();
        }

        contextFactory = new SandboxingContextFactory(javaScriptConfig.getMaxScriptExecutionTime(),
                javaScriptConfig.getMaxScriptStackDepth());

        try {
            // create scope once and load the required libraries in order to get best performance:
            contextFactory.call(cx -> {
                // Java classes are never accessible from scripts, independent of the standard objects, as the
                // SandboxingContextFactory hides all of them via its ClassShutter
                final Scriptable scope;
                if (javaScriptConfig.isAllowUnsafeStandardObjects()) {
                    scope = cx.initStandardObjects();
                } else {
                    scope = cx.initSafeStandardObjects(); // omits the LiveConnect objects "Packages", "java", etc.
                }
                initLibraries(cx, scope, javaScriptConfig.getCommonJsModulesPath().orElse(null));
                return scope;
            });
        } catch (final RhinoException e) {
            throw MessageMapperConfigurationFailedException.newBuilder(describeRhinoException(e))
                    .cause(e)
                    .build();
        }
    }

    @Override
    public List<Adaptable> map(final ExternalMessage message) {
        return incomingMapping.apply(message);
    }

    @Override
    public DittoHeaders getAdditionalInboundHeaders(final ExternalMessage message) {
        return DittoHeaders.empty();
    }

    @Override
    public List<ExternalMessage> map(final Adaptable adaptable) {
        return outgoingMapping.apply(adaptable);
    }

    /**
     * Describes the passed {@link RhinoException} for an error message returned to the API user.
     * The source line of the error is only included if it is part of the mapping scripts configured by the user, never
     * if it is part of a module or library loaded by the mapper.
     *
     * @param e the exception thrown by Rhino.
     * @return the description.
     */
    static String describeRhinoException(final RhinoException e) {
        final String lineSource = e.lineSource();
        final boolean includeLineSource = null != lineSource && !lineSource.isEmpty() &&
                (JavaScriptMessageMapperConfigurationProperties.INCOMING_SCRIPT.equals(e.sourceName()) ||
                        JavaScriptMessageMapperConfigurationProperties.OUTGOING_SCRIPT.equals(e.sourceName()));
        final String lineSourceDescription = includeLineSource ? (", source:\n" + lineSource) : "";
        final String stackTrace = e.getScriptStackTrace();
        final boolean stackExists = null != stackTrace && !stackTrace.isEmpty();
        final String scriptStackTrace = stackExists ? (", stack:\n" + stackTrace) : "";
        return e.getMessage() + " - in line/column #" + e.lineNumber() + "/" + e.columnNumber() +
                lineSourceDescription + scriptStackTrace;
    }

    private void initLibraries(final Context cx, final Scriptable scope, @Nullable final Path commonJsModulePath) {
        if (getConfiguration().map(JavaScriptMessageMapperConfiguration::isLoadLongJS).orElse(false)) {
            loadJavascriptLibrary(cx, scope, new InputStreamReader(getClass().getResourceAsStream(WEBJARS_LONG)),
                    WEBJARS_LONG);
        }
        if (getConfiguration().map(JavaScriptMessageMapperConfiguration::isLoadBytebufferJS).orElse(false)) {
            loadJavascriptLibrary(cx, scope, new InputStreamReader(getClass().getResourceAsStream(WEBJARS_BYTEBUFFER)),
                    WEBJARS_BYTEBUFFER);
        }

        final List<URI> paths = new ArrayList<>();
        try {
            paths.add(getClass().getResource(WEBJARS_LONG).toURI());
            paths.add(getClass().getResource(WEBJARS_BYTEBUFFER).toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException("Could not webjars", e);
        }
        if (null != commonJsModulePath) {
            paths.add(commonJsModulePath.toUri());
        }
        // only modules below the configured paths may be loaded - checked before a module is opened:
        new RequireBuilder().setModuleScriptProvider(
                        new SoftCachingModuleScriptProvider(new SandboxedModuleSourceProvider(paths)))
                .setSandboxed(true)
                .createRequire(cx, scope)
                .install(scope);

        loadJavascriptLibrary(cx, scope, new InputStreamReader(getClass().getResourceAsStream(DITTO_SCOPE_SCRIPT)),
                DITTO_SCOPE_SCRIPT);
        loadJavascriptLibrary(cx, scope, new InputStreamReader(getClass().getResourceAsStream(INCOMING_SCRIPT)),
                INCOMING_SCRIPT);
        loadJavascriptLibrary(cx, scope, new InputStreamReader(getClass().getResourceAsStream(OUTGOING_SCRIPT)),
                OUTGOING_SCRIPT);

        final String userIncomingScript = getConfiguration()
                .flatMap(JavaScriptMessageMapperConfiguration::getIncomingScript)
                .orElse("");
        if (userIncomingScript.isEmpty()) {
            // shortcut: the user defined an empty incoming mapping script -> assume that the ExternalMessage is in DittoProtocol
            incomingMapping = DefaultIncomingMapping.get();
        } else {
            incomingMapping = new ScriptedIncomingMapping(contextFactory, scope);
            cx.evaluateString(scope, userIncomingScript,
                    JavaScriptMessageMapperConfigurationProperties.INCOMING_SCRIPT, 1, null);
        }

        final String userOutgoingScript = getConfiguration()
                .flatMap(JavaScriptMessageMapperConfiguration::getOutgoingScript)
                .orElse("");
        if (userOutgoingScript.isEmpty()) {
            // shortcut: the user defined an empty outgoing mapping script -> send the Adaptable as DittoProtocol JSON
            outgoingMapping = DefaultOutgoingMapping.get();
        } else {
            outgoingMapping = new ScriptedOutgoingMapping(contextFactory, scope);
            cx.evaluateString(scope, userOutgoingScript,
                    JavaScriptMessageMapperConfigurationProperties.OUTGOING_SCRIPT, 1, null);
        }
    }

    private Optional<JavaScriptMessageMapperConfiguration> getConfiguration() {
        return Optional.ofNullable(configuration);
    }

    static void loadJavascriptLibrary(final Context cx,
            final Scriptable scope,
            final Reader reader,
            final String libraryName) {

        try {
            cx.evaluateReader(scope, reader, libraryName, 1, null);
        } catch (final IOException e) {
            throw new IllegalStateException("Could not load script <" + libraryName + ">", e);
        }
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " [" +
                super.toString() +
                ", configuration=" + configuration +
                ", incomingMapping=" + incomingMapping +
                ", outgoingMapping=" + outgoingMapping +
                "]";
    }
}
