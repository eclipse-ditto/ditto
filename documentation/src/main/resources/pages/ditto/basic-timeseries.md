---
title: Timeseries
keywords: timeseries, history, aggregation, downsampling, wot, retention, READ_TS
tags: [timeseries, wot, model]
permalink: basic-timeseries.html
---

A `Thing` holds only the *current* state of its properties. Ditto's timeseries feature additionally records the **history** of selected feature properties and provides an API to query it — raw, downsampled, or aggregated across many things.

{% include callout.html content="**TL;DR**: Recording is opt-in per property via a `ditto:timeseries` annotation in the thing's WoT Thing Model. Reading requires the `READ_TS` permission and is evaluated against *current* policy state on every request." type="primary" %}

## Overview

| API | Access method | Shape |
|---|---|---|
| [HTTP](#reading-one-thing) | `GET /api/2/timeseries/things/...` | request-response |
| [Ditto protocol](protocol-specification-topic.html#timeseries-criterion) | [WebSocket](httpapi-protocol-bindings-websocket.html) and [connections](basic-connections.html) | request-response |

Two read shapes exist:

- **single-thing** — the recorded history of one thing's properties;
- **cross-thing** — an aggregation across every authorized thing of one namespace, optionally grouped.

## Recording data points

### Opting a property in

Nothing is recorded until a property's WoT Thing Model says so. Add a `ditto:timeseries` annotation to the property's schema:

```json
{
  "@context": [
    "https://www.w3.org/2022/wot/td/v1.1",
    { "ditto": "https://ditto.eclipseprojects.io/wot/ditto-extension#" }
  ],
  "@type": "tm:ThingModel",
  "properties": {
    "flowTemperature": {
      "type": "number",
      "unit": "om2:degreeCelsius",
      "ditto:timeseries": {
        "ingest": "ALL"
      }
    }
  }
}
```

`ingest` is `ALL` to record every change, or `NONE` (equivalently, omitting the annotation) to record nothing. The annotation may sit on a nested scalar, so a single value can be opted in without dragging in its siblings.

Recording is **forward-only**: annotating a property records values from that point on. Existing history is never backfilled, and removing the annotation stops recording without deleting what was already stored.

{% include note.html content="A thing with no annotated property produces no data points and no additional load — the write path costs nothing when the feature is unused." %}

### Tags

A data point can carry **tags** — labels frozen onto the point at the moment it is recorded. Tag values may be constants or WoT placeholders resolved against the thing:

{%raw%}
```json
"ditto:timeseries": {
  "ingest": "ALL",
  "tags": {
    "attributes/building": "{{ thing-json:attributes/building }}"
  }
}
```

A tag declared as exactly one `{{ thing-json:<path> }}` keeps the JSON type of that field, so a number stays a number and `ge(attributes/floor,2)` compares numerically; constants and other expressions are strings.
{%endraw%}

Tag keys are full thing paths, which is what makes them checkable as [policy](basic-policy.html) resources. A tag whose placeholder resolves to no value on a given thing is simply omitted from that point rather than stored empty, so one shared model can declare tags that only some things carry.

Because tags are frozen at ingest, they describe **the state of the world when the measurement was taken**. For a thing moved from building A to building B, points recorded while it was in A keep `building=A` forever. This is deliberate, and it differs from selecting things by their current attributes.

### Measurement time

A data point carries the time of the event that changed the property. A device that reports its measurement time alongside the value, for example after a delayed or batched uplink, can declare that property as `time`:

```json
"status": {
  "type": "object",
  "properties": {
    "temperature": {
      "type": "number",
      "ditto:timeseries": {
        "ingest": "ALL",
        "time": "../updatedAt"
      }
    },
    "updatedAt": { "type": "string", "format": "date-time" }
  }
}
```

{%raw%}
`time` names a field below `attributes` or `features/<id>/properties` in one of two forms:

- **Relative to the annotated property**, starting with `../`: each `../` goes up one level, like in a file system. For `temperature` above, `../updatedAt` is its sibling `status/updatedAt`, and `../../meta/measuredAt` would be `meta/measuredAt` in the same feature.
- **From the Thing root**, like the paths of [tags](#tags). A segment `{{ feature:id }}` stands for the feature holding the value: `features/{{ feature:id }}/properties/status/updatedAt` names the same field as `../updatedAt` above.
{%endraw%}

Both forms keep a ThingModel working under whatever name a Thing mounts it as a feature. Several values may share one time:

```json
"status": {
  "type": "object",
  "properties": {
    "measuredAt": { "type": "string", "format": "date-time" },
    "channel1": { "type": "integer", "ditto:timeseries": { "ingest": "ALL", "time": "../measuredAt" } },
    "channel2": { "type": "integer", "ditto:timeseries": { "ingest": "ALL", "time": "../measuredAt" } }
  }
}
```

A `time` in another form, or one leading to no field below `attributes` or `features/<id>/properties`, makes the annotation invalid, so its property is not ingested and `timeseries_ingest_dropped` is incremented. The field holds a date-time with seconds and a `Z` or `±HH:MM` offset, such as `2026-01-01T10:00:00+01:00`; dates without a time and epoch numbers are not read.

The value and its time must be written by the same event, e.g. one merge of the object holding both. A time in `attributes` is written together with a feature value only by a merge or replace of the whole Thing; with a merge into the feature, the point takes the event time. For a Thing holding `{"temperature": 21.5, "updatedAt": "2026-11-22T08:00:00Z"}` under `status`, an event at 09:00 merging into `status`:

| Event writes | Data point | `reason` |
|---|---|---|
| `{"temperature": 22.0, "updatedAt": "2026-11-22T08:55:00Z"}` | 22.0 at 08:55 | |
| `{"temperature": 22.0}` | 22.0 at 09:00 | `unchanged` |
| `{"temperature": 22.0, "updatedAt": null}` | 22.0 at 09:00 | `missing` |
| `{"temperature": 22.0, "updatedAt": "2026-11-22"}` | 22.0 at 09:00 | `invalid` |
| `{"temperature": 22.0, "updatedAt": "2026-11-22T10:00:00Z"}` | 22.0 at 09:00 | `future` |
| `{"temperature": 22.0, "updatedAt": "1970-01-01T00:00:00Z"}` | 22.0 at 09:00 | `past` |
| `{"temperature": 21.5, "updatedAt": "2026-11-22T08:00:00Z"}` | none: re-sent | |
| `{"temperature": 21.4, "updatedAt": "2026-11-22T08:00:00Z"}` | 21.4 at 08:00: a correction | |

- A value updated without its time takes the event time, so it never carries the time of an earlier measurement.
- A time after the event is taken as a device clock running ahead.
- A time further back than the things service's `ditto.things.timeseries.max-measurement-age` (`35d` by default, environment variable `THINGS_TIMESERIES_MAX_MEASUREMENT_AGE`) before the event is taken as a reset device clock.
- An unchanged value with an unchanged time, from a device re-sending its last reading or a Thing replaced as a whole, records nothing.

Every point taking the event time instead of its declared time increments the `timeseries_ingest_time_fallback` metric, tagged with the `reason`; every skipped re-sent point increments `timeseries_ingest_resent`.

Declare the annotation on the value itself, not on the object holding the value and its time: an annotation applies to every value below it, so the time would be recorded as a series of its own.

### Delivery

The things service hands each batch of data points to the timeseries service and retries a batch that is not acknowledged, for example while the storage backend restarts. With the defaults a batch is retried for about two minutes, which outlasts a restart of the storage. Delivery is at-least-once: a retry can occasionally record a point twice. A batch the storage backend rejects as invalid, such as a non-finite number, is not retried; it increments `timeseries_ingest_rejected`.

The retry is configured under `ditto.things.timeseries.ingest-retry` of the things service:

| Setting | Default | Environment variable | Meaning |
|---|---|---|---|
| `max-attempts` | `10` | `THINGS_TIMESERIES_INGEST_RETRY_MAX_ATTEMPTS` | Attempts per batch, including the first. |
| `backoff` | `500ms` | `THINGS_TIMESERIES_INGEST_RETRY_BACKOFF` | Delay before the second attempt, doubled for every further one (each varied by ±20%). |
| `max-backoff` | `30s` | `THINGS_TIMESERIES_INGEST_RETRY_MAX_BACKOFF` | Upper bound of a single delay, at most `1h`. |
| `max-pending-retries` | `20000` | `THINGS_TIMESERIES_INGEST_RETRY_MAX_PENDING_RETRIES` | Batches allowed to wait for a retry at once per things instance. |

`timeseries_ingest_pending_retries` shows how many batches wait for a retry. A batch dropped after its last attempt, or because `max-pending-retries` batches already wait, increments `timeseries_ingest_dropped`, tagged with the `reason` `retries_exhausted` or `retry_cap`. Raise `max-pending-retries` when the things service ingests more batches per second than it can hold for a restart of the storage; each waiting batch holds a few kilobytes of heap.

When the timeseries service restarts or scales down, or a Thing's entity is passivated, the entity waits for its writes in progress before it stops, for at most `ditto.timeseries.shutdown-timeout` (default `12s`, environment variable `TIMESERIES_SHUTDOWN_TIMEOUT`). A write still running after that, or one that takes longer than the things service waits for its acknowledgement (5 seconds), is retried by the things service and may be recorded twice.

### Writing data points directly

Data points that never reached the twin, such as a late meter readout older than the one the twin already holds, are written with the `ModifyTimeseriesData` command, over HTTP:

```
POST /api/2/timeseries/things/{thingId}
```

or through the Ditto Protocol (WebSocket and connections) on the topic `{namespace}/{thingName}/things/twin/timeseries/modify`, with path `/` and the same body as `value`. See [the timeseries criterion](protocol-specification-topic.html#timeseries-criterion).

The body mirrors the response of a read: one entry per path, each with its points in `data`.

```json
[
  {
    "path": "/features/readout/properties/actual",
    "unit": "m3",
    "tags": { "attributes/location": "room-1" },
    "data": [
      { "t": "2026-10-31T23:59:59Z", "v": 12.5 },
      { "t": "2026-11-30T23:59:59Z", "v": 14.0 }
    ]
  }
]
```

* `t` is an ISO-8601 instant between 1970-01-01 and one minute in the future, and not older than the [retention](#retention) of the thing's namespace; `v` is a number, string or boolean.
* `unit` (a string), `tags` (an object of strings, numbers and booleans) and `revision` (a non-negative integer, default `0`) are optional and apply to every point of their entry. A tag key is the Thing path of the field it records, such as `attributes/building`; a leading `/` is dropped. Tags are stored as given; WoT tag placeholders are not resolved.
* At most 1 000 points per request, a path may not repeat a timestamp within one request, and the command must fit into the cluster's remote message frame (`REMOTE_MAX_FRAMESIZE`, 256 KiB by default, less a tenth for headers). An invalid or too large request is rejected with `400` and the error `timeseries:data.invalid`.
* The caller needs `WRITE` on every path and on the field of every tag key. One field without it rejects the whole request and nothing is written: with `403` (`things:thing.notmodifiable`), or with `404` (`things:thing.notfound`) when the caller has no read or write access to any part of the thing, as for other thing commands.
* A successful write returns `204`. The property does not need to be opted in.

A write adds points; it does not replace a point already recorded for the same path and time. Both are kept and both are read, so a value cannot be corrected through this endpoint. The points of one request are not stored atomically: when a request fails with a `5xx`, some of its points may already be stored, and resending it stores those a second time. A point older than the [retention](#retention) of its namespace is rejected, because the backend would remove it right after writing it; to load older history, first raise the retention of that namespace with a per-namespace override (`retention-overrides`, in Helm `timeseries.config.adapter.mongodb.retentionOverrides`).

## Reading one thing

```
GET /api/2/timeseries/things/{thingId}/features/{featureId}/properties/{propertyPath}
GET /api/2/timeseries/things/{thingId}?paths=<p1>,<p2>,...
```

| Parameter | Meaning |
|---|---|
| `from`, `to` | ISO-8601 instants or relative expressions (`now-1h`, `now`). Both are anchored to a single `now`, so `from=now-1h&to=now` spans exactly one hour. |
| `step` | Bucket width (`30s`, `5m`, `1h`, `1d`, `1w`, or ISO-8601). Omit for a raw read. |
| `agg` | The aggregation to apply per bucket or per window. |
| `percentile` | Companion to `agg=percentile`. |
| `fill` | `linear` interpolates empty interior buckets; `previous` carries the last value forward. |
| `tz` | Zone the bucket grid aligns to (DST-aware). |
| `limit`, `cursor`, `order` | Keyset pagination and sort direction on raw reads. |
| `tagFilter` | Comma-separated `key:value` tag predicates. A value is read like an RQL literal: `floor:2` matches the number 2 and the string "2", `floor:"2"` only the string. Any other value, such as `null` or `1.10`, is matched as text. |
| `timeFormat` | `ms` emits epoch millis instead of ISO-8601. |

At most **100 paths** per request.

### Aggregations

| Kind | Values | Available cross-thing? |
|---|---|---|
| Per-bucket | `avg` `min` `max` `sum` `count` `first` `last` `stddev` | yes |
| Window | `derivative` `rate` `integral` `percentile` | no |

Window functions need the full ordered series of one thing, so they are single-thing only. `stddev` is the *sample* standard deviation, which is undefined for a bucket holding a single point.

### Pagination

Raw reads page with a **keyset cursor**, not an offset: timeseries data is append-heavy, and an offset would skip or repeat rows as new points land mid-pagination. Pass `limit`, then feed `result.nextCursor` back as `cursor` until `hasMore` is false.

## Aggregating across things

```
GET /api/2/timeseries/things?namespaces=<one-namespace>&paths=...&from=...&to=...&step=...&agg=...
```

Returns one series per `(group, path)` — for example "average `flowTemperature` per building, hourly, over the last day".

Unlike the single-thing endpoints, **`step` and `agg` are required**. A raw cross-thing read would stream every point of every thing, so the response size must follow the time range rather than the tenant's thing count.

Exactly one namespace per request: storage is one collection per namespace, so spanning several would require a multi-collection merge.

### Grouping

`groupBy` takes a comma-separated list of dimensions:

- `thingId` — one series per thing;
- `path` — one series per requested path (implicit, since results are always per path; declaring it only adds the path to the emitted group);
- a **tag path** such as `attributes/building` — one series per distinct value of that ingest-time tag.

Grouping by a tag requires `READ` on the referenced field, because the distinct values are themselves disclosure. Anything that is not `thingId` or `path` is read as a tag path, so a mistyped dimension yields a single group with a `null` value rather than an error.

### Filtering

The optional `filter` is an [RQL](basic-rql.html) predicate over ingest-time tags — the same query language as [search](basic-search.html), so there is one filter syntax to learn:

```
filter=and(eq(attributes/building,'A'),ge(attributes/floor,2))
```

Field references are tag keys. Values are compared with their RQL type, so `eq(attributes/floor,2)` does not match a tag stored as the string "2" (unlike `tagFilter`). Only tags are addressable: a filter cannot reach a point's thing ID, path or value, so it cannot be used to sidestep authorization. Like `groupBy`, filtering on a field requires `READ` on it.

### Response shape

Cross-thing responses are an object rather than a bare array, so they can carry an authorization summary:

```json
{
  "results": [
    { "group": { "attributes/building": "A" }, "path": "...", "result": { ... }, "data": [ { "t": "...", "v": 23.9 } ] }
  ],
  "authorization": {
    "contributingThings": 4,
    "excludedThings": 1,
    "partial": true,
    "withheldByPath": { "/features/env/properties/flowTemperature": 1 }
  }
}
```

`partial: true` means the aggregate was computed over a subset. An average taken over the things you may read is indistinguishable, from the numbers alone, from one taken over all of them — so Ditto states it rather than leaving you to infer it.

## Authorization

Reading history requires the **`READ_TS`** permission, granted per resource path like any other [policy](basic-policy.html) permission. Recording from the twin is *not* gated by it (a [direct write](#writing-data-points-directly) needs `WRITE`): the permission governs reads, which is what makes a revocation retroactive — the data continues to exist, it simply stops being readable.

Access is a statement about *now*, while data points are historical. Any snapshot of grants taken at ingest time would be wrong in one direction or the other, so **nothing about authorization is stored alongside the data**. Every request is decided against current policy state: a subject granted access today sees history recorded before the grant, and a revoked subject immediately loses history it could previously read.

Set `ditto.timeseries.simplified-read-permission=true` to let a plain `READ` grant unlock timeseries reads instead, for deployments that prefer "if you can read the current value, you can read its history".

### Cross-thing checks

A cross-thing aggregation enumerates, so it is gated more tightly than a single-thing read:

1. **`READ` on every field used in `filter` or `groupBy`** — slicing a series by a field discloses that field.
2. **A namespace-wide `READ_TS` grant**, expressible only through a namespace root policy (`ditto.namespace-policies`). Without one, the request is refused outright — this is the most common cause of an unexpected `403`. Grants scattered across individual thing policies are not sufficient.
3. **Per-thing verification.** Passing the gate does not prove every thing grants: root-policy entries merge *additively*, so a thing's own policy can still revoke, and a revoke wins. Every contributing thing is verified against live policy, and any that are withheld are reported in the `authorization` block.

## Storage backend

By default, data points are stored in MongoDB Time Series collections. Another backend plugs in as an [extension](installation-extending.html): a class implementing `org.eclipse.ditto.timeseries.api.TimeseriesAdapter` with a public `(ActorSystem, Config)` constructor, configured in the timeseries service as `ditto.extensions.timeseries-adapter` and added as a JAR to `/opt/ditto/extensions`.

### Apache IoTDB

Ditto builds an adapter for [Apache IoTDB](https://iotdb.apache.org/) 2.x as the `ditto-timeseries-iotdb` JAR with the `extension` classifier; it is not part of the timeseries service image. To use it, put the JAR into `/opt/ditto/extensions` and add to `/opt/ditto/timeseries-extension.conf`:

```hocon
include required(classpath("ditto-timeseries-iotdb.conf"))
```

The connection is configured with `TIMESERIES_IOTDB_HOST`, `TIMESERIES_IOTDB_PORT`, `TIMESERIES_IOTDB_USERNAME`, `TIMESERIES_IOTDB_PASSWORD` and `TIMESERIES_IOTDB_DATABASE`, the other settings under `ditto.timeseries.adapter.iotdb`. The IoTDB adapter answers `fill`, `tz`, `integral` and `percentile` with a `400`.

## Retention

Data points expire after a configurable retention period, `90d` by default, with per-namespace overrides. Changing the configured value is applied to an existing namespace the next time that namespace is written to.

{% include note.html content="Deleting a thing does not delete its recorded history. Orphaned points survive until retention expires them, and because no policy governs them any more they are unreadable — they are counted as excluded on cross-thing queries covering that period." %}

## Limits

| Limit | Default | Configuration |
|---|---|---|
| Paths per request | 100 | — |
| Points per write request | 1 000 | — |
| Distinct groups per cross-thing query | 1 000 (ceiling 10 000) | `maxGroups` request parameter |
| Things authorized per cross-thing request | 1 000 | `ditto.timeseries.max-verified-things` |
| Points scanned per path | 1 000 000 | `ditto.timeseries.adapter.mongodb.max-query-result-size` |
| Retention | 90 days | `ditto.timeseries.adapter.mongodb.retention` |

Exceeding the group or thing ceilings **fails the request** rather than silently returning a truncated answer, for the same reason `partial` exists: a truncated aggregate looks exactly like a complete one.
