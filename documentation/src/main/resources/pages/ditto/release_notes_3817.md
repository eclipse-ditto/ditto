---
title: Release notes 3.8.17
tags: [release_notes]
published: true
keywords: release notes, announcements, changelog
summary: "Version 3.8.17 of Eclipse Ditto, released on 18.12.2026"
permalink: release_notes_3817.html
---

This is a **security bugfix release** for the 3.8 line, no new features since
[3.8.16](release_notes_3816.html) were added. It contains **only** the fixes for those security vulnerabilities
also fixed in [3.9.12](release_notes_3912.html) which affect the 3.8 line — among them a takeover of Things by any
authenticated user, a stored cross-site scripting vulnerability in the Explorer UI and the disclosure of local files
of the connectivity service through JavaScript payload mapping — but no other changes.

{% include note.html content="**We recommend all users of the 3.8 line to update to this release.** Seven of the
eight vulnerabilities fixed in 3.9.12 also affect the 3.8 line and are fixed in this release. See the *Security fixes*
section below for the exact preconditions and for workarounds if you cannot upgrade immediately, and the *Migration
notes* for the behavior changes of the fixes." %}

## Changelog

### Security fixes

The vulnerabilities were reported and fixed privately, and are disclosed through the
[GitHub Security Advisory](https://github.com/eclipse-ditto/ditto/security/advisories) process. As the fixes were
merged from private forks, there are no public pull requests for them; the advisories are linked instead and carry
the full details, including the affected code, proofs of concept and the available workarounds.

| Severity | CVE                                                                                                                          | Affected component | Fixed in 3.8.17 |
|----------|------------------------------------------------------------------------------------------------------------------------------|--------------------|-----------------|
| **High** | [CVE-2026-151683](#security-fix-for-cve-2026-151683--takeover-of-a-thing-through-a-rejected-create-command)                  | things             | yes             |
| **High** | [CVE-2026-151685](#security-fix-for-cve-2026-151685--stored-cross-site-scripting-in-the-explorer-ui)                         | Explorer UI        | yes             |
| **High** | [CVE-2026-155500](#security-fix-for-cve-2026-155500--javascript-payload-mapping-reads-files-and-fetches-urls)                | connectivity       | yes             |
| **High** | [CVE-2026-152212](#security-fix-for-cve-2026-152212--search-sorting-and-paging-cursor-disclose-unreadable-field-values)      | things-search      | yes             |
| **High** | [CVE-2026-152786](#security-fix-for-cve-2026-152786--retrieving-a-part-of-a-thing-returns-values-the-requester-may-not-read) | things             | yes             |
| **High** | [CVE-2026-155502](#security-fix-for-cve-2026-155502--history-stream-discloses-unreadable-values)                             | things, policies   | yes             |
| **Low**  | [CVE-2026-152757](#security-fix-for-cve-2026-152757--entity-tags-and-conditional-requests-disclose-unreadable-values)        | things, policies   | yes             |

The vulnerability GHSA-f6pv-ffww-85hw (CVE-2026-155137) fixed in 3.9.12 does not affect the 3.8 line.

#### Security fix for CVE-2026-151683 — Takeover of a Thing through a rejected "create" command

Advisory [GHSA-hx7x-932h-mq5h](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-hx7x-932h-mq5h) /
CVE [CVE-2026-151683](https://nvd.nist.gov/vuln/detail/CVE-2026-151683)

Severity **high** (CVSS 4.0 score 8.7,
`CVSS:4.0/AV:N/AC:L/AT:N/PR:L/UI:N/VC:H/VI:H/VA:H/SC:N/SI:N/SA:N`).

Since 3.8.7, the things service caches the Policy ID of a Thing to enforce its commands. It took the Policy ID of a
`CreateThing` command into that cache **before** the command was authorized or persisted. When the Thing already
existed, the command was rejected (`409 things:thing.conflict`), but the cache kept the requester's Policy ID: all
following commands on that Thing — from anyone — were authorized against the requester's Policy
([CWE-284](https://cwe.mitre.org/data/definitions/284.html),
[CWE-863](https://cwe.mitre.org/data/definitions/863.html)).

**Any authenticated subject** that may create a Policy (the default) and knows the ID of a Thing could therefore read
and modify the Thing and point it to its own Policy with a single Ditto Protocol `create` command (WebSocket or
connection), locking the legitimate subjects out. Referencing a Policy the requester has no access to, or which does
not exist, still locked everybody else out of the Thing. While the cache was poisoned, the Thing's events were
delivered according to the requester's Policy as well. The HTTP API cannot trigger the issue.

The same kind of rejected "create" triggered two further flaws, fixed together with it:

* **Deletion of the Thing's Policy** (since 3.2.0): a Policy created as part of a successful Thing creation (default
  Policy, inline `_policy` or `_copyPolicyFrom`) was remembered for a rollback and deleted when a later "create" of the
  same Thing failed, regardless of who sent it. The Thing was then left without a Policy, and whoever created a new
  Policy with that ID controlled the Thing.
* **Outdated Policy after an authorization change** (since 3.8.7): the Policy ID read while enforcing a command which
  changes the Thing's authorization (e.g. `ModifyPolicyId`, `ModifyThing` with a `policyId`) could stay cached,
  so subjects whose access was revoked by switching the Thing to another Policy kept their access until the Thing's
  actor was passivated.

On the 3.8 line, the cache issues affect 3.8.7 up to and including 3.8.16, the Policy deletion affects all versions
since 3.2.0. A `CreateThing` no longer populates the Policy ID cache, Policy IDs read for authorization-changing
commands are no longer cached, and only a Policy created for the failing `CreateThing` itself is rolled back.

If you cannot upgrade immediately, restrict the creation of Things to trusted subjects with the [entity creation
configuration](installation-operating.html#restricting-entity-creation) (Helm `things.config.entityCreation`), which is
checked before the vulnerable code runs, and block the WebSocket endpoint `/ws` for untrusted users if they don't need
it. After revoking access by switching a Thing to another Policy, restart the things service.

#### Security fix for CVE-2026-151685 — Stored cross-site scripting in the Explorer UI

Advisory [GHSA-822q-9r9r-ppgj](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-822q-9r9r-ppgj) /
CVE [CVE-2026-151685](https://nvd.nist.gov/vuln/detail/CVE-2026-151685)

Severity **high** (CVSS 4.0 score 8.4,
`CVSS:4.0/AV:N/AC:L/AT:N/PR:L/UI:P/VC:H/VI:L/VA:N/SC:H/SI:H/SA:N`).

The [Explorer UI](user-interface.html) put values controlled by devices into HTML without escaping them
([CWE-79](https://cwe.mitre.org/data/definitions/79.html)):

* the attribute keys and Feature IDs of the selected Thing were written into the entries of the "Incoming Thing
  Updates" filter dropdown (since 3.5.0),
* the `status` of an error response was written into the error toast — including the response of a device to a
  message sent from the "Send Message" tabs (since 3.1.0).

A subject that may only write attributes of a Thing — typically the device itself — could store an attribute key
which runs script in the Explorer UI as soon as an operator selects that Thing, and a device could do the same with
the response to a message. The script could read the credentials stored in the Explorer UI, including the DevOps
credentials, and use them against the Ditto API.

On the 3.8 line, the Explorer UI (`eclipse/ditto-ui`) of all versions since 3.1.0 up to and including 3.8.16 is
affected. Dropdown entries and toasts are now built with DOM APIs, so that no value is parsed as HTML any more.

If you cannot upgrade immediately, serve the Explorer UI with a Content-Security-Policy which disallows inline
scripts, e.g. `script-src 'self' https://cdnjs.cloudflare.com; object-src 'none'; base-uri 'self'`, or disable the
Explorer UI where it isn't needed (Helm `dittoui.enabled: false`).

#### Security fix for CVE-2026-155500 — JavaScript payload mapping reads files and fetches URLs

Advisory [GHSA-9vrp-8pg4-7wmm](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-9vrp-8pg4-7wmm) /
CVE [CVE-2026-155500](https://nvd.nist.gov/vuln/detail/CVE-2026-155500)

Severity **high** (CVSS 4.0 score 8.2,
`CVSS:4.0/AV:N/AC:L/AT:N/PR:H/UI:N/VC:H/VI:N/VA:N/SC:H/SI:N/SA:N`).

The [JavaScript payload mapping](connectivity-mapping.html#javascript-mapping-engine) offers a CommonJS `require()`
which is restricted to the libraries bundled with Ditto and the configured `commonJsModulePath`. The underlying Rhino
engine loaded a module **before** it checked that restriction: a mapping script calling `require()` with a `file:` or
`http:` URL, an absolute path or `..` segments made the connectivity service read local files or send HTTP requests to
internal services, and the resulting error — returned e.g. when testing a connection — contained the first line of
the content ([CWE-73](https://cwe.mitre.org/data/definitions/73.html),
[CWE-918](https://cwe.mitre.org/data/definitions/918.html),
[CWE-209](https://cwe.mitre.org/data/definitions/209.html)). Files without line breaks, such as
`/proc/self/environ`, were returned completely — including the environment of the connectivity service, which may
contain the MongoDB credentials and the key which encrypts connection credentials at rest.

The precondition is the permission to create, modify or test connections (DevOps credentials by default). On the 3.8
line, all versions since 2.2.0 up to and including 3.8.16 are affected. Module IDs outside the bundled libraries and
the `commonJsModulePath` (absolute URLs of any scheme, absolute paths, `..` segments, directories) are now treated as
not existing before anything is opened, and error messages only contain source lines of the mapping script itself.

If you cannot upgrade immediately, restrict who may create, modify or test connections, and review the
`incomingScript` / `outgoingScript` of existing JavaScript mappings for `require(` calls with absolute URLs or paths.
If MongoDB credentials or the connection encryption key are passed to the connectivity service as environment
variables and untrusted users could create or test connections, consider rotating them.

#### Security fix for CVE-2026-152212 — Search sorting and paging cursor disclose unreadable field values

Advisory [GHSA-jq5h-3q3j-82mf](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-jq5h-3q3j-82mf) /
CVE [CVE-2026-152212](https://nvd.nist.gov/vuln/detail/CVE-2026-152212)

Severity **high** (CVSS 4.0 score 7.1,
`CVSS:4.0/AV:N/AC:L/AT:N/PR:L/UI:N/VC:H/VI:N/VA:N/SC:N/SI:N/SA:N`).

The [search](basic-search.html#sorting-and-paging-options) checked the fields used in a `filter` against the
requester's field-level `READ` permissions, but not the fields used to `sort` the result. A requester who may read
only parts of Things learned the order of the values of a field it may not read, and the paging `cursor` of every
non-final result page contained the sort values of the last Thing of the page in plain text
([CWE-200](https://cwe.mitre.org/data/definitions/200.html),
[CWE-863](https://cwe.mitre.org/data/definitions/863.html)). Sorting by a field holding an object additionally
revealed fields inside that object on which `READ` was revoked. The order is also revealed by the search protocol
over WebSocket and connections.

On the 3.8 line, all versions since 0.9.0 up to and including 3.8.16 are affected. A sorted search now only contains
Things whose sort field values the requester may read, sorting by `thingId` and `namespace` is not restricted. The
statement in [GHSA-3fx4-8jrp-7pqm](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-3fx4-8jrp-7pqm)
and in the [3.8.15 release notes](release_notes_3815.html) that searching Things is not affected by partial `READ`
leaks was wrong for sorting.

There is no complete workaround. A reverse proxy can reject HTTP search requests with a `sort` option other than
`sort(+thingId)` or `sort(-thingId)`; this does not cover the search protocol over WebSocket and connections.

#### Security fix for CVE-2026-152786 — Retrieving a part of a Thing returns values the requester may not read

Advisory [GHSA-mcj6-qw43-r7w3](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-mcj6-qw43-r7w3) /
CVE [CVE-2026-152786](https://nvd.nist.gov/vuln/detail/CVE-2026-152786)

Severity **high** (CVSS 4.0 score 7.1,
`CVSS:4.0/AV:N/AC:L/AT:N/PR:L/UI:N/VC:H/VI:N/VA:N/SC:N/SI:N/SA:N`).

[Retrieving a part of a Thing](httpapi-concepts.html#partial-requests) requires `READ` on its path or on any path
below it; the response is then filtered to what the requester may read. This filtering only applied to JSON objects
([CWE-200](https://cwe.mitre.org/data/definitions/200.html),
[CWE-863](https://cwe.mitre.org/data/definitions/863.html)):

* **arrays** were returned unfiltered, including fields of the JSON objects in them on which `READ` is revoked or not
  granted — e.g. with `READ` granted on `thing:/` and revoked on `thing:/attributes/users/password`, retrieving
  `attributes/users` returned the `password` of all users,
* **strings, numbers and booleans** were returned completely to requesters who may only read a path below them,
* fields named `thingId` were returned from **any** retrieved part of a Thing to every requester who may read any
  part of it.

Retrieving the whole Thing correctly hid all these values. This applies to the HTTP API and the Ditto Protocol, for
the twin and the live channel.

On the 3.8 line, all versions since 0.3.0-M2 up to and including 3.8.16 are affected. A retrieved part of a Thing is
now returned exactly as it is part of the requester's view of the whole Thing; if nothing of a value which is not a
JSON object may be read, the request is answered with the "not accessible" error (`404`) of the resource. The
[policy documentation](basic-policy.html#which-resources-can-be-controlled) describes how permissions apply to
arrays.

{% include warning.html content="**Limitation of the fix in 3.8.17:** with the memory-optimized policy evaluator,
    used when `DITTO_DEVOPS_FEATURE_POLICY_ENFORCEMENT_USE_THROUGHPUT_OPTIMIZED_EVALUATOR_ENABLED` is set to `false`
    (Helm `global.featureFlags.policyEnforcementUseThroughputOptimizedEvaluatorEnabled: false`), the fields of JSON
    objects in arrays on which `READ` is revoked or not granted are still returned — also when retrieving the whole
    Thing. The default, throughput-optimized evaluator is fixed. The memory-optimized evaluator of the 3.8 line
    differs too much to backport its fix, which is part of [3.9.12](release_notes_3912.html). If you use it, switch
    back to the default evaluator (remove the setting or set it to `true` on all Ditto services) or upgrade to 3.9.12." %}

If you cannot upgrade immediately, review Policies for `READ` revocations or grants on fields of JSON objects inside
arrays and for `READ` grants below values which are not JSON objects, and move fields which must not be readable out
of arrays.

#### Security fix for CVE-2026-155502 — History stream discloses unreadable values

Advisory [GHSA-g29x-g22f-q87r](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-g29x-g22f-q87r) /
CVE [CVE-2026-155502](https://nvd.nist.gov/vuln/detail/CVE-2026-155502)

Severity **high** (CVSS 4.0 score 7.1,
`CVSS:4.0/AV:N/AC:L/AT:N/PR:L/UI:N/VC:H/VI:L/VA:N/SC:N/SI:N/SA:N`).

Found by the Eclipse Ditto maintainers: [streaming the history](basic-history.html) of a Thing or Policy
(`subscribeForPersistedEvents` via WebSocket or connections) only required `READ` on the path chosen by the requester
— for Policies only `READ` on any part — but the streamed events were not filtered. A subject that may read only a
part of a Thing or Policy received all its values still in the journal, including fields on which `READ` is revoked
and former values ([CWE-863](https://cwe.mitre.org/data/definitions/863.html)). The two further issues of the advisory
(policy import entries and entry references) only affect the 3.9 line.

On the 3.8 line, all versions since 3.2.0 up to and including 3.8.16 are affected. Streaming the history now requires
unrestricted `READ` on the whole Thing (`thing:/`) or Policy (`policy:/`), independently of the path of the
subscription.

If you cannot upgrade immediately, do not grant partial `READ` to untrusted subjects on Things and Policies with
content they must not see, or disable the history API with `DITTO_DEVOPS_FEATURE_HISTORICAL_APIS_ENABLED=false` on all
Ditto services (this also disables retrieving Things and Policies at a historical revision or timestamp).

#### Security fix for CVE-2026-152757 — Entity tags and conditional requests disclose unreadable values

Advisory [GHSA-wgxh-7f3w-wg72](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-wgxh-7f3w-wg72) /
CVE [CVE-2026-152757](https://nvd.nist.gov/vuln/detail/CVE-2026-152757)

Severity **low** (CVSS 4.0 score 2.3,
`CVSS:4.0/AV:N/AC:L/AT:P/PR:L/UI:N/VC:L/VI:N/VA:N/SC:N/SI:N/SA:N`).

The [entity tag](httpapi-concepts.html#etag) of a sub-resource of a Thing (attributes, a Feature, Feature properties,
...) is a hash of its **complete** value, and the [conditional headers](httpapi-concepts.html#conditional-headers)
`If-Match`, `If-None-Match` and `if-equal` were evaluated against the complete value. For a requester who may read a
sub-resource only partially, or may write but not read a field, the `ETag` of filtered and `PATCH` responses, the
outcome of conditional requests and the entity tag in `412` responses depended on values it may not read
([CWE-204](https://cwe.mitre.org/data/definitions/204.html),
[CWE-863](https://cwe.mitre.org/data/definitions/863.html)). By comparing them with hashes of candidate values,
low-entropy values such as PINs, states or small numbers could be recovered. The same applied to the sub-resources of
Policies (entries, subjects and resources of an entry, imports), whose values are far less practical to guess.

On the 3.8 line, all versions since 0.8.0 up to and including 3.8.16 are affected. For resources the requester may
not read completely, the things and policies services no longer return an `ETag`, ignore `If-Match` / `If-None-Match`
with entity tags on reads and reject them with `412` on writes, independently of the current value, and ignore
`if-equal`.

If you cannot upgrade immediately, avoid partial `READ` and `WRITE` without `READ` on sub-resources holding
low-entropy secrets for untrusted subjects, or remove the `ETag` response header and the conditional request headers
for Thing sub-resources at a reverse proxy (this does not cover the Ditto Protocol over WebSocket and connections).


### Helm Chart

The Helm chart was updated to version `3.8.17`, bumping the Ditto `appVersion` to `3.8.17`. The security fixes of
this release need no changes of the chart configuration.


## Migration notes

There are no migration steps required for the Ditto data model or APIs. However, the security fixes change the
behavior for requesters who may read Things and Policies only partially:

* **Retrieving parts of Things**
  ([CVE-2026-152786](#security-fix-for-cve-2026-152786--retrieving-a-part-of-a-thing-returns-values-the-requester-may-not-read)):
  a requester who may read only parts of a value which is not a JSON object gets the "not accessible" error (`404`)
  instead of the value, or an array containing only the fields of its JSON objects it may read. Fields named
  `thingId` inside parts of a Thing are only returned if the requester may read them. This does not apply to the
  memory-optimized policy evaluator, see the limitation described for the fix.
* **Sorted search**
  ([CVE-2026-152212](#security-fix-for-cve-2026-152212--search-sorting-and-paging-cursor-disclose-unreadable-field-values)):
  sorting by a field leaves out the Things on which the requester may not read that field, and Things whose value of
  a sort field is a JSON object.
* **Entity tags and conditional requests**
  ([CVE-2026-152757](#security-fix-for-cve-2026-152757--entity-tags-and-conditional-requests-disclose-unreadable-values)):
  for Thing and Policy resources the requester may not read completely, responses contain no `ETag`, `If-Match` /
  `If-None-Match` with entity tags are ignored on reads and fail with `412` on writes, and `if-equal` is ignored.
* **History stream**
  ([CVE-2026-155502](#security-fix-for-cve-2026-155502--history-stream-discloses-unreadable-values)):
  streaming the history of a Thing or Policy requires unrestricted `READ` on the whole Thing (`thing:/`) or Policy
  (`policy:/`), independently of the path of the subscription.
* **Explorer UI toasts**
  ([CVE-2026-151685](#security-fix-for-cve-2026-151685--stored-cross-site-scripting-in-the-explorer-ui)):
  error and info toasts show their texts as plain text; markup is no longer rendered.
