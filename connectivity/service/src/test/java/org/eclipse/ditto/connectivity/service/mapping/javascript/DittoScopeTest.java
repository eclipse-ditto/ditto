/*
 * Copyright (c) 2027 Contributors to the Eclipse Foundation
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
import static org.eclipse.ditto.messages.model.signals.commands.MessageDeserializer.shouldBeInterpretedAsTextOrJson;

import java.io.InputStreamReader;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

import org.eclipse.ditto.base.model.headers.contenttype.ContentType;
import org.junit.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;

public final class DittoScopeTest {

    @Test
    public void contentType() {
        for (final var contentType : List.of(
                // text
                "text/plain",
                "text/",
                "text/xml",
                "text/csv",
                "TEXT/Plain; charset=UTF-8",
                "application/javascript",
                "application/ecmascript",
                "application/vnd.foo+javascript",
                // JSON
                "application/json",
                "application/vnd.eclipse.ditto+json",
                "application/td+json",
                "application/foo+bar+json",
                "application/vnd.merge-patch+json",
                // binary, i.e. base64-encoded
                "application/merge-patch+json",
                "APPLICATION/Merge-Patch+JSON; charset=utf-8",
                "application/json-seq",
                "application/jsonx",
                "application/+json",
                "application/json ; charset=utf-8",
                " text/plain",
                "application/octet-stream",
                "application/xml",
                "application/atom+xml",
                "application/cbor",
                "multipart/form-data; boundary=abc",
                "image/png",
                ""
        )) {
            final boolean expected = shouldBeInterpretedAsTextOrJson(ContentType.of(contentType));
            assertThat(testContentTypeAnalyzer("'" + contentType + "'"))
                    .as(contentType)
                    .isEqualTo(expected);
        }
    }

    @Test
    public void missingContentType() {
        for (final var jsArgument : List.of("null", "undefined", "")) {
            assertThat(testContentTypeAnalyzer(jsArgument))
                    .as(jsArgument)
                    .isFalse();
        }
    }

    private boolean testContentTypeAnalyzer(final String contentType) {
        final String script = String.format("Ditto.isTextOrJsonContentType(%s)", contentType);
        final var contextFactory = new SandboxingContextFactory(Duration.ofMillis(500), 10);
        return contextFactory.call(cx -> {
            final Scriptable scope = cx.initSafeStandardObjects(); // that one disables "print, exit, quit", etc.
            JavaScriptMessageMapperRhino.loadJavascriptLibrary(
                    cx,
                    scope,
                    new InputStreamReader(Objects.requireNonNull(
                            getClass().getResourceAsStream(JavaScriptMessageMapperRhino.DITTO_SCOPE_SCRIPT)
                    )),
                    JavaScriptMessageMapperRhino.DITTO_SCOPE_SCRIPT);
            final Object value = cx.evaluateString(
                    scope,
                    script,
                    "test",
                    1,
                    null);
            return Context.toBoolean(value);
        });
    }
}
