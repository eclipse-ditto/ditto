# Eclipse Ditto Helm Chart Changelog

All notable changes to the Eclipse Ditto Helm chart are documented in this file.

The chart version (`Chart.yaml` → `version`) is tracked **independently** of the Ditto application
version (`Chart.yaml` → `appVersion`) since Ditto 3.9.0. The chart follows
[Semantic Versioning](https://semver.org/):

- **MAJOR** — incompatible changes to `values.yaml` keys, removed templates, or required user action on upgrade.
- **MINOR** — backwards-compatible new configuration options or templates.
- **PATCH** — backwards-compatible fixes, doc-only changes, dependency bumps without behavior change.

Each entry is grouped under one of the standard [Keep a Changelog](https://keepachangelog.com/)
sections: `Added`, `Changed`, `Deprecated`, `Removed`, `Fixed`, `Security`.

## [Unreleased]

### Added
- New `global.persistenceBackend` (default `mongodb`, alternative `postgresql`). It is rendered as the
  `DITTO_PERSISTENCE_BACKEND` env var, the first entry of the container `env`, into the policies, things,
  connectivity and things-search deployments, and selects the image folder `/opt/ditto/backends/<value>/`. The
  gateway is not changed. The new `policies.persistenceBackend`, `things.persistenceBackend`,
  `connectivity.persistenceBackend` and `thingsSearch.persistenceBackend` (default empty) override it for one service.
- New `global.featureFlags.hideInaccessibleEntityExistenceEnabled` (default `true`), passed to the things and
  policies services. When enabled, requesters without any permission on a thing or policy get the same "not found"
  error for every rejected request, regardless of whether the entity exists. Set it to `false` to restore the
  previous, resource-specific errors (e.g. `403 things:thing.notmodifiable`) which allow to determine whether an
  entity exists ([#2596](https://github.com/eclipse-ditto/ditto/pull/2596))
- The Helm side of the PostgreSQL persistence and search backends: `global.persistenceBackend` above and the two
  entries that follow. A deployment on MongoDB needs no change. Its manifests differ from the previous chart version
  by `DITTO_PERSISTENCE_BACKEND=mongodb` in the policies, things, connectivity and things-search Deployments and by
  the seven new `ENFORCEMENT_CREATED_POLICY_ROLLBACK_*` environment variables of the things Deployment (the last
  entry), whose defaults equal the service's built-in defaults.
- New `postgres.tls` block (default `enabled: false`) for Ditto services on the opt-in PostgreSQL backend: `caCert`
  (PEM, may be a multi-CA bundle for staged CA rotation) is rendered into a new managed `<fullname>-postgres-tls`
  Secret (i.e. `<release>-ditto-postgres-tls` unless the release name contains `ditto` or `fullnameOverride` is set)
  by the new template `postgres-tls-secret.yaml`, or `existingSecret` names a pre-created Secret holding the key
  `ca.crt` instead; `mTLS.enabled` with `mTLS.clientCert` / `mTLS.clientKey` (PKCS#8) adds the client certificate
  as `tls.crt` / `tls.key`. When enabled, the policies, things, connectivity and things-search deployments mount the
  Secret read-only at `postgres.tls.mountPath` (default `/etc/ditto/pg-tls`), so that, with
  `POSTGRES_SSL_MODE=verify-full`, `POSTGRES_SSL_ROOT_CERT=/etc/ditto/pg-tls/ca.crt` lets the r2dbc client verify
  PostgreSQL or a TLS-terminating PgBouncer.
- New `policies.extraInitContainers`, `things.extraInitContainers`, `thingsSearch.extraInitContainers` and
  `connectivity.extraInitContainers` (default empty), rendered after the built-in init containers of the respective
  deployment. `values.yaml` carries commented `POSTGRES_POOL_MAX_SIZE` examples under `extraEnv`. The `POSTGRES_*`
  connection variables go through `extraEnv`; chart-native PostgreSQL connection values are a later step.
- New `things.config.policiesEnforcer.createdPolicyRollback` (defaults `askTimeout` 3s, `retryStrategy`
  `BACKOFF_DELAY`, `retryAttempts` 3, `fixedDelay` 2s, `backOffDelay` 500ms–4s with `randomFactor` 0.5), passed to
  the things service as `ENFORCEMENT_CREATED_POLICY_ROLLBACK_*`. It configures the bounded retries of the deletion of
  a policy that the things service created for a thing whose creation then failed.

### Changed
- A deployment built from a pre-release state of this chart that stages the PostgreSQL JARs into
  `/opt/ditto/extensions/` (an `extraInitContainers` entry plus a `ditto-extensions` volume) must remove that init
  container and volume and set `global.persistenceBackend: postgresql`: the images carry both backends in
  `/opt/ditto/backends/`. A deployment that keeps the staging with the default value refuses to boot, because the
  services find two backends on the classpath (the `mongodb` folder and the staged JARs).
- The default search-provider, event-adapter and metrics-builder class names changed. Only deployments that pinned
  them, for example through `systemProps` or extension confs, are affected. Two log lines of connectivity and policies
  come from the loggers `ConnectivityEventSerializer` and `PolicyEventSerializer` instead of
  `ConnectivityMongoEventAdapter` and `AbstractPolicyMongoEventAdapter`. The old and new names are listed in
  [Upgrading a deployment that names backend classes in its configuration](https://www.eclipse.dev/ditto/installation-extending.html#upgrading-a-deployment-that-names-backend-classes-in-its-configuration).

## [4.11.0]

Bumped Ditto `appVersion` to `3.9.11`.

## [4.10.1]

### Removed
- The JVM option `-XX:-UseBASE64Intrinsics`, added to the default `global.jvmOptions` in 4.9.0 as mitigation of the
  JDK vulnerability [CVE-2026-114938](https://nvd.nist.gov/vuln/detail/CVE-2026-114938) ("Java4Shell"), is removed
  again: the Ditto `3.9.10` Docker images are based on the fixed JDK `25.0.5.1`. Installations running older Ditto
  images (`3.9.9` or earlier) with this chart version should keep adding the option to `global.jvmOptions` until they
  update the images

### Fixed
- The policies deployment appended `policies.additionalJvmOptions` directly to the `global.pekkoOptions` in
  `JAVA_TOOL_OPTIONS`, without a separating space, so that the policies service could not start when
  `policies.additionalJvmOptions` was set

## [4.10.0]

Bumped Ditto `appVersion` to `3.9.10`.

### Security
- Fixed an unauthenticated impersonation of policy subjects
  ([GHSA-f779-cv8j-4p59](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-f779-cv8j-4p59),
  CVE-2026-135150):
  - The bundled nginx now clears the `x-ditto-pre-authenticated` header in all locations which proxy to the gateway
    without nginx authentication (`/api/2/connections`, `/health`, `/status`, `/stats`, `/devops`), so a
    client-supplied header is never forwarded to the gateway.
  - Rendering the chart now fails if `ingress.enabled` is `true` while Ditto pre-authentication is enabled
    (`global.jwtOnly: false` or `gateway.config.authentication.enablePreAuthentication: true`), as the Ingress routes
    requests directly to the gateway. **Action required** for such installations: either set `global.jwtOnly: true`
    (recommended), or make sure the ingress controller sets the header from a verified identity or removes it on every
    path and confirm that with the new `ingress.preAuthenticationHeaderSanitized: true`.
    Although this requires user action on upgrade, it is intentionally released as a minor version, as an exception
    for this security fix.

## [4.9.0]

Bumped Ditto `appVersion` to `3.9.9`.

### Added
- New `gateway.config.streaming.maxSessionLag` (default `0s`, disabled), passed to the gateway as
  `GATEWAY_STREAMING_MAX_SESSION_LAG`. When set, a websocket or SSE session whose mailbox delays messages longer
  than this is closed instead of letting its backlog grow until the gateway runs out of heap
  ([#2630](https://github.com/eclipse-ditto/ditto/pull/2630))
- New `policiesEnforcer.cache.expireAfterWriteJitter` for `things`, `policies` and `connectivity` (default `0.0`,
  disabled), passed as `DITTO_POLICIES_ENFORCER_CACHE_EXPIRE_AFTER_WRITE_JITTER`. When set to e.g. `0.2`, the
  `expireAfterWrite` of each loaded policy enforcer is randomly varied by +/-20%, so enforcers loaded at the same time
  (e.g. after a restart) are no longer all reloaded at the same time every `expireAfterWrite`
  ([#2650](https://github.com/eclipse-ditto/ditto/pull/2650))

### Security
- The nginx detection of `Authorization: Bearer ...` requests, which skip nginx Basic auth and are forwarded to the
  gateway without the `x-ditto-pre-authenticated` header, is anchored to the start of the header (`~^Bearer `).
  `values.yaml` documents that `global.jwtOnly: false` implicitly enables pre-authentication in the gateway.
  Together with the gateway fix in Ditto 3.9.9, which only reads the pre-authenticated subject from the header and no
  longer from a query parameter, this fixes the impersonation of arbitrary subjects by unauthenticated clients in the
  chart's default configuration (`global.jwtOnly: false`). Part of the fix for the vulnerability
  [CVE-2026-120753](https://nvd.nist.gov/vuln/detail/CVE-2026-120753) /
  [GHSA-chwq-wg27-qvfr](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-chwq-wg27-qvfr)
- `-XX:-UseBASE64Intrinsics` is added to the default `global.jvmOptions`, mitigating the JDK vulnerability
  [CVE-2026-114938](https://nvd.nist.gov/vuln/detail/CVE-2026-114938) ("Java4Shell", heap overflow in the Base64
  decoder intrinsic on x86-64 CPUs with AVX-512 VBMI) of the JDK `25.0.5` shipped in the Ditto `3.9.9` Docker images.
  The option only makes Base64 encoding and decoding slower. Installations overriding `global.jvmOptions` must add it
  themselves. It will be removed again once the Docker images are based on a fixed JDK (`25.0.5.1` or later)

## [4.8.0]

Bumped Ditto `appVersion` to `3.9.8`. Also contains the fix planned for the never released chart version `4.7.1`.

### Added
- New `dittoui.environmentsURL.allowedOrigins` (default `[]`), rendered into a new `<release>-ui-config` ConfigMap
  which is mounted as `ui-config.json` into the Ditto UI and the Swagger UI. It lists additional origins from which
  the UIs may load environments via the `environmentsURL` query parameter. Only add fully trusted origins - `"*"`
  accepts any origin and makes the UIs vulnerable to session takeover via crafted links.

### Security
- The Ditto UI and the Swagger UI only load environments via the `environmentsURL` query parameter from their own
  origin (or the configured `dittoui.environmentsURL.allowedOrigins`), and never from paths containing `/api/` or
  `/ws/`. Previously, a crafted link could load environments with an attacker-controlled OIDC provider or Ditto API
  URI, leaking the user's tokens and credentials.
  Part of the fix for the vulnerability
  [CVE-2026-107503](https://nvd.nist.gov/vuln/detail/CVE-2026-107503) /
  [GHSA-8767-g5qv-9jcf](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-8767-g5qv-9jcf).

### Fixed
- `thingsSearch.config.customIndexes` never reached Ditto: the template rendered the block under
  `ditto.search.updater.persistence.custom-indexes`, while `SearchConfigValue.CUSTOM_INDEXES` declares the
  path `index-initialization.custom-indexes` (as documented in `search.conf`, where `custom-indexes` sits
  inside the `index-initialization` block next to `activated-index-names`). Because
  `IndexInitializer.dropUndefinedIndices()` removes every index that is neither built-in nor a *configured*
  custom index, declaring a custom index made Ditto **drop** it on startup instead of creating and keeping
  it. Operators who had pre-created the index manually lost it on the next things-search restart. The fix
  is positional only — the emitted HOCON shape is unchanged

## [4.7.0]

Bumped Ditto `appVersion` to `3.9.7`.

### Added
- New `hostValidation` block under the `wot` config of the `things` service, restricting to which hosts WoT
  ThingModels may be fetched via HTTP. Part of the fix for the SSRF vulnerability
  [CVE-2026-84175](https://nvd.nist.gov/vuln/detail/CVE-2026-84175) /
  [GHSA-7f3j-xpvm-wwmg](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-7f3j-xpvm-wwmg).
  Contains `enabled` (default `true`), `allowedHostnames`, `blockedHostnames`,
  `blockedSubnets` (default `100.64.0.0/10`), `blockedHostRegex` and `maxRedirects` (default `5`).
  **Action required** for deployments intentionally serving ThingModels from an internal host: add that host
  to `allowedHostnames`
- New `authorizationMemoMaxSize` (default `10000`) under the policy-enforcer `cache` config of the `policies`,
  `things` and `connectivity` services, bounding the per-enforcer memo of authorization verdicts so the policy
  tree is no longer walked on every authorization check. Set to `0` to disable the memoization entirely — no
  maps are then allocated at all
  ([#2514](https://github.com/eclipse-ditto/ditto/pull/2514))
- New optional `customMetricsPersistence` and `customAggregationMetricsPersistence` blocks under the
  `operator-metrics` config of the `things-search` service, overriding the MongoDB `readPreference` /
  `readConcern` used by the operator metrics independently from the general `query.persistence` settings.
  Both are only rendered when configured and fall back to `query.persistence` when absent
  ([#2510](https://github.com/eclipse-ditto/ditto/pull/2510))

### Changed
- Bumped the bundled `nginx` image from `1.28.2` to `1.30.4` and switched its repository from
  `public.ecr.aws/nginx/nginx` to `docker.io/nginx`; bumped the bundled `swagger-ui` image from `v5.32.6` to
  `v5.32.8`

### Fixed
- Swagger UI deployment: add the volumes and `volumeMounts` required to mount the OpenID Connect JavaScript,
  fixing the Swagger UI OIDC login ([#2478](https://github.com/eclipse-ditto/ditto/pull/2478), backported via
  [#2533](https://github.com/eclipse-ditto/ditto/pull/2533)). This was previously listed under `4.3.0`, but
  the change had not actually been part of that release branch — see the corrected note there

## [4.6.0]

Bumped Ditto `appVersion` to `3.9.6`.

Ditto 3.9.6 is a bugfix release with no chart-facing configuration changes; this chart version only tracks
the new application version.

## [4.5.0]

Bumped Ditto `appVersion` to `3.9.5`.

### Added
- New `global.cluster.singletonMinNumberOfHandOverRetries` (default `30`), wired into all five service
  deployments. It raises `pekko.cluster.singleton.min-number-of-hand-over-retries` from the Pekko default of
  `15` so the new oldest node waits for the previous oldest's removal to be gossiped during a rolling update,
  avoiding a `ClusterSingletonManagerIsStuck` that could restart pods with a status-route bind failure
  ([#2496](https://github.com/eclipse-ditto/ditto/pull/2496))

### Changed
- The gateway devops and status `Secret` passwords are now only materialised when they are actually consumed,
  i.e. when the respective `devops.authMethod` / `devops.statusAuthMethod` is `basic` (or an explicit password
  is provided). When `oauth2` (JWT) devops authentication is used, no password is generated and the
  corresponding `devops-password` / `status-password` env var references are marked `optional`
  ([#2500](https://github.com/eclipse-ditto/ditto/pull/2500))

### Fixed
- Stop the gateway `Secret` from churning on every render (and restarting the gateway on every ArgoCD sync)
  when devops passwords are not explicitly set: the `randAlphaNum` fallback previously regenerated the password
  on each template render even under `oauth2` auth where it was never used
  ([#2500](https://github.com/eclipse-ditto/ditto/pull/2500))

## [4.4.0]

Bumped Ditto `appVersion` to `3.9.4`.

### Added
- New cluster-wide `global.pubsub.preSerializeFanoutEnabled` (default `false`), applied to the publishing
  services `things`, `policies` and `connectivity`. When enabled, a published signal is serialized once and
  reused across all remote fan-out destinations instead of once per destination. Off by default; only enable
  after the whole fleet runs Ditto `3.9.4` or later
  ([#2485](https://github.com/eclipse-ditto/ditto/pull/2485))
- New `readClassificationMaxSize` (default `1000`) under the policy-enforcer `cache` config of the `policies`,
  `things` and `connectivity` services, bounding the per-enforcer memo of `classifySubjects(resource, READ)`
  results so the policy tree is no longer re-walked for the READ subject classification on every event
  ([#2484](https://github.com/eclipse-ditto/ditto/pull/2484))

## [4.3.0]

Bumped Ditto `appVersion` to `3.9.3`.

### Added
- New `namespaceFilteredMaxSize` (default `100`) under the policy-enforcer `cache` config of the
  `policies`, `things` and `connectivity` services, bounding the per-enforcer cache of namespace-filtered
  enforcers so the enforcer tree is no longer rebuilt per signal for policies with namespace-scoped entries
  ([#2480](https://github.com/eclipse-ditto/ditto/pull/2480))

### Fixed
- ~~Swagger UI deployment: add the volumes and `volumeMounts` required to mount the OpenID Connect JavaScript,
  fixing the Swagger UI OIDC login ([#2478](https://github.com/eclipse-ditto/ditto/pull/2478))~~
  **Correction:** this entry was premature. [#2478](https://github.com/eclipse-ditto/ditto/pull/2478) was
  merged to `master` before `4.3.0` was cut, but was never cherry-picked to the release branch, so the mount
  is **not** contained in chart versions `4.3.0` through `4.6.0`. It ships with the next chart release; see
  `[Unreleased]`

## [4.2.0]

Bumped Ditto `appVersion` to `3.9.2`.

## [4.1.0]

Bumped Ditto `appVersion` to `3.9.1`.

### Added
- Allow configuring `issuers` for OpenID Connect in Helm values
  ([#2442](https://github.com/eclipse-ditto/ditto/pull/2442))
- New `global.featureFlags.policyLockoutPreventionEnabled` to disable the policy:/-WRITE
  lockout-prevention check in `PoliciesValidator` (useful when namespace-scoped root
  policies supply the required permission)
  ([#2456](https://github.com/eclipse-ditto/ditto/pull/2456))

### Fixed
- Service account template: fix annotation indentation (multiple annotations previously
  failed to render) and move labels to the appropriate key
  ([#2455](https://github.com/eclipse-ditto/ditto/pull/2455))

## [4.0.0]

Bumped Ditto `appVersion` to `3.9.0`.

_First chart release after decoupling the Helm chart version from the Ditto application version.
For changes prior to this changelog being introduced, see the
[GitHub PR history](https://github.com/eclipse-ditto/ditto/pulls?q=is%3Apr+label%3A%22Helm+chart%22+is%3Aclosed)
filtered by the `Helm chart` label._

[Unreleased]: https://github.com/eclipse-ditto/ditto/compare/helm-chart-4.2.0...HEAD
[4.2.0]: https://github.com/eclipse-ditto/ditto/compare/helm-chart-4.1.0...helm-chart-4.2.0
[4.1.0]: https://github.com/eclipse-ditto/ditto/compare/helm-chart-4.0.0...helm-chart-4.1.0
[4.0.0]: https://github.com/eclipse-ditto/ditto/releases/tag/helm-chart-4.0.0
