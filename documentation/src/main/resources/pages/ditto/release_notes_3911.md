---
title: Release notes 3.9.11
tags: [release_notes]
published: true
keywords: release notes, announcements, changelog
summary: "Version 3.9.11 of Eclipse Ditto, released on 04.12.2026"
permalink: release_notes_3911.html
---

This is a bugfix release, no new features since [3.9.10](release_notes_3910.html) were added.
It considerably reduces the heap needed for cached policy enforcers, lets SSE sessions subscribed to single Things
skip the signals of all other Things early, enables TLS 1.3 (and with it post-quantum key exchange) for AMQP and
HTTP push connections, and contains a few bugfixes.

## Changelog

Compared to the latest release [3.9.10](release_notes_3910.html), the following changes and bugfixes were added.


### Changes

This is a complete list of the
[merged pull requests](https://github.com/eclipse-ditto/ditto/pulls?q=is%3Apr+milestone%3A3.9.11).

#### Reduce the heap usage of cached policy enforcers

PR [#2676](https://github.com/eclipse-ditto/ditto/pull/2676) and [#2680](https://github.com/eclipse-ditto/ditto/pull/2680)
reduce the heap retained by cached policy enforcers. Policies built from templates and imports repeat a handful of
distinct permission sets and resources in millions of instances, each holding its own copy. Equal permissions,
effected permissions and resources of policies are now shared between all policies, using a small, bounded cache
which never blocks. For the memory-optimized policy evaluator
(`ditto.devops.feature.policy-enforcement-use-throughput-optimized-evaluator-enabled=false`), equal subtrees of the
policy trees are shared between the subjects of a policy and between policies as well.

For an anonymized, realistic policy import graph, the heap retained per cached enforcer drops by 16% for the
throughput-optimized evaluator (Ditto's default) and by 86% (from ~497 KB to ~68 KB) for the memory-optimized
evaluator. Building an enforcer and checking permissions also got faster for both evaluators.

#### Filter SSE sessions by their Thing IDs before the namespace access check

PR [#2671](https://github.com/eclipse-ditto/ditto/pull/2671) makes SSE sessions subscribed to specific Things (e.g.
`/api/2/things?ids=...` or `/api/2/things/<thingId>`) skip the signals of all other Things right away. Before, every
signal the session's subjects may read went through all checks of the streaming session, including the costly
namespace access check, and was only dropped in the SSE route afterwards. In production, SSE sessions discarded
~99.8% of the signals they processed this way. The checks of streaming sessions are now also applied cheapest first,
stopping at the first failing one, which benefits WebSocket sessions, too.

The signals delivered to SSE clients are unchanged. The `sse-received` counter of the
[SSE session summary](httpapi-sse.html#monitoring-sse-sessions) no longer counts the signals of other Things.


### Bugfixes

#### Convert a merge deleting a value to a Thing without that value

PR [#2688](https://github.com/eclipse-ditto/ditto/pull/2688) fixes converting a `ThingMerged` event which deletes a
value by merging `null`, e.g. `PATCH /things/{thingId}/definition` with body `null`, to a Thing. The deleted value was
turned into `{}`, so that building the Thing failed for definitions, and SSE subscribers received the resulting
`400` error as event data — also for Things not matching their RQL `filter`. Other deleted values, e.g. a deleted
attribute, wrongly appeared as `{}` in the Thing evaluated by WebSocket, connection and historical events filters,
so that e.g. `exists(attributes/foo)` matched the deletion of `attributes/foo`. Now only the parent objects of the
deleted value are kept, as was already the case for `null` values nested in a merged object.

#### Enable TLS 1.3 for AMQP and HTTP push connections

PR [#2689](https://github.com/eclipse-ditto/ditto/pull/2689) fixes AMQP 0.9.1, AMQP 1.0 and HTTP push connections
using TLS only ever negotiating TLS 1.2, even if the broker or endpoint supported TLS 1.3. With TLS 1.3 enabled, these
connections also benefit from the hybrid post-quantum key exchange group `X25519MLKEM768`, which the Java 25 runtime
offers by default. Endpoints supporting only TLS 1.2 keep working. MQTT and Kafka connections were not affected.

With TLS 1.3, a client certificate rejected by the server surfaces as error on the first read instead of the first
write, the connection still fails.

#### Reject unclosed sections in `fn:format` with a configuration error

PR [#2681](https://github.com/eclipse-ditto/ditto/pull/2681) fixes creating a connection with an `fn:format` template
containing a section which is never closed, e.g. `{% raw %}{{ header:x | fn:format('{#a}') }}{% endraw %}` in a
header mapping or target address: it failed with `504` (`connectivity:connection.failed`). Such a connection is now
rejected with `400` (`connectivity:connection.configuration.invalid`), like other invalid templates.


### Helm Chart

The Helm chart was updated to version `4.11.0`, bumping the Ditto `appVersion` to `3.9.11`.
The full, itemized list of chart changes lives in the chart's own
[CHANGELOG](https://github.com/eclipse-ditto/ditto/blob/master/deployment/helm/ditto/CHANGELOG.md).
