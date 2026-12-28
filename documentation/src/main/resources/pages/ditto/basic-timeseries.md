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

`ingest` is `ALL` to record every change, `NONE` (equivalently, omitting the annotation) to record nothing, or an interval to record at most one value per interval. The annotation may sit on a nested scalar, so a single value can be opted in without dragging in its siblings.

An interval is a positive whole number followed by `s`, `m`, `h` or `d`, such as `"ingest": "6h"`. Time is cut into windows of that length, the same windows as the buckets of a read with that `step` in UTC, so `6h` gives the windows 00:00–06:00, 06:00–12:00, 12:00–18:00 and 18:00–24:00 UTC. Of the values whose time falls into one window, only the first to arrive is recorded (within one update, the earliest): with a device sending every 20 minutes, the values of 00:30 and 06:10 are recorded, those in between are not. An interval suits slowly changing values such as a battery voltage, which may also be kept longer than its namespace with [`retention`](#retention-per-property). Every value not recorded increments `timeseries_ingest_sampled_out`.

While the thing is active, the timeseries service remembers the windows it recorded per property. A value of a window it does not know, for example after the thing was idle or the service restarted, reads the storage to learn whether that window already holds a value. The windows of all properties of an update are looked up together, with one read on MongoDB per 256 windows; as a thing goes idle after 5 minutes, a device reporting less often costs one such read per update, for up to 256 unknown windows. When that read fails or takes longer than 4 seconds, the value is recorded and `timeseries_ingest_window_lookup_failures` is incremented, so a window can occasionally hold two values. A write that reports a failure makes its windows unknown again, so the retry looks them up. Values [written directly](#writing-data-points-directly) are not sampled; they make the windows they fall into unknown, and windows up to a minute ahead are never assumed empty, so the next twin value of such a window looks up the storage and is not recorded when the direct write holds the window. A direct write and a twin value for the same window that are processed at the same time can still both be recorded.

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

Tag keys must be valid, non-empty thing paths. Ditto checks `READ` on each key's [policy](basic-policy.html) resource. A placeholder may read only the field named by its tag key. For example, Ditto skips {%raw%}`"attributes/building": "{{ thing-json:attributes/owner }}"`{%endraw%} before reading the owner field. Constants can use any valid tag key.

A quoted function argument such as `fn:default('thing-json:attributes/building')` supplies literal text. The unquoted form `fn:default(thing-json:attributes/building)` uses unsupported argument syntax, so Ditto skips that tag. Ditto also omits a tag if its expression resolves to no value. In each case, the measurement and its other valid tags are still recorded.

Ditto increments `timeseries_ingest_tags_skipped` for invalid keys and attempts to read a different field. It logs a warning for an invalid key once per model version.

Tags capture the thing's state **at ingestion time**. Moving a thing from building A to building B leaves earlier tags unchanged. A late measurement ingested after the move can carry building B even if it was taken in building A.

### Measurement time

A data point carries the time of the event that changed the property: the timestamp the things service gives every change, which is also the Thing's `_modified`. A device that reports its measurement time alongside the value, for example after a delayed or batched uplink, can declare that property as `time`:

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
`time` names a property of the same feature in one of two forms:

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

A `time` in another form, or one leading out of the properties of the feature, such as to `attributes` or another feature, makes the annotation invalid, so its property is not ingested and `timeseries_ingest_dropped` is incremented with the `reason` `invalid_annotation`. The field holds a date-time with seconds and a `Z` or `±HH:MM` offset, such as `2026-01-01T10:00:00+01:00`; dates without a time and epoch numbers are not read.

The value and its time must be written by the same event, e.g. one merge of the object holding both. For a Thing holding `{"temperature": 21.5, "updatedAt": "2026-11-22T08:00:00Z"}` under `status`, an event at 09:00 merging into `status`:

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

Every point taking the event time instead of its declared time increments the `timeseries_ingest_time_fallback` metric, tagged with the `reason`; every skipped re-sent point increments `timeseries_ingest_resent`. An `invalid`, `future` or `past` time is also logged as a warning with the Thing, the property, the received time and the reason, at most once per Thing, property and reason within 10 minutes.

Whenever no `time` is declared, or the declared one cannot be used, the point takes the event time. Every Thing change the things service persists has a timestamp; an event without one would take the time it is processed.

The declared time becomes the `t` of the data points, so everyone who may read the series learns it, even without `READ` on the `time` field itself.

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

`timeseries_ingest_pending_retries` shows how many batches wait for a retry. Drops are counted in `timeseries_ingest_dropped`, tagged with their `reason`:

| `reason` | Counted | Meaning |
|---|---|---|
| `retries_exhausted` | per batch | The last attempt failed. |
| `retry_cap` | per batch | `max-pending-retries` batches already wait. |
| `shutdown` | per batch | The things service stopped while the batch waited for a retry. |
| `build_failed` | per batch | The data points of an event could not be built. |
| `invalid_annotation` | per property and model version | The annotation is invalid, so the property is not ingested. |

Waiting batches are held in memory only, so restarting the things service while the storage is down loses them. The number lost is also logged as a warning, because the instance may be gone before its metrics are collected again. It is approximate: a batch being sent at that moment may be missed, or counted although it is stored.

An event whose ThingModel cannot be loaded records nothing and is not counted, because without the model it is unknown whether the Thing opted in.

Raise `max-pending-retries` when the things service ingests more batches per second than it can hold for a restart of the storage; each waiting batch holds a few kilobytes of heap.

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
| `tagFilter` | Comma-separated `key:value` tag predicates, keyed by thing path. A value is read like an RQL literal: `attributes/floor:2` matches the number 2 and the string "2", `attributes/floor:"2"` only the string. Any other value, such as `null` or `1.10`, is matched as text. Each key needs `READ` on its thing path, otherwise the read fails with 404. |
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

A single-thing read returns in `meta.tags` only the tags whose field the caller may `READ`; a tag records the value its field had at ingest.

### Cross-thing checks

A cross-thing aggregation enumerates, so it is gated more tightly than a single-thing read:

1. **`READ` on every field used in `filter` or `groupBy`** — slicing a series by a field discloses that field.
2. **A namespace-wide `READ_TS` grant**, expressible only through a namespace root policy (`ditto.namespace-policies`). Without one, the request is refused outright — this is the most common cause of an unexpected `403`. Grants scattered across individual thing policies are not sufficient.
3. **Per-thing verification.** Passing the gate does not prove every thing grants: root-policy entries merge *additively*, so a thing's own policy can still revoke, and a revoke wins. Every contributing thing is verified against live policy, and any that are withheld are reported in the `authorization` block.

## Storage backend

By default, data points are stored in MongoDB Time Series collections. Another backend plugs in as an [extension](installation-extending.html): a class implementing `org.eclipse.ditto.timeseries.api.TimeseriesAdapter` with a public `(ActorSystem, Config)` constructor, configured in the timeseries service as `ditto.extensions.timeseries-adapter` and added as a JAR to `/opt/ditto/extensions`.

| Backend | Shipped as | Section |
|---|---|---|
| MongoDB Time Series | built in, the default | [MongoDB](#mongodb) |
| Apache IoTDB 2.x | extension JAR | [Apache IoTDB](#apache-iotdb) |

Each backend has its own section below, with the same parts: how to enable it, its settings, how it stores and expires [per-property retention](#retention-per-property), and what it does not support. Configure only the section of the backend you run; the settings of the others are ignored. An adapter added later gets a section of the same shape.

### MongoDB

#### Enabling MongoDB

Nothing to do: the timeseries service uses it unless `ditto.extensions.timeseries-adapter` names another adapter. The connection comes from the service's MongoDB configuration (in Helm `dbconfig.timeseries`).

#### MongoDB settings

Under `ditto.timeseries.adapter.mongodb`:

| Setting | Environment variable | Helm value (`timeseries.config.adapter.mongodb.`) | Default | Meaning |
|---|---|---|---|---|
| `retention` | `TIMESERIES_MONGODB_RETENTION` | `retention` | `90d` | Retention of every namespace without an override; `unlimited` keeps points forever |
| `retention-overrides` | — | `retentionOverrides` | none | Retention per namespace, e.g. `"com.acme.hifreq" = 7d` |
| `collection-prefix` | `TIMESERIES_MONGODB_COLLECTION_PREFIX` | `collectionPrefix` | `ts_` | Prefix of the collection of each namespace |
| `granularity` | `TIMESERIES_MONGODB_GRANULARITY` | `granularity` | `seconds` | Bucket granularity of new collections |
| `max-query-result-size` | `TIMESERIES_MONGODB_MAX_QUERY_RESULT_SIZE` | `maxQueryResultSize` | `1000000` | Points scanned per path and request |
| `query-timeout` | `TIMESERIES_MONGODB_QUERY_TIMEOUT` | `queryTimeout` | `60s` | Time budget per query |

#### MongoDB indexes

The MongoDB adapter creates an index on thing, property and time (`ditto_series`) in each collection, with the first write to it after the service starts. On a collection that already holds many points the index is built in the background; until it is ready, reads of one thing look at the points of all things of that namespace in the requested time range.

#### MongoDB retention per property

With tiers, the MongoDB adapter labels every point with its retention (`meta.ret`), keeps each collection as long as `max-property-retention` (or the namespace retention, if longer; not at all if the namespace is unlimited) and expires every shorter label through a partial TTL index. These indexes are built in the background, for every tier and the namespace retention, when a collection is first used after a start, without delaying writes; until one exists, its points are kept as long as the collection, and a TTL index also expires the points recorded before it. If a build fails, a write after a minute retries it and the adapter's health reads `DEGRADED` until a retry succeeds; a namespace that receives no more writes stays `DEGRADED` until the next write or restart. Partial TTL indexes on time series collections need MongoDB 7.0 or newer: with tiers configured, the service stops at startup on an older server. Like the collection's own expiry, a TTL index removes points per bucket, so a point may outlive its retention by up to the bucket span of the collection's granularity.

When tiers are first configured, the first write to an existing namespace starts, in the background, to label the points recorded before with the namespace retention and to create the index for that label and for every stored label the new expiry would keep longer; only then is the collection's expiry changed, so those points keep expiring as before. The same happens when raising `max-property-retention` raises the expiry: points labelled with the old maximum get their own index first. A step that fails leaves the expiry unchanged and is retried by a later write, after a minute at first and twice as long after each failure in a row, up to an hour; until it succeeds, the adapter's health reads `DEGRADED`. Labelling reads the whole collection once, and a retry after successful labelling only changes the expiry; a collection whose expiry already matches is not read again. Until the expiry is raised, points are removed at the old expiry: in a namespace whose retention is shorter than the things service's `max-measurement-age` (35 days by default), a point whose measurement time is already older than that retention can be removed right after it is recorded. Before configuring tiers or raising `max-property-retention`, raise such namespace retentions to at least `max-measurement-age`, or lower `max-measurement-age` until the migration has finished. Configure the same tiers on every timeseries node: points written without a label by nodes still running without tiers during a rolling update are kept as long as the collection.

Changing a namespace's retention while tiers are configured affects the points recorded afterwards, as long as the collection's expiry does not change. These changes do shorten recorded points: lowering `max-property-retention`, lowering a namespace retention that is longer than `max-property-retention`, removing the tiers, or going back to a version without them. Each lowers the collection's expiry, which then applies to every point not expired earlier by a TTL index of its label. Removing the tiers leaves the TTL indexes of shorter labels in place, so points labelled with them keep expiring by them.

### Apache IoTDB

#### Enabling IoTDB

Ditto builds an adapter for [Apache IoTDB](https://iotdb.apache.org/) 2.x as the `ditto-timeseries-iotdb` JAR with the `extension` classifier; it is not part of the timeseries service image. It is tested with IoTDB 2.0.11 and 2.0.12 and uses the table model. To use it:

1. Put the JAR into `/opt/ditto/extensions` of the timeseries image. The Helm chart cannot add files there: build an image on top of `eclipse/ditto-timeseries` that copies the JAR in, or mount it with `timeseries.extraVolumes` and `timeseries.extraVolumeMounts`.
2. Switch the service to it with this line in a `timeseries-extension.conf`:

   ```hocon
   include required(classpath("ditto-timeseries-iotdb.conf"))
   ```

   The service reads `timeseries-extension.conf` both from its classpath and from `/opt/ditto/timeseries-extension.conf`. The Helm chart generates the latter, so with Helm put the line into a `timeseries-extension.conf` at the root of a second JAR in `/opt/ditto/extensions` instead, for example `jar cf ditto-timeseries-iotdb-enable.jar timeseries-extension.conf`.
3. Set the connection and the other settings below as environment variables, with Helm in `timeseries.extraEnv`:

   ```yaml
   timeseries:
     extraEnv:
       - name: TIMESERIES_IOTDB_HOST
         value: "iotdb.example.svc"
       - name: TIMESERIES_IOTDB_PASSWORD
         valueFrom:
           secretKeyRef: { name: iotdb, key: password }
       - name: TIMESERIES_IOTDB_RETENTION
         value: "90d"
   ```

The chart has no values of its own for IoTDB: settings under `timeseries.config.adapter.mongodb` do not apply to it.

#### IoTDB settings

Under `ditto.timeseries.adapter.iotdb`:

| Setting | Environment variable | Default | Meaning |
|---|---|---|---|
| `host` | `TIMESERIES_IOTDB_HOST` | `localhost` | IoTDB host |
| `port` | `TIMESERIES_IOTDB_PORT` | `6667` | IoTDB RPC port |
| `username` | `TIMESERIES_IOTDB_USERNAME` | `root` | IoTDB user |
| `password` | `TIMESERIES_IOTDB_PASSWORD` | `root` | Password of that user |
| `database` | `TIMESERIES_IOTDB_DATABASE` | `ditto_ts` | Database, created on start if absent; lowercase letters, digits and `_`, starting with a letter |
| `table-prefix` | — | `ts_` | Prefix of the table of each namespace. With an empty prefix every table of the database counts as Ditto's, so use a database of its own |
| `retention` | `TIMESERIES_IOTDB_RETENTION` | `90d` | Retention of every namespace without an override, applied as the table TTL; `unlimited` keeps points forever |
| `retention-overrides` | — | none | Retention per namespace, e.g. `"com.acme.hifreq" = 7d`; `unlimited` is not allowed here |
| `retention-sweep-interval` | `TIMESERIES_IOTDB_RETENTION_SWEEP_INTERVAL` | `7d` | How often points of a retention shorter than their table's TTL are deleted, see below; at least `1m` |
| `max-sessions` | `TIMESERIES_IOTDB_MAX_SESSIONS` | `16` | Size of the session pool |
| `max-query-result-size` | `TIMESERIES_IOTDB_MAX_QUERY_RESULT_SIZE` | `1000000` | Points read into memory per path; exceeding it on an aggregation is a `400` |
| `query-timeout` | `TIMESERIES_IOTDB_QUERY_TIMEOUT` | `60s` | Time budget per statement |

A setting without an environment variable is set in a `timeseries-extension.conf`, with Helm in the same JAR as the `include` above. An invalid value is rejected when the service starts, not on first use.

#### IoTDB retention per property

IoTDB expires points per table, and each namespace is one table, so the adapter keeps per-property retention itself.

Tiers are configured as for every backend, under `ditto.timeseries` (in Helm `timeseries.config.retentionTiers` and `timeseries.config.maxPropertyRetention`), see [Retention per property](#retention-per-property). **Before configuring them**, know that:

* Points recorded before carry no retention label and cannot be deleted by label: they are kept for the table's new TTL, `max-property-retention` (`3650d` by default) or their namespace retention if that is longer. When it adds the label column to a table that holds such points, the adapter logs a warning.
* IoTDB applies a table's TTL to the points already in it. Lowering `max-property-retention`, lowering a namespace retention that is longer than `max-property-retention`, or removing the tiers later shortens every point labelled longer than the new TTL to that TTL.
* Every timeseries node needs the same tiers and `retention-sweep-interval`. During a rolling update, points written by nodes still running without tiers carry no label.

**How points are kept:**

* Each point is labelled with its retention in the `ret` TAG column of its table, `unlimited` if it has none.
* The table's TTL is `max-property-retention`, or the namespace retention if that is longer, or none if the namespace is unlimited. IoTDB itself removes points older than that.
* The table and its TTL are reconciled with the first write to a namespace after a start.
* Writing a point again with the same time and revision keeps its stored label and overwrites it. A point written again with another revision and a different retention is stored next to the earlier one, and both are read.

**How shorter retentions are deleted:**

* One instance of the timeseries service in the cluster deletes, in every table, the points of each label shorter than the table's TTL once they are older than that label.
* It runs within a minute of becoming that instance, then every `retention-sweep-interval` (`7d` by default). A point may outlive its retention by up to that interval.
* A table that failed is tried again after a minute, then after twice as long after each further failure, up to `retention-sweep-interval`; only the tables that failed are repeated.
* During a rolling update to a version with this cleanup, it starts once the oldest remaining node runs that version.
* It deletes by the labels configured now and by those stored in each table, so a point labelled with a retention that is no longer configured still expires by it, as long as that is shorter than the table's TTL. It keeps running when tiers are removed.
* IoTDB marks deleted points and frees their disk space later, in its background compaction; until then, reads skip the marks. A shorter interval deletes more promptly but leaves more marks, so lengthen it if a run shows up in IoTDB's load.

#### IoTDB limitations

The IoTDB adapter answers `tz`, `integral` and `percentile` with a `400`.

## Retention

Data points expire after a configurable retention period, `90d` by default, with per-namespace overrides, both set in the settings of the [storage backend](#storage-backend). Changing the configured value is applied to an existing namespace the next time that namespace is written to.

### Retention per property

A property can be kept longer or shorter than its namespace with `retention` in its annotation, written like an ingest interval:

```json
"voltage": {
  "type": "number",
  "ditto:timeseries": { "ingest": "6h", "retention": "3650d" }
}
```

It takes effect only when the operator configures retention tiers, in the timeseries service under `ditto.timeseries` (in Helm `timeseries.config.retentionTiers` and `timeseries.config.maxPropertyRetention`). The tiers apply to every storage backend:

```hocon
retention-tiers = [ 30d, 90d, 365d, 730d, 1825d, 3650d ]
max-property-retention = 3650d
```

A requested retention is rounded up to the next tier, or to `max-property-retention` when it is longer than every tier, so a point is kept at least as long as asked: `45d` is kept for `90d`, `3650d` for `3650d`. A retention longer than `max-property-retention` is capped at it and counted in `timeseries_ingest_retention_capped` (per point sent to storage, so a retried write counts again); a capped retention never ends up shorter than the namespace retention, so when the namespace keeps its points at least as long as `max-property-retention`, or without limit, the property keeps the namespace retention instead. A property may ask for less than its namespace: `20d` in a `90d` namespace is kept for `30d`. A shorter retention whose tier would be longer than the namespace keeps the namespace retention. A property without `retention` keeps the retention of its namespace. Changing the annotation affects new points only. Direct writes keep the retention of their namespace. Without tiers, `retention` is ignored. An invalid `retention`, such as `"1y"` or a number, is ignored with a warning in the log of the things service: the property is still ingested and keeps the retention of its namespace.

Whether a backend honours the tiers depends on its adapter, and each keeps them its own way: see [MongoDB](#mongodb-retention-per-property) and [Apache IoTDB](#iotdb-retention-per-property). With an adapter that does not, the service logs a warning at startup and every point keeps the retention of its namespace.

{% include note.html content="Deleting a thing does not delete its recorded history. Orphaned points survive until retention expires them, and because no policy governs them any more they are unreadable — they are counted as excluded on cross-thing queries covering that period." %}

## Limits

| Limit | Default | Configuration |
|---|---|---|
| Paths per request | 100 | — |
| Points per write request | 1 000 | — |
| Distinct groups per cross-thing query | 1 000 (ceiling 10 000) | `maxGroups` request parameter |
| Things authorized per cross-thing request | 1 000 | `ditto.timeseries.max-verified-things` |
| Points scanned per path | 1 000 000 | `max-query-result-size` of the [storage backend](#storage-backend) |
| Retention | 90 days | `retention` of the [storage backend](#storage-backend) |

Exceeding the group or thing ceilings **fails the request** rather than silently returning a truncated answer, for the same reason `partial` exists: a truncated aggregate looks exactly like a complete one.
