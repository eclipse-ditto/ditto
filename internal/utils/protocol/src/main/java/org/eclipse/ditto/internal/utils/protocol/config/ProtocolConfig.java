/*
 * Copyright (c) 2019 Contributors to the Eclipse Foundation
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
package org.eclipse.ditto.internal.utils.protocol.config;

import java.util.Arrays;
import java.util.Set;

import javax.annotation.concurrent.Immutable;

import org.eclipse.ditto.internal.utils.config.KnownConfigValue;

/**
 * Provides configuration settings of the Ditto protocol adaption.
 */
@Immutable
public interface ProtocolConfig {

    /**
     * Returns the class name of the provider of the Ditto protocol adapter.
     *
     * @return the class name.
     */
    String getProviderClassName();

    /**
     * Returns the keys of headers that should be ignored by Ditto.
     *
     * @return an unmodifiable unsorted Set containing the blocked header keys.
     */
    Set<String> getBlockedHeaderKeys();

    enum ProtocolConfigValue implements KnownConfigValue {

        /**
         * The class name of the provider of the Ditto protocol adapter.
         */
        PROVIDER("provider", "org.eclipse.ditto.internal.utils.protocol.DittoProtocolAdapterProvider"),

        /**
         * The keys of headers that should be ignored by Ditto: transport headers, credentials and headers carrying the
         * identity or network address of the requester (as added by browsers and reverse proxies), which must not be
         * forwarded with commands into events and messages.
         */
        BLOCKLIST("blocklist", Arrays.asList(
                // transport / request specific headers
                "raw-request-uri", "cache-control", "connection", "timeout-access", "accept-encoding", "host", "via",
                // headers added by browsers
                "user-agent", "accept-language", "sec-ch-ua", "sec-ch-ua-mobile", "sec-ch-ua-platform",
                "sec-fetch-dest", "sec-fetch-mode", "sec-fetch-site",
                // credentials
                "cookie", "proxy-authorization",
                // pre-authentication
                "x-ditto-pre-authenticated",
                // reverse proxies / load balancers / CDNs
                "forwarded", "x-forwarded-for", "x-forwarded-host", "x-forwarded-port", "x-forwarded-proto",
                "x-forwarded-scheme", "x-forwarded-user", "x-original-forwarded-for", "x-real-ip",
                "true-client-ip", "cf-connecting-ip",
                // client certificates passed on by TLS terminating proxies
                "x-forwarded-client-cert", "ssl-client-cert", "ssl-client-subject-dn", "ssl-client-issuer-dn",
                "ssl-client-verify",
                // oauth2-proxy
                "x-forwarded-access-token", "x-forwarded-email", "x-forwarded-groups",
                "x-forwarded-preferred-username", "x-auth-request-access-token", "x-auth-request-email",
                "x-auth-request-groups", "x-auth-request-preferred-username", "x-auth-request-user",
                // AWS Application Load Balancer authentication
                "x-amzn-oidc-accesstoken", "x-amzn-oidc-data", "x-amzn-oidc-identity",
                // Google Cloud Identity-Aware Proxy
                "x-goog-iap-jwt-assertion", "x-goog-authenticated-user-email", "x-goog-authenticated-user-id",
                // Cloudflare Access
                "cf-access-jwt-assertion", "cf-access-authenticated-user-email",
                // Azure App Service authentication (Easy Auth)
                "x-ms-client-principal", "x-ms-client-principal-id", "x-ms-client-principal-idp",
                "x-ms-client-principal-name", "x-ms-token-aad-access-token", "x-ms-token-aad-expires-on",
                "x-ms-token-aad-id-token", "x-ms-token-aad-refresh-token"));

        private final String path;
        private final Object defaultValue;

        private ProtocolConfigValue(final String thePath, final Object theDefaultValue) {
            path = thePath;
            defaultValue = theDefaultValue;
        }

        @Override
        public Object getDefaultValue() {
            return defaultValue;
        }

        @Override
        public String getConfigPath() {
            return path;
        }

    }

}
