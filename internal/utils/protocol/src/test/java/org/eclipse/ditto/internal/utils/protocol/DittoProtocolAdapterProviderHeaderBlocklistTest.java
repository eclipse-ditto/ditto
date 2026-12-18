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

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.headers.translator.HeaderTranslator;
import org.eclipse.ditto.internal.utils.protocol.config.DefaultProtocolConfig;
import org.eclipse.ditto.internal.utils.protocol.config.ProtocolConfig;
import org.junit.BeforeClass;
import org.junit.Test;

import com.typesafe.config.Config;
import com.typesafe.config.ConfigFactory;

/**
 * Tests that the HTTP header translator of {@link DittoProtocolAdapterProvider} with the default configuration does not
 * take over headers which carry credentials or the identity or network address of the requester, as such headers
 * would otherwise be forwarded with commands into events and messages delivered to other subscribers.
 */
public final class DittoProtocolAdapterProviderHeaderBlocklistTest {

    private static final List<String> HEADERS_NOT_TO_FORWARD = List.of(
            "cookie",
            "proxy-authorization",
            "x-ditto-pre-authenticated",
            "forwarded",
            "x-forwarded-for",
            "x-forwarded-host",
            "x-forwarded-port",
            "x-forwarded-proto",
            "x-forwarded-user",
            "x-original-forwarded-for",
            "x-real-ip",
            "true-client-ip",
            "cf-connecting-ip",
            "x-forwarded-client-cert",
            "ssl-client-cert",
            "ssl-client-subject-dn",
            "ssl-client-issuer-dn",
            "ssl-client-verify",
            "x-forwarded-access-token",
            "x-forwarded-email",
            "x-forwarded-groups",
            "x-forwarded-preferred-username",
            "x-auth-request-access-token",
            "x-auth-request-email",
            "x-auth-request-groups",
            "x-auth-request-preferred-username",
            "x-auth-request-user",
            "x-amzn-oidc-accesstoken",
            "x-amzn-oidc-data",
            "x-amzn-oidc-identity",
            "x-goog-iap-jwt-assertion",
            "x-goog-authenticated-user-email",
            "x-goog-authenticated-user-id",
            "cf-access-jwt-assertion",
            "cf-access-authenticated-user-email",
            "x-ms-client-principal",
            "x-ms-client-principal-id",
            "x-ms-client-principal-idp",
            "x-ms-client-principal-name",
            "x-ms-token-aad-access-token",
            "x-ms-token-aad-expires-on",
            "x-ms-token-aad-id-token",
            "x-ms-token-aad-refresh-token",
            "user-agent",
            "accept-language",
            "sec-ch-ua",
            "sec-ch-ua-mobile",
            "sec-ch-ua-platform",
            "sec-fetch-dest",
            "sec-fetch-mode",
            "sec-fetch-site",
            "host",
            "via"
    );

    private static ProtocolConfig protocolConfig;

    @BeforeClass
    public static void initTestFixture() {
        final Config dittoServiceBaseConfig =
                ConfigFactory.load(ProtocolAdapterProvider.class.getClassLoader(), "ditto-service-base");
        protocolConfig = DefaultProtocolConfig.of(dittoServiceBaseConfig.getConfig("ditto"));
    }

    @Test
    public void defaultConfigurationEqualsDefaultValue() {
        assertThat(protocolConfig.getBlockedHeaderKeys())
                .containsExactlyInAnyOrderElementsOf(
                        DefaultProtocolConfig.of(ConfigFactory.empty()).getBlockedHeaderKeys());
    }

    @Test
    public void appendingToBlocklistInConfigFileKeepsDefaultEntries() {
        final Config dittoServiceBaseConfig =
                ConfigFactory.load(ProtocolAdapterProvider.class.getClassLoader(), "ditto-service-base");
        final Config extendedConfig = ConfigFactory.parseString("ditto.protocol.blocklist += \"x-my-idp-user-id\"")
                .resolveWith(dittoServiceBaseConfig)
                .withFallback(dittoServiceBaseConfig);

        final ProtocolConfig extendedProtocolConfig = DefaultProtocolConfig.of(extendedConfig.getConfig("ditto"));

        assertThat(extendedProtocolConfig.getBlockedHeaderKeys())
                .containsAll(protocolConfig.getBlockedHeaderKeys())
                .contains("x-my-idp-user-id")
                .hasSize(protocolConfig.getBlockedHeaderKeys().size() + 1);
    }

    @Test
    public void credentialAndProxyHeadersAreNotTakenOverFromHttpRequests() {
        final HeaderTranslator underTest = new DittoProtocolAdapterProvider(protocolConfig).getHttpHeaderTranslator();
        final Map<String, String> externalHeaders = new HashMap<>();
        HEADERS_NOT_TO_FORWARD.forEach(header -> externalHeaders.put(header, "value-of-" + header));
        externalHeaders.put("Cookie", "_oauth2_proxy=session");
        externalHeaders.put("X-Forwarded-Access-Token", "eyJhbGciOiJSUzI1NiJ9.e30.c2ln");
        externalHeaders.put("authorization", "Bearer eyJhbGciOiJSUzI1NiJ9.e30.c2ln");
        externalHeaders.put("myapp-custom-header", "custom-value");
        externalHeaders.put("correlation-id", "my-correlation-id");

        final Map<String, String> internalHeaders = underTest.fromExternalHeaders(externalHeaders);

        assertThat(internalHeaders.keySet())
                .doesNotContainAnyElementsOf(HEADERS_NOT_TO_FORWARD)
                .doesNotContain("Cookie", "X-Forwarded-Access-Token");
        assertThat(internalHeaders)
                .containsEntry("myapp-custom-header", "custom-value")
                .containsEntry("correlation-id", "my-correlation-id");
        assertThat(underTest.toExternalHeaders(DittoHeaders.of(internalHeaders)))
                .doesNotContainKey("authorization")
                .containsEntry("myapp-custom-header", "custom-value");
    }

}
