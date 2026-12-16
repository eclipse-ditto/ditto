---
title: Release notes 3.9.12
tags: [release_notes]
published: true
keywords: release notes, announcements, changelog
summary: "Version 3.9.12 of Eclipse Ditto, released on 17.12.2026"
permalink: release_notes_3912.html
---

This is a **security bugfix release**, no new features since [3.9.11](release_notes_3911.html) were added.
It fixes five security vulnerabilities — among them a takeover of Things by any authenticated user and a stored
cross-site scripting vulnerability in the Explorer UI — reduces the CPU usage of connections and contains a few
bugfixes.

{% include note.html content="**We recommend all users to update to this release.** See the *Security fixes* section
below for the exact preconditions and for workarounds if you cannot upgrade immediately, and the *Migration notes* for
the behavior changes of the fixes. All five vulnerabilities also affect the 3.8 line and are fixed in
[3.8.17](release_notes_3817.html)." %}

## Changelog

Compared to the latest release [3.9.11](release_notes_3911.html), the following security fixes, changes and bugfixes
were added.

### Security fixes

The vulnerabilities were reported and fixed privately, and are disclosed through the
[GitHub Security Advisory](https://github.com/eclipse-ditto/ditto/security/advisories) process. As the fixes were
merged from private forks, there are no public pull requests for them; the advisories are linked instead and carry
the full details, including the affected code, proofs of concept and the available workarounds.

| Severity | CVE                                                                                                                          | Affected component | Fixed in 3.9.12 |
|----------|------------------------------------------------------------------------------------------------------------------------------|--------------------|-----------------|
| **High** | [CVE-2026-151683](#security-fix-for-cve-2026-151683--takeover-of-a-thing-through-a-rejected-create-command)                  | things             | yes             |
| **High** | [CVE-2026-151685](#security-fix-for-cve-2026-151685--stored-cross-site-scripting-in-the-explorer-ui)                         | Explorer UI        | yes             |
| **High** | [CVE-2026-152212](#security-fix-for-cve-2026-152212--search-sorting-and-paging-cursor-disclose-unreadable-field-values)      | things-search      | yes             |
| **High** | [CVE-2026-152786](#security-fix-for-cve-2026-152786--retrieving-a-part-of-a-thing-returns-values-the-requester-may-not-read) | things             | yes             |
| **Low**  | [CVE-2026-152757](#security-fix-for-cve-2026-152757--entity-tags-and-conditional-requests-disclose-unreadable-field-values)  | things             | yes             |

#### Security fix for CVE-2026-151683 — Takeover of a Thing through a rejected "create" command

Advisory [GHSA-hx7x-932h-mq5h](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-hx7x-932h-mq5h) /
CVE [CVE-2026-151683](https://nvd.nist.gov/vuln/detail/CVE-2026-151683)

Severity **high** (CVSS 4.0 score 8.7,
`CVSS:4.0/AV:N/AC:L/AT:N/PR:L/UI:N/VC:H/VI:H/VA:H/SC:N/SI:N/SA:N`).

Since 3.9.0, the things service caches the Policy ID of a Thing to enforce its commands. It took the Policy ID of a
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
* **Outdated Policy after an authorization change** (since 3.9.0): the Policy ID read while enforcing a command which
  changes the Thing's authorization (e.g. `ModifyPolicyId`, `ModifyThing` with a `policyId`) could stay cached,
  so subjects whose access was revoked by switching the Thing to another Policy kept their access until the Thing's
  actor was passivated.

On the 3.9 line, all versions 3.9.0 up to and including 3.9.11 are affected (the Policy deletion exists since 3.2.0, the
cache issues since 3.9.0 and 3.8.7). A `CreateThing` no longer populates the Policy ID cache, Policy IDs read for
authorization-changing commands are no longer cached, and only a Policy created for the failing `CreateThing` itself is
rolled back.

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

* the attribute keys and Feature IDs of the selected Thing were written into the entries of the "Thing Updates"
  filter dropdown (in 3.5.0 – 3.8.x the "Incoming Thing Updates" filter),
* the `status` of an error response was written into the error toast — including the response of a device to a
  message sent from the "Send Message" tabs (since 3.1.0).

A subject that may only write attributes of a Thing — typically the device itself — could store an attribute key
which runs script in the Explorer UI as soon as an operator selects that Thing, and a device could do the same with
the response to a message. The script could read the credentials stored in the Explorer UI, including the DevOps
credentials, and use them against the Ditto API.

On the 3.9 line, the Explorer UI (`eclipse/ditto-ui`) of all versions 3.9.0 up to and including 3.9.11 is affected,
as well as the hosted [Explorer UI](https://eclipse-ditto.github.io/ditto/) until it was updated with this release.
Dropdown entries and toasts are now built with DOM APIs, so that no value is parsed as HTML any more.

If you cannot upgrade immediately, serve the Explorer UI with a Content-Security-Policy which disallows inline
scripts, e.g. `script-src 'self' https://cdnjs.cloudflare.com; object-src 'none'; base-uri 'self'`, or disable the
Explorer UI where it isn't needed (Helm `dittoui.enabled: false`).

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

On the 3.9 line, all versions 3.9.0 up to and including 3.9.11 are affected (since 0.9.0). A sorted search now only
contains Things whose sort field values the requester may read, sorting by `thingId` and `namespace` is not restricted.
The statement in [GHSA-3fx4-8jrp-7pqm](https://github.com/eclipse-ditto/ditto/security/advisories/GHSA-3fx4-8jrp-7pqm)
and in the [3.9.9 release notes](release_notes_399.html) that searching Things is not affected by partial `READ` leaks
was wrong for sorting.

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
* fields named like the identity and metadata fields of a Thing (`thingId`, `_namespace`, `_revision`, `_modified`,
  `_created`) were returned from **any** retrieved part of a Thing to every requester who may read any part of it.

Retrieving the whole Thing correctly hid all these values. This applies to the HTTP API and the Ditto Protocol, for
the twin and the live channel.

On the 3.9 line, all versions 3.9.0 up to and including 3.9.11 are affected (since 0.3.0-M2). A retrieved part of a
Thing is now returned exactly as it is part of the requester's view of the whole Thing; if nothing of a value which is
not a JSON object may be read, the request is answered with the "not accessible" error (`404`) of the resource. The
[policy documentation](basic-policy.html#which-resources-can-be-controlled) describes how permissions apply to arrays.

If you cannot upgrade immediately, review Policies for `READ` revocations or grants on fields of JSON objects inside
arrays and for `READ` grants below values which are not JSON objects, and move fields which must not be readable out
of arrays.

#### Security fix for CVE-2026-152757 — Entity tags and conditional requests disclose unreadable field values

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
low-entropy values such as PINs, states or small numbers could be recovered.

On the 3.9 line, all versions 3.9.0 up to and including 3.9.11 are affected (since 0.8.0). For resources the requester
may not read completely, the things service no longer returns an `ETag`, ignores `If-Match` / `If-None-Match` with
entity tags on reads and rejects them with `412` on writes, independently of the current value, and ignores `if-equal`.

If you cannot upgrade immediately, avoid partial `READ` and `WRITE` without `READ` on sub-resources holding
low-entropy secrets for untrusted subjects, or remove the `ETag` response header and the conditional request headers
for Thing sub-resources at a reverse proxy (this does not cover the Ditto Protocol over WebSocket and connections).

### Changes

This is a complete list of the
[merged pull requests](https://github.com/eclipse-ditto/ditto/pulls?q=is%3Apr+milestone%3A3.9.12).

#### Parse the partial and revoked access paths headers only once

PR [#2694](https://github.com/eclipse-ditto/ditto/pull/2694) caches recently parsed `ditto-partial-access-paths` and
`ditto-revoked-access-paths` headers. They were parsed from JSON for every subscriber of a signal — in connectivity
several times per target — although the header value is the same for all of them and repeats for the signals of
Things with the same Policy. The cache is small and bounded and never blocks. In a production installation with ~1000
outbound signals per second, parsing these headers took 11.7% of the CPU of the connectivity service; streaming
sessions of the gateway benefit as well.

#### Skip unpublished connection log entries and never fail or flood the log when publishing them

PR [#2695](https://github.com/eclipse-ditto/ditto/pull/2695) makes [publishing connection
logs](connectivity-manage-connections.html#publishing-connection-logs-to-fluentd) to fluentd/Fluent Bit cheaper and
failure-safe. Log entries — including the message headers and payload with `logHeadersAndPayload` enabled — were
formatted before their level was checked against the configured `logLevels`, so e.g. with `logLevels` set to `failure`,
every success entry was formatted and discarded (~4% of the CPU of the connectivity service in a production
installation). The level is now checked first. An exception while formatting or emitting an entry no longer fails the
processing of the message it was logged for, and while fluentd/Fluent Bit is unreachable, the failures are logged at
most once every 10 seconds instead of once per entry.


### Bugfixes

#### Fix the filter and template drop downs of the Explorer UI

PR [#2708](https://github.com/eclipse-ditto/ditto/pull/2708) fixes several bugs in the drop downs of the
[Explorer UI](user-interface.html):

* the "Path" entries of the "Thing Updates" and "Incoming Messages" table filters, built from the attribute keys and
  Feature IDs of the selected Thing, were used as unescaped, unanchored regular expressions: `temp.1` also matched
  `temp(1)`, `/attributes/temp` also matched `/attributes/temperature`, and keys like `a(` disabled the filter. They
  now match the literal path and all paths below it,
* the filter was re-applied on every click into the filter drop down, e.g. into its search input, and not only when
  an entry was selected,
* a click into the padding of the Thing definition or connection template drop down deselected the current Thing
  respectively failed with an error.

#### Treat the `fn:split` separator as plain text

PR [#2698](https://github.com/eclipse-ditto/ditto/pull/2698) fixes the
[`fn:split`](basic-placeholders.html#function-library) placeholder function, which interpreted its separator as a
regular expression. Separators which are regular expression meta characters did not work: `fn:split('.')` returned no
elements, `fn:split('|')` split after every character and `fn:split('+')` failed. This affected e.g. JWT auth subject
templates and connection target topic filters using such separators. The separator is now used as plain text, as
documented.


### Helm Chart

The Helm chart was updated to version `4.12.0`, bumping the Ditto `appVersion` to `3.9.12`. The security fixes of
this release need no changes of the chart configuration.


## Migration notes

There are no migration steps required for the Ditto data model or APIs. However, the security fixes change the
behavior for requesters who may read Things only partially, and two bugfixes change existing behavior:

* **Retrieving parts of Things**
  ([CVE-2026-152786](#security-fix-for-cve-2026-152786--retrieving-a-part-of-a-thing-returns-values-the-requester-may-not-read)):
  a requester who may read only parts of a value which is not a JSON object gets the "not accessible" error (`404`)
  instead of the value, or an array containing only the fields of its JSON objects it may read. Fields named
  `thingId`, `_namespace`, `_revision`, `_modified` or `_created` inside parts of a Thing are only returned if the
  requester may read them.
* **Sorted search**
  ([CVE-2026-152212](#security-fix-for-cve-2026-152212--search-sorting-and-paging-cursor-disclose-unreadable-field-values)):
  sorting by a field leaves out the Things on which the requester may not read that field, and Things whose value of
  a sort field is a JSON object.
* **Entity tags and conditional requests**
  ([CVE-2026-152757](#security-fix-for-cve-2026-152757--entity-tags-and-conditional-requests-disclose-unreadable-field-values)):
  for resources the requester may not read completely, responses contain no `ETag`, `If-Match` / `If-None-Match`
  with entity tags are ignored on reads and fail with `412` on writes, and `if-equal` is ignored.
* **Explorer UI toasts**
  ([CVE-2026-151685](#security-fix-for-cve-2026-151685--stored-cross-site-scripting-in-the-explorer-ui)):
  error and info toasts show their texts as plain text; markup is no longer rendered.
* **Explorer UI "Path" filter entries**
  ([PR #2708](https://github.com/eclipse-ditto/ditto/pull/2708)): a typed `_context.path~...` filter and selected
  "Path" entries are no longer combined with OR, but with AND, like any two different filter terms. Several selected
  "Path" entries are still combined with OR.
* **`fn:split` separators**
  ([PR #2698](https://github.com/eclipse-ditto/ditto/pull/2698)): a separator is no longer interpreted as a regular
  expression. Placeholders relying on a regular expression as separator, e.g. `fn:split('[,;]')` to split at commas
  and semicolons, must be adjusted.
