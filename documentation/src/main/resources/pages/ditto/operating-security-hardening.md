---
title: Operating - Security Hardening
tags: [installation]
keywords: operating, security, hardening, production, authentication, reverse proxy, network policy, tls, devops, jwt, secrets
permalink: operating-security-hardening.html
---

This guide collects the configuration and deployment steps required to run Eclipse Ditto securely in
production.

{% include callout.html content="**TL;DR**: Ditto's default Docker Compose and Helm settings are tuned for getting started quickly, **not** for production. The most important rule is to keep the gateway behind a correctly configured trust boundary (reverse proxy + network isolation), enforce real authentication, and replace all sample credentials." type="warning" %}

## Shared responsibility

Ditto's security model deliberately delegates parts of the trust boundary to the operator. These are
not bugs, but each becomes a real risk if the deployment assumptions are not met &mdash; the sections
below make those assumptions explicit and tell you how to satisfy them:

* The gateway trusts a [pre-authenticated](operating-authentication.html#pre-authentication) header
  *because* it is meant to run behind a reverse proxy that sets and protects that header.
* DevOps and status endpoints are protected by credentials that you are expected to change.
* JSON Web Tokens are stateless, so a token remains valid until it expires unless you keep lifetimes
  short.

## Threat model in one paragraph

Ditto assumes a single, well-defined ingress that terminates TLS and over which every API caller is
authenticated &mdash; either by a reverse proxy that owns the identity (pre-authentication) or by the
gateway itself validating a JWT (OIDC). See [section 1](#1-trust-boundary-choose-one-of-two-models)
for the two models. Everything inside the cluster is treated as trusted. If an attacker can reach the
Ditto gateway with a spoofable pre-auth header, the DevOps endpoint, or the inter-service Pekko
cluster *without* passing through that authenticated ingress, the model is broken. The checklist
below is mostly about keeping that boundary intact.

## Hardening checklist

{% include note.html content="One item per section below. Each links to the detailed guidance." %}

1. `[ ]` [Trust boundary](#1-trust-boundary-choose-one-of-two-models) &mdash; pick one model (header-sanitising proxy **with** pre-authentication, or pre-authentication **disabled** with the gateway enforcing OIDC/JWT) and apply it consistently.
2. `[ ]` [Reverse proxy](#2-reverse-proxy-configuration) &mdash; if you use a proxy, authenticate every request, **strip/overwrite** the `x-ditto-pre-authenticated` header, and replace the sample `nginx.htpasswd` credentials (default user `ditto`).
3. `[ ]` [Network isolation](#3-network-isolation-kubernetes) &mdash; in Kubernetes, restrict pod-to-pod traffic with `NetworkPolicy` so only the ingress reaches the gateway, and the Pekko / DevOps / status ports stay internal.
4. `[ ]` [Authentication](#4-authentication) &mdash; prefer OpenID Connect (JWT) with short token lifetimes for end users; remember the client must refresh WebSocket tokens before expiry.
5. `[ ]` [DevOps &amp; status endpoints](#5-devops-and-status-endpoints) &mdash; secure with OAuth2 (first choice, else rotated basic-auth secrets), keep them off public ingress, and keep secrets out of retrievable config.
6. `[ ]` [Error responses](#6-error-responses-and-information-disclosure) &mdash; keep production log and error verbosity appropriate (stack traces are already suppressed in API responses), strip version/topology headers at the proxy, and make sure [no credential or identity headers are forwarded](#request-headers-forwarded-with-commands) into events and messages.
7. `[ ]` [Policy design](#7-policy-design) &mdash; follow least-privilege; use `importable = never` for entries that must never be shared and review `WRITE` on `policy:/`.
8. `[ ]` [Transport security](#8-transport-security-tls) &mdash; terminate TLS at the ingress and use TLS for MongoDB and connectivity targets.
9. `[ ]` [Rate limiting](#9-rate-limiting-and-abuse-protection) &mdash; enforce rate limiting at the proxy for `/devops`, `/status`, and the authenticated API (Ditto has no built-in brute-force protection).
10. `[ ]` [Outbound HTTP](#10-outbound-http-requests-ssrf) &mdash; restrict which hosts the things and connectivity services may call outbound, and back it with network-level egress controls.

### 1. Trust boundary: choose one of two models

The gateway's authentication depends on whether [pre-authentication](operating-authentication.html#pre-authentication)
is enabled. There are two safe configurations; pick one and apply it consistently.

#### Model A: reverse proxy with pre-authentication

The gateway runs **behind** a reverse proxy that owns the user's identity. In the default
`deployment/docker/docker-compose.yml` the gateway runs with `ENABLE_PRE_AUTHENTICATION=true`, which
means it trusts the value of the `x-ditto-pre-authenticated` header. This is safe **only** when:

* the gateway's HTTP port is not reachable from outside the deployment, and
* the proxy in front of it always sets the header from a verified identity and **removes any
  client-supplied value** of that header.

The gateway reads the pre-authenticated subject **only** from the `x-ditto-pre-authenticated` HTTP header,
never from a query parameter of the same name. A request the proxy forwards *without* the header (for
example a request carrying `Authorization: Bearer <JWT>`) is therefore authenticated by the gateway itself,
via the [OpenID Connect](operating-authentication.html#openid-connect) configuration.

If you expose the gateway directly *while pre-authentication is enabled*, any client can impersonate
any subject by sending the header themselves. The code carries an explicit warning about this in
`PreAuthenticatedAuthenticationProvider`. So with this model: publish only the reverse proxy port and
keep the gateway on an internal network.

#### Model B: gateway-enforced OIDC, pre-authentication disabled

Alternatively, **disable** pre-authentication (`ENABLE_PRE_AUTHENTICATION=false`) and let the gateway
authenticate callers itself via [OpenID Connect](operating-authentication.html#openid-connect). When
pre-authentication is disabled the gateway does not add the pre-auth provider to its authentication
chain at all, so the `x-ditto-pre-authenticated` header is **ignored** &mdash; there is no spoofable
header. Every request must then carry a valid `Authorization: Bearer <JWT>`, which the gateway
validates against the configured OIDC provider.

This makes it safe to expose the gateway more directly (for example behind a plain TLS-terminating
load balancer that does *not* perform authentication), because authentication is enforced by the
gateway rather than delegated to the proxy. You still want to:

* terminate TLS in front of the gateway (see [section 8](#8-transport-security-tls)), and
* keep the [DevOps and status endpoints](#5-devops-and-status-endpoints) off the public ingress.

{% include note.html content="Do **not** mix the models: if pre-authentication is enabled, never expose the gateway without a header-sanitising proxy in front of it." %}

### 2. Reverse proxy configuration

The bundled nginx configuration (`deployment/docker/nginx.conf`) already enforces HTTP Basic Auth
before forwarding to the gateway:

```nginx
auth_basic                    "Authentication required";
auth_basic_user_file          nginx.htpasswd;
...
proxy_set_header              x-ditto-pre-authenticated "nginx:${remote_user}";
```

When you adapt this for production, make sure the proxy:

* **Authenticates** every request to the API (`/api`, `/ws`, and any custom routes).
* **Overwrites** `x-ditto-pre-authenticated` on every request so a client cannot inject its own
  value. Setting `proxy_set_header` as above replaces any incoming header &mdash; do not forward a
  client-supplied value. If a route intentionally skips proxy authentication (e.g. to pass through
  `Authorization: Bearer <JWT>` requests), make sure the header is not forwarded on that route, so the
  gateway has to validate the JWT.
* **Clears** `x-ditto-pre-authenticated` (`proxy_set_header x-ditto-pre-authenticated "";`) in every
  location that forwards to the gateway without setting the header itself, e.g. the `/api/2/connections`,
  `/devops`, `/health`, `/status` and `/stats` locations, which are authenticated by the gateway. A
  location with its own `proxy_set_header` directives does not inherit those of the `server` block. Do not
  rely on location matching alone: a proxy which matches locations on the normalized path but forwards the
  raw path (nginx `proxy_pass` without a URI part) can be tricked into routing an API request through such
  a location, e.g. via `%2f` and `..` in the path. The gateway rejects paths with dot segments, but the
  header must be cleared nevertheless.
* Terminates TLS (see [section 8](#8-transport-security-tls)).

#### Helm chart: mixed Basic auth and JWT mode

With the default `global.jwtOnly: false`, the nginx bundled with the Helm chart combines both models:
requests without `Authorization: Bearer ...` header must pass nginx Basic auth and are forwarded with
`x-ditto-pre-authenticated: nginx:<user>`, while requests with a Bearer token skip Basic auth and are
forwarded *without* that header, so that the gateway validates the JWT. In this mode the chart
**implicitly enables pre-authentication** in the gateway, regardless of
`gateway.config.authentication.enablePreAuthentication`. Only use it if the gateway is reachable
exclusively via that nginx. If you only use OpenID Connect, configure `global.jwtOnly: true`, which
disables pre-authentication (as long as `gateway.config.authentication.enablePreAuthentication` stays
`false`).

#### Helm chart: Ingress

With `ingress.enabled: true`, the Helm chart creates Ingress resources which route `/api`, `/ws`, `/devops` and
the other gateway paths **directly to the gateway**, bypassing the bundled nginx. The chart cannot configure the
handling of the `x-ditto-pre-authenticated` header for arbitrary ingress controllers, so with pre-authentication
enabled any client could send the header itself. Rendering the chart therefore fails if an Ingress routing to the
gateway is enabled while pre-authentication is enabled. Configure `global.jwtOnly: true` when using the Ingress
(recommended), or make the ingress controller set the header from a verified identity or remove it on every path
and confirm that by setting `ingress.preAuthenticationHeaderSanitized: true`.

#### Replace the sample credentials

The bundled `deployment/docker/nginx.htpasswd` ships with a sample user (`ditto`) and a well-known
password. **This is for local development only.** Generate your own credentials, or remove basic auth
entirely in favour of OIDC.

### 3. Network isolation (Kubernetes)

Ditto's five services communicate over a Pekko cluster with **no authentication between services** &mdash;
the cluster network is assumed to be trusted. In Kubernetes, enforce that assumption with
`NetworkPolicy` resources so that:

* only the reverse proxy / ingress can reach the gateway's HTTP port,
* only Ditto pods can join the Pekko remoting / management ports, and
* the DevOps and status ports are not reachable from general workloads.

Without NetworkPolicies, any pod in the cluster can reach the gateway and &mdash; if pre-authentication
is enabled &mdash; spoof the identity header. Treat NetworkPolicies as mandatory for multi-tenant or
shared clusters.

### 4. Authentication

See [Operating - Authentication](operating-authentication.html) for full configuration. For
production:

* **Prefer OpenID Connect (JWT)** from a provider such as Keycloak for end-user traffic. Ditto
  validates the token signature against the provider's published keys (JWKS), selecting the key by
  the token's `kid` and enforcing the key's algorithm &mdash; `alg: none` and HMAC-with-public-key
  confusion attacks are rejected by the underlying library.
* Configure the expected `issuer` and validate the audience where applicable.
* Use **pre-authentication only** when a trustworthy proxy owns the identity (see section 1).

#### Token lifetime

Ditto enforces JWT expiry, including terminating long-lived
[WebSocket](httpapi-protocol-bindings-websocket.html) sessions when the token expires
(`GatewayWebsocketSessionExpiredException`), and supports in-band token refresh on WebSocket
connections. Note that Ditto does **not** send a warning before a token expires &mdash; the client must
track its own token lifetime and send a refreshed JWT over the WebSocket *before* expiry, otherwise
the connection is closed the moment the token expires. However, because JWTs are stateless, **a token
that is revoked before its expiry is not detected mid-session** &mdash; this is inherent to JWTs, not
specific to Ditto. Mitigate it by:

* issuing **short-lived** access tokens, and
* relying on the client to refresh, so revocation takes effect within one token lifetime.

### 5. DevOps and status endpoints

The [DevOps API](operating-devops.html) can change log levels, retrieve runtime configuration, and
send piggyback commands to internal actors. It is **secured by default**, but with a well-known
sample password.

* **Prefer OAuth2** as the first choice for both the DevOps and the status endpoints
  (`devops-authentication-method = "oauth2"` and `status-authentication-method = "oauth2"`). With an
  OIDC provider you get short-lived tokens, central revocation, and per-operator identity &mdash; so
  when an administrator should no longer have access you revoke it at the provider, with nothing to
  rotate across the Ditto deployment. Basic auth, by contrast, is a single shared secret that must be
  changed and redistributed every time anyone who knew it loses access.
* If you must use basic auth, treat the password as a shared secret: change the DevOps password
  (default `foobar`) via `DEVOPS_PASSWORD` / configuration and the status endpoint password, and
  rotate both whenever an operator leaves or the secret may have leaked.
* **Do not expose** `/devops` or `/status` through the public ingress regardless of the
  authentication method. Keep them on an internal, operator-only path.

DevOps and piggyback commands are reachable **only** through this HTTP `/devops` endpoint. The
user-facing [WebSocket](httpapi-protocol-bindings-websocket.html) (`/ws/2`) accepts only twin/live
signals and policy announcements (plus in-band JWT refresh) &mdash; it cannot carry DevOps or
administrative commands &mdash; so securing `/devops` and `/status` fully covers the administrative
surface.

#### Keep secrets out of retrievable configuration

`/devops/config` (the `RetrieveConfig` command) returns the live service configuration. If you place
secrets (database passwords, connection credentials, signing keys) directly in the HOCON
configuration, an operator with DevOps access can read them. Prefer injecting secrets via mounted
files or a secrets manager and referencing them indirectly, and restrict DevOps access to trusted
operators.

### 6. Error responses and information disclosure

Ditto error responses are intentionally minimal: they contain only `status`, `error`, `message`,
`description`, and an optional `href`. **Stack traces are never included** in the HTTP response, and
client-error (4xx) exceptions are constructed without capturing a stack trace at all. No additional
configuration is required to suppress stack traces from API responses.

For defence in depth, still:

* keep production log levels at `INFO` or higher to avoid logging sensitive payloads,
* avoid echoing request bodies in custom proxy error pages, and
* suppress version- and topology-revealing response headers at the proxy (for example strip or
  overwrite `Server` and any `X-`-prefixed version headers) so responses do not advertise the Ditto
  version or internal service names for reconnaissance.

#### Request headers forwarded with commands

Ditto forwards [custom headers](protocol-specification.html#custom-headers) of an API request with the
command: they end up in the events and live messages it causes, which are delivered to **every subscriber
allowed to read them** (WebSocket sessions, connections using the Ditto Protocol), and in responses. A
header added by a browser or by a reverse proxy in front of Ditto is such a custom header, too, unless the
gateway is configured to ignore it.

The gateway therefore ignores the following request headers by default (configuration
`ditto.protocol.blocklist` of the gateway):

* **Credentials:** `cookie`, `proxy-authorization` (e.g. the session cookie of an authenticating proxy;
  `authorization` is never forwarded)
* **Identity set by a [pre-authenticating proxy](#model-a-reverse-proxy-with-pre-authentication):**
  `x-ditto-pre-authenticated`
* **Network address and identity added by reverse proxies, load balancers and CDNs:** `forwarded`,
  `x-forwarded-for`, `x-forwarded-host`, `x-forwarded-port`, `x-forwarded-proto`, `x-forwarded-scheme`,
  `x-forwarded-user`, `x-original-forwarded-for`, `x-real-ip`, `true-client-ip`, `cf-connecting-ip`
* **Client certificate passed on by TLS terminating proxies** (Envoy / Istio, ingress-nginx):
  `x-forwarded-client-cert`, `ssl-client-cert`, `ssl-client-subject-dn`, `ssl-client-issuer-dn`,
  `ssl-client-verify`
* **Tokens and identity added by authenticating proxies:**
  * oauth2-proxy: `x-forwarded-access-token`, `x-forwarded-email`, `x-forwarded-groups`,
    `x-forwarded-preferred-username`, `x-auth-request-access-token`, `x-auth-request-email`,
    `x-auth-request-groups`, `x-auth-request-preferred-username`, `x-auth-request-user`
  * AWS Application Load Balancer: `x-amzn-oidc-accesstoken`, `x-amzn-oidc-data`, `x-amzn-oidc-identity`
  * Google Cloud Identity-Aware Proxy: `x-goog-iap-jwt-assertion`, `x-goog-authenticated-user-email`,
    `x-goog-authenticated-user-id`
  * Cloudflare Access: `cf-access-jwt-assertion`, `cf-access-authenticated-user-email`
  * Azure App Service authentication: `x-ms-client-principal`, `x-ms-client-principal-id`,
    `x-ms-client-principal-idp`, `x-ms-client-principal-name`, `x-ms-token-aad-access-token`,
    `x-ms-token-aad-expires-on`, `x-ms-token-aad-id-token`, `x-ms-token-aad-refresh-token` (tokens of other
    identity providers are passed as `x-ms-token-<provider>-*` and must be added)
* **Browser and transport details:** `user-agent`, `accept-language`, `sec-ch-ua`, `sec-ch-ua-mobile`,
  `sec-ch-ua-platform`, `sec-fetch-dest`, `sec-fetch-mode`, `sec-fetch-site`, `host`, `via`,
  `accept-encoding`, `cache-control`, `connection`

If your proxy or identity provider adds other headers carrying credentials or personal data, either remove
them at the proxy before forwarding the request to the Ditto gateway (preferred), or add them to the
blocklist of the gateway. In a configuration file, append them to the default list:

```hocon
ditto.protocol.blocklist += "x-my-idp-user-id"
```

When configuring the list via system properties (`-Dditto.protocol.blocklist.0=...`, e.g. in the
`gateway.systemProps` of the Helm chart), the whole list is replaced - include all default entries listed in
[`ditto-protocol.conf`](https://github.com/eclipse-ditto/ditto/blob/main/internal/utils/config/src/main/resources/ditto-protocol.conf).

To make information about the requester available to subscribers on purpose, inject selected claims of the
JWT as custom headers with [`inject-claims-into-headers`](installation-operating.html#openid-connect)
instead of forwarding proxy headers.

### 7. Policy design

Ditto's [policy import](basic-policy.html) mechanism is access-controlled: a subject can only import
policy entries it already has `READ` access to, and a source policy controls what may be imported via
the entry's `importable` setting (`implicit`, `explicit`, `never`). Importing therefore **cannot be
used to escalate privileges** beyond what the subject already holds. Still, follow least-privilege:

* grant the narrowest permissions necessary,
* use `importable = never` for entries that should never be shared, and
* review policies that grant `WRITE` on the `policy:/` resource, since that allows editing the
  policy itself.

### 8. Transport security (TLS)

* Terminate TLS at the reverse proxy; redirect plain HTTP to HTTPS.
* Use TLS for the [MongoDB](operating-mongodb.html) connection.
* Use TLS (and credentials) for all [connectivity](connectivity-overview.html) targets and sources.

### 9. Rate limiting and abuse protection

Ditto does **not** include brute-force protection for failed authentication attempts &mdash; basic-auth
and JWT validation simply succeed or fail per request, with no lockout or attempt throttling. Enforce
rate limiting at the reverse proxy / ingress, in particular for:

* the `/devops` and `/status` endpoints (limits brute-forcing of basic-auth credentials and reduces
  the value of any differential / timing-based credential enumeration), and
* the authenticated API and WebSocket upgrade endpoints generally.

Ditto does provide optional, per-connection **WebSocket and SSE throttling** that you can enable to
cap the message rate of an established stream (`ditto.gateway.websocket.throttling` and
`ditto.gateway.sse.throttling`; both are **disabled by default**, with a default of 100 messages per
second when enabled). These protect against a single noisy client, but are not a substitute for
proxy-level rate limiting of authentication and connection attempts.

Every open WebSocket or SSE session also costs gateway memory when it falls behind the events it receives.
Set `ditto.gateway.streaming.max-session-lag` (disabled by default, well above the gateway's GC pause times) so
that a gateway closes lagging sessions instead of running out of heap, and consider limiting the number of concurrent streaming connections per client
at the proxy.

### 10. Outbound HTTP requests (SSRF)

Two Ditto features cause a service to issue outbound HTTP requests to a host that is not fixed in the
deployment's own configuration:

* the **things** service fetches a [WoT ThingModel](basic-wot-integration.html) when a Thing or
  Feature `definition` contains an `http(s)://` URL &mdash; the URL comes from the API caller, and
  the `tm:extends`, `tm:ref` and `tm:submodel` links of the fetched model are followed as well;
* the **connectivity** service connects to the targets of configured connections.

Because these requests originate inside the cluster, an unrestricted target host would let a caller
reach internal endpoints that are not exposed externally &mdash; cloud instance-metadata services,
the Kubernetes API server, internal admin interfaces &mdash; which is a classic Server-Side Request
Forgery (SSRF) exposure.

Both services validate the target host before connecting, using the same configuration keys and the
same semantics:

| | things (WoT) | connectivity |
|---|---|---|
| Configuration path | `ditto.things.wot.http.security` | `ditto.connectivity.connection` |
| Active by default | yes (`enabled = true`) | **no** &mdash; `blocked-hostnames` is empty, which disables validation entirely |
| Keys | `allowed-hostnames`, `blocked-hostnames`, `blocked-subnets`, `blocked-host-regex` | same |

**Understand what the allow-list does.** In both services the validation is a *block*-list: hosts
resolving to loopback, link-local (covering the cloud metadata address `169.254.169.254`),
site-local, IPv6 unique-local and multicast or wildcard addresses are rejected, and
`allowed-hostnames` *overrides* those checks for deployments that intentionally serve ThingModels or
run connection targets on an internal host. It is **not** a gate: adding entries to
`allowed-hostnames` does not restrict anything, and any host that does not resolve into a blocked
range remains reachable. In particular this means an internal service that lives on
publicly-routable address space is not covered by the address-class checks.

Recommended steps:

* **Enable connectivity's validation.** It is inert until `blocked-hostnames` is non-empty; setting
  it to `localhost` is enough to activate the built-in address-class checks
  (`CONNECTIVITY_CONNECTION_BLOCKED_HOSTNAMES`).
* **Add your own ranges.** Use `blocked-subnets` for internal networks the address classes do not
  cover, and `blocked-host-regex` for internal DNS suffixes, e.g. `^.*\\.svc\\.cluster\\.local$`.
* **Restrict which ThingModel URLs may be used at all.** The
  [entity creation restriction](installation-operating.html#restricting-entity-creation) accepts
  wildcard patterns for `thing-definitions`, which is the closest thing to a true allow-list of
  ThingModel registries. Note that it applies to *creation* only, so it does not cover
  `migrateDefinition` or the `definition` modification endpoints &mdash; those are governed by the
  host validation above and by `WRITE` permission on the affected Thing.
* **Turn the feature off if unused.** If your deployment does not use the WoT integration, disable
  it (`DITTO_DEVOPS_FEATURE_WOT_INTEGRATION_ENABLED=false`) rather than relying on host validation.

{% include note.html content="Host validation resolves the target's hostname to decide whether to
allow the request, while the request itself resolves the hostname again independently. For hostnames
whose DNS is attacker-controlled, the two lookups can in principle return different addresses (DNS
rebinding), which a hostname-based check cannot fully prevent; literal-IP targets are always
validated. Treat the checks above as one layer and combine them with network-level egress controls
&mdash; see [Network isolation](#3-network-isolation-kubernetes) &mdash; that stop the things and
connectivity pods from reaching internal address ranges and the metadata endpoint at all." %}

## Summary

The default Docker Compose and Helm settings are tuned for getting started quickly, not for
production. If you keep the gateway behind an authenticating, header-sanitising proxy, isolate the
cluster network, rotate all sample credentials, restrict the DevOps endpoint, keep token lifetimes
short, and constrain outbound requests from the things and connectivity services, your deployment is
in good shape. Use the [checklist](#hardening-checklist) above as
a pre-production gate.
