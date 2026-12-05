# Design: Cluster event bus and telemetry for OpenMeshVM

Status: approved (2026-12-05).
Related: [`docs/specs/SPEC-openmesh-vm.md`](../../specs/SPEC-openmesh-vm.md),
[`docs/intent/openmesh-vm.md`](../../intent/openmesh-vm.md),
[`tasks/plan.md`](../../../tasks/plan.md),
[`2026-12-01-socket-library-design.md`](./2026-12-01-socket-library-design.md),
[`2026-12-01-crdt-store-design.md`](./2026-12-01-crdt-store-design.md)

## 1. Intent

OpenMeshVM now emits operational facts in three incompatible ways: `System.Logger` lines in
`TcpTransport`, `OpenMeshNode`, `ActorCell` and the CLI; `NodeHealth` counters polled from the
outside; and `ServerEvents` from `org.openmesh.vm.socket`, which `TcpTransport` bridges back into
log lines (`TcpTransport.inboundEvents`, line 250). The socket design recorded that this bridge is
temporary and that a telemetry package would become the real consumer
(`2026-12-01-socket-library-design.md` §8). `tasks/plan.md:139` defers exactly that package.

The owner wants **one cluster-wide event bus** as the communication layer, with **telemetry built
on top of it**: telemetry publishes structured events, the bus moves them between nodes, and log,
metric and host consumers subscribe. The bus is its own component; the two are planned together
because the bus's topics, delivery classes and volume rules exist to serve telemetry, and the
telemetry contract determines what the bus must guarantee.

Two requirements shape the design:

- **Volume**: heartbeats and tells must never be fanned out cluster-wide. Topics and targeted
  forwarding are mandatory, and hot counters must not travel per event.
- **Distributed diagnosis**: a subscriber on one node must be able to see events from every live
  node, correlated by node, incarnation, actor and request, while a partition degrades coverage
  visibly instead of silently.

**Success for v1:** a `TelemetryClient` attached to one node receives control events and periodic
metric snapshots from all live nodes; a bus with no subscribers puts no publish frames on the
wire; a slow or dead subscriber never blocks publishing, heartbeats or actor work and its losses
are counted; local log output keeps its current shape and keeps working when the bus is down; and
telemetry replaces the socket bridge without changing existing log assertions.

## 2. Goals

1. A node can publish to a topic and any node can subscribe; publishers send only to peers that
   have a matching subscription (targeted forwarding, no flooding).
2. Subscriptions are propagated on change and on session establishment, survive a short session
   bounce for the retention grace, and are invalidated by member removal or a changed node
   incarnation.
3. Two delivery classes: **CONTROL** (rare, ordered per publisher, best-effort at-least-once with
   bounded retention) and **HOT** (coalesced, at-most-once).
4. Resume and duplicate handling: per `(publisher, topic)` sequence numbers, cursors, acks,
   dedupe, and explicit gap accounting when retention cannot satisfy a resume.
5. Backpressure is lossy and observable, never blocking: bounded local queues, per-peer publish
   budgets, drop counters. A slow subscriber is its own problem, not the runtime's.
6. Telemetry is a facade with three projections from one event: log, metrics, bus. Logs always
   have a local sink so diagnosis survives a bus failure.
7. Hot metrics are aggregated locally and published as one periodic snapshot per node, never as
   one event per counter increment.
8. Every record carries the correlation fields `nodeId`, `incarnation`, `actorId`, `epoch`,
   `requestId`, `messageId`, `snapshotId`.
9. No runtime dependency; `org.openmesh.vm.bus` and `org.openmesh.vm.telemetry` are first-party
   packages in the existing module. Dependency direction is enforced by a source-scan test.
10. Adoption removes the provisional socket bridge and the direct `System.Logger` calls in the
    runtime without changing the existing log format, CLI output or test assertions.

## 3. Non-goals for v1

- **Durable or replayable bus.** Retention is a bounded in-memory ring for reconnect, not a log.
- **Exactly-once delivery, global ordering, or consensus.** Delivery is per-publisher FIFO at
  best; no cross-publisher or cross-node order is implied.
- **A broker/leader.** The cluster is a full mesh; the bus is peer-to-peer.
- **Cross-cluster federation**, TLS, authentication, authorization. Members are trusted exactly
  as they are for control frames today (`SPEC` §3.1).
- **Attribute filters, wildcards beyond a trailing `.*`, or arbitrary query languages.** Topic
  matching is exact or prefix-subtree.
- **Bus persistence, store watch, `NodeListener` migration, actor-level subscriptions.**
- **Metrics backends, exporters, dashboards, alerting.** Telemetry produces snapshots; shipping
  them somewhere is the host's job.
- **Log aggregation storage.** The bus can carry WARN+ events; it is not a log store.
- **Backpressure signalling to actors.** `publish` is fire-and-forget and returns acceptance, not
  a delivery guarantee.

## 4. Anti-goals

These would make the work a failure even if it works:

- **Telemetry on the critical path.** No actor message, heartbeat, replication step or accept loop
  may wait on a bus queue, a subscriber callback, or a log sink.
- **Hidden loss.** A dropped publish, a slow-subscriber drop, a gap after retention, or a peer
  that stopped publishing must be a counted fact, not silence. `BUG-061` and `BUG-077` are the
  local precedents.
- **The bus becoming a second source of truth.** `placement(id)` and the directory stay
  authoritative; bus events are hints, like `NodeListener` notifications (`SPEC` §12.5).
- **Hot-path event explosion.** No cluster frame per tell, per heartbeat, per mailbox change or
  per counter increment.
- **Coupling diagnosis to the thing being diagnosed.** A partitioned node must still log locally
  and expose local counters.
- **Two logging stacks.** Adoption must not leave both `System.Logger` calls and telemetry calls
  emitting the same line. `NodeLogging` stays the formatter; telemetry becomes the emitter.
- **A VM type in the bus API.** `bus` must not import `runtime`, `store`, `api`, `socket` (except
  the transport's wire records already used by `store`) or `telemetry`; `telemetry` must not
  import `runtime`.

## 5. Constraints

- JDK 21 language level, `--release 21`; Maven from `OpenMeshVM/`; JUnit 5 test-scoped only.
- **No runtime dependency of any kind**, first-party included.
- Wire protocol is currently version 2 with 35 message types (`Codec.PROTOCOL_VERSION`,
  `SPEC` §3.1). The bus adds types 36-39 and bumps `HELLO` to **version 3**; mixed-version
  clusters are rejected. The bump ships after the current `main` state (HEAD `630ffa8`,
  549 tests, types 23-35 are the store plane).
- Frames stay length-prefixed and capped by `Codec.MAX_BYTES` (16 MiB). Unknown message types
  must still decode to `WireMessage.Unknown` and be skipped.
- The transport has three priority classes: liveness, control, data (`SPEC` §3.2). Bus publish
  frames use the **data** queue; subscription and ack frames use the **control** queue. Telemetry
  must never be able to delay heartbeat, `LEAVE`, placement, move, ask or flush replies.
- One listener per node, one transport session per peer, one bus per node.
- Tests use real TCP on ephemeral ports for integration; unit tests do not sleep
  (`TestSupport.await` rule). Bus protocol logic is unit-tested against a fake link.
- No actor state or message payload bytes are published by default. Existing log-safety rules
  (`displayId`, `validNodeId`) apply to every field that reaches a log sink.

## 6. Approaches considered

The owner first considered all three telemetry projections, then required a cluster-wide bus
underneath. Four coherent shapes were on the table.

### 6.1 Node-local telemetry with host-side aggregation (superseded)

One package, one event model, three local projections; the host polls `telemetrySnapshot()` on
every node and merges.

- **Pro:** smallest change, no wire, no distributed state; strong local fallback by construction.
- **Contra:** no push, no cross-node subscription, every host builds its own collection and
  correlation; the owner explicitly wants a bus as the communication layer.
- Superseded by the owner's decision, but its local projections and correlation fields survive in
  §8.

### 6.2 Flooding bus, single at-most-once class

Every event is sent to every peer; each node filters for its local subscribers. No subscription
propagation, no acks, no retention.

- **Pro:** very simple and robust to membership churn.
- **Contra:** exactly the O(n²) volume the owner flagged; hot and cold events lose equally under
  load; no resume. Rejected.

### 6.3 Broker node

One designated node (for example the lexicographically smallest id) is the hub for publish and
subscribe.

- **Pro:** simple routing and one place for retention and filtering.
- **Contra:** there is no quorum or leader election; the hub is a single point of failure for
  diagnosis and its partition blinds the cluster. Contradicts the peer-to-peer model. Rejected.

### 6.4 Topic bus with two delivery classes and targeted forwarding (chosen)

Peers exchange subscription sets; a publish is forwarded only to peers with a matching
subscription. CONTROL events are ordered per publisher, retained in a bounded ring, acked and
resumed; HOT events are coalesced snapshots sent at most once.

- **Pro:** meets the volume requirement; no broker; supports the subscriber-on-any-node model;
  makes loss and gaps explicit; one bus serves telemetry without being telemetry-shaped.
- **Contra:** subscription state, cursors, acks, retention and incarnation fencing are real
  distributed state, and they are the majority of the work.
- **Chosen** by the owner in conversation: the bus is a separate component, telemetry is its
  first client, both are planned together.

## 7. Design: the bus

### 7.1 Placement and dependency rule

New package `org.openmesh.vm.bus`, inside the existing module:

```
org.openmesh.vm.bus
├── Bus                  publish, subscribe, peer lifecycle, stats
├── BusConfig            node id, retention, queue and budget limits, link
├── BusLink              peers(), send(peer, WireMessage), local node id + incarnation
├── BusEvent             publisher, incarnation, topic, class, seq, timestamp, payload
├── DeliveryClass        CONTROL, HOT
├── StartPosition        OLDEST_RETAINED, NOW
├── Subscription         AutoCloseable handle
├── Subscriber           onEvent(BusEvent)
├── PublishResult        QUEUED, NO_SUBSCRIBERS, DROPPED
├── BusStats             counters and current gauges
└── BusException
```

Dependency rule, enforced by `BusPackageBoundaryTest`: `bus` imports `org.openmesh.vm.transport`
only (the `WireMessage.Bus*` records it must send and receive) plus the JDK. It must not import
`runtime`, `store`, `api`, `socket`, `memory`, `cli` or `telemetry`.

`BusLink` is implemented by `runtime` on top of `TcpTransport`; that is how the bus sends without
owning sockets and without importing the runtime. This mirrors `store`, which already imports
`transport.WireMessage` and is wired by `OpenMeshNode`.

### 7.2 Public API

```java
Bus bus = Bus.create(BusConfig.builder()
        .nodeId("a")
        .incarnation(42)
        .link(link)                                  // runtime adapter
        .retentionEvents(1_024)
        .retentionBytes(1 << 20)
        .retentionAge(Duration.ofSeconds(10))
        .subscribeQueue(4_096)
        .build());

try (Subscription sub = bus.subscribe("telemetry.control", StartPosition.OLDEST_RETAINED,
        event -> { ... })) {
    bus.publish("telemetry.control", DeliveryClass.CONTROL, payload);
}
```

`publish` returns `PublishResult`: `NO_SUBSCRIBERS` (nothing to do), `QUEUED` (accepted for
local and/or remote delivery), or `DROPPED` (budget or queue full; counted). It never blocks,
never throws for a full queue, and never allocates beyond the frame it was given.

`subscribe` is node-local. The bus propagates the set to peers; the subscriber sees events from
this node and from every peer that has a matching subscription relationship. A subscription is
`AutoCloseable`; closing it removes it locally and broadcasts the new set.

Peer lifecycle is explicit and driven by the transport, not by the failure detector:

```java
bus.onPeerUp("b", incarnation);   // a transport session is established
bus.onPeerDown("b");              // the session closed; keep set + cursors for the grace
bus.onPeerRemoved("b");           // the member is gone; drop set + cursors now
```

`BusLink.peers()` returns peers with a **live session**, never configured-but-uncontacted members
and never peers the failure detector has not yet marked dead. `BusLink.send(peer, frame)` returns
`false` when the transport refused to enqueue; the bus counts that as a send failure and retries
subscription frames, but never retries publish frames. A session close is not a member death: the
peer's subscription set and ack cursors stay for `retentionAge` so a bounce (reconnect, GC pause,
transient reset) resumes within retention. `onPeerRemoved` comes from the runtime when the failure
detector gives up on the member; it drops the state immediately.

`BusStats` exposes at least `published`, `deliveredLocal`, `deliveredRemote`,
`droppedBudget`, `droppedQueue`, `gaps`, `retainedEvents`, `retainedBytes`, `subscribers`,
`peerSubscriptions`, `ackLagFrames`, `subscriptionSendFailures` and
`subscriptionUnconfirmedMillis`. Telemetry publishes these; the CLI may print them.

### 7.3 Topics and matching

- A topic is a dot-separated ASCII name, 1-128 characters, segments `[a-z0-9-]+`; for example
  `telemetry.control`.
- Matching is exact, or a trailing `.*` matching the whole subtree (`telemetry.*` matches
  `telemetry.control` and `telemetry.metrics`).
- v1 has no attribute filters, no negation, no wildcards in the middle.
- Topic names are cluster-internal identifiers, not user input. `BusConfig` validates them.

Telemetry uses two topics: `telemetry.control` (CONTROL) and `telemetry.metrics` (HOT). One
topic carries one delivery class in practice; the frame still names the class so a general bus
does not infer it from the name.

### 7.4 Wire frames

New types after the store plane (`SPEC` §3.1):

| Byte | Type | Fields | Direction |
|---|---|---|---|
| 36 | `BUS_SUBSCRIPTIONS` | nodeId, incarnation, version, count, entries(topic, fromSeq) | subscriber → all peers |
| 37 | `BUS_SUBSCRIPTIONS_ACK` | nodeId, version | publisher → subscriber |
| 38 | `BUS_PUBLISH` | publisherNode, incarnation, topic, deliveryClass, seq, timestamp, payload | publisher → subscribed peers |
| 39 | `BUS_PUBLISH_ACK` | publisherNode, topic, highestSeq | subscriber → publisher |

- `BUS_SUBSCRIPTIONS` is a full replacement set, not a delta, debounced by 100 ms. `version`
  increases on every local change. A receiver replaces the peer's set when the incarnation
  **differs**, or the incarnation is equal and the version is higher. Incarnation is an equality
  token here, not an ordering token: the runtime's `System.currentTimeMillis()` value is compared
  with `!=` so a clock adjustment cannot make a restart look older. A restart that reuses the
  exact same value is indistinguishable; that limitation already exists for `HEARTBEAT` and is a
  separate runtime change, not something the bus invents.
- `BUS_SUBSCRIPTIONS_ACK` acknowledges the highest applied set version. Until it arrives the set
  is retried with backoff (100 ms doubling to 5 s) and `subscriptionUnconfirmedMillis` is
  exposed. Losing the only frame that advertises a subscription must not leave coverage silently
  broken.
- `BUS_PUBLISH` is only sent to peers that asserted a matching subscription. The local node
  delivers to its own subscribers without a frame.
- `BUS_PUBLISH_ACK` is batched (64 events or 100 ms) and carries the highest contiguous seq
  **delivered to every matching local subscriber callback, or dropped from a subscription queue**
  for that `(publisher, topic)`. It trims the publisher's retention ring. Ack-on-enqueue is not
  used: it would trim events the subscriber never processed.
- `payload` is opaque bytes to the bus. Telemetry owns its event codec; the bus never parses it.

`seq` is assigned per `(publisher, topic)` before any drop decision, so a receiver can detect a
gap from a jump. It resets when the publisher's incarnation changes. `timestamp` is wall-clock
for display only; ordering uses `seq`.

### 7.5 Delivery classes

| | CONTROL | HOT |
|---|---|---|
| examples | peer down, promotion, rejection, WARN+ log | metric snapshot |
| ordering | per publisher FIFO | per publisher FIFO, coalescing allowed |
| retention | bounded ring, resume by seq | none |
| ack | yes, batched, trims ring | no |
| queue | data queue on the wire | data queue on the wire |
| loss | best-effort at-least-once within retention; gap counted | at-most-once; drop counted |

**Why this is honest:** at-least-once cannot survive an arbitrarily long partition with bounded
memory. The contract is *best-effort at-least-once while the retention ring covers the pause*.
When a subscriber resumes with `fromSeq` older than the ring, the publisher starts at the oldest
retained seq; the receiver sees the jump and records a gap. A gap is a fact the host can observe,
not a silent reset.

CONTROL duplicates are possible when an ack is lost; receivers dedupe by `(publisher, topic, seq)`
and ignore `seq <= lastSeq`.

### 7.6 Subscription propagation

- On session establishment (after `HELLO`), each side sends its current `BUS_SUBSCRIPTIONS` set.
- On local subscribe/unsubscribe, the node broadcasts the new full set to all peers after the
  debounce.
- `onPeerUp` for the same incarnation sends the local set and keeps existing cursors; a session
  bounce does not replay everything from the start unless the set says so. `onPeerUp` with a
  different incarnation clears the peer's state and starts fresh. `onPeerDown` keeps the peer's
  set and cursors for `retentionAge` but stops publishing to it. `onPeerRemoved` clears them.
- Every set is acked by `BUS_SUBSCRIPTIONS_ACK`; unacked sets are retried with backoff. There is
  no periodic resend once acked, because the set is idempotent and a reconnect resends it.
- A peer that never acks is visible (`subscriptionUnconfirmedMillis`) and cannot silently
  reduce coverage without a counted fact.

### 7.7 Retention, resume and acks

- Retention exists only for CONTROL topics and only while a remote subscriber exists (plus a
  short grace so a reconnect does not immediately lose everything).
- A ring is per `(publisher, topic)`: `retentionEvents`, `retentionBytes`, `retentionAge`; the
  oldest entries are evicted when any bound is exceeded.
- Each peer's `BUS_SUBSCRIPTIONS` entry carries `fromSeq`: `-1` means `OLDEST_RETAINED`
  (best-effort history), `0` means `NOW`, and `n >= 1` means resume from `n`.
- The publisher trims a ring up to the minimum acked seq across peers that subscribe to the
  topic. A slow peer therefore holds memory; the caps bound it, and eviction produces a gap.
- An ack advances only past events that were **delivered to every matching local subscriber
  callback, or dropped from a subscription queue and counted**. A callback that throws still
  counts as delivered (the event reached it; the exception is counted). This keeps
  "at-least-once" honest: the publisher does not trim an event the subscriber never saw. A
  queue-drop hole advances the ack and increments `droppedQueue`; the loss is visible on the
  subscriber, not as a publisher-side gap.
- A session bounce within `retentionAge` resumes from the peer's last acked seq; beyond it, the
  oldest retained seq is sent and the receiver records the gap. A 2 s reset with a 10 s
  retention resumes; a 30 s partition does not.
- HOT never retains, never acks, and never replays.

### 7.8 Backpressure and budgets

- Each local subscription has a bounded queue. One dispatcher thread per bus drains subscription
  queues round-robin and invokes callbacks **inline**; callbacks must return promptly and must
  not block (the same contract as `ServerEvents`). A blocking callback delays other local
  subscriptions and their acks, but never the publisher, the transport, heartbeats or actor
  work. A queue that fills drops its oldest event and increments `droppedQueue`; the drop then
  advances that subscription's ack as described in §7.7. Per-subscription worker threads are
  deliberately not used: subscriptions are few, and a thread per subscription is a foot-gun for a
  general bus.
- Publishing to remote peers is subject to a per-peer token bucket: CONTROL 100 events/s and
  256 KiB/s; HOT 10 events/s and 64 KiB/s. Over-budget publishes are dropped and counted
  (`droppedBudget`); the seq jump makes the loss visible to the receiver. Defaults are
  configurable.
- `publish` enqueues to the transport's data queue and returns; if the queue is full, the frame
  is dropped via the existing queue-drop path and counted again.
- No bus code path waits for an ack, a subscriber, or a queue slot.

### 7.9 Failure model and coverage

- The bus is a hint service. It cannot tell a subscriber that a node is missing; membership
  does. When the runtime detects a dead peer it publishes a CONTROL `peer.down` event (emitted by
  the runtime, not by the bus) with the dead node in `attributes["peer"]`; that is how a
  subscriber learns another node's coverage ended. A session bounce produces no `peer.down`; a
  member removal does.
- A partitioned publisher keeps publishing locally; its events reach the subscriber only after
  reconnection, within retention. Beyond retention, the gap is counted. A peer whose session is
  down but whose member is not yet removed still holds its cursors for the grace, so a quick
  reconnect resumes instead of gapping.
- Two nodes can both publish about the same actor after a split brain. Consumers must fence by
  `epoch` where the event is actor-scoped; the bus does not.
- Duplicate events after reconnect are normal; consumers dedupe by `(publisher, topic, seq)` if
  they care.

### 7.10 Threading and lifecycle

| Work | Thread |
|---|---|
| publish | caller's thread; enqueue only |
| local dispatch | one platform daemon per bus, drains per-subscription queues |
| subscription debounce | one short-lived task on a shared scheduler or the dispatcher |
| ack batching | dispatcher, piggybacked on delivery progress |

`Bus.close()` stops accepting publishes, flushes what the dispatcher can drain within a short
grace, closes subscriptions, and joins the dispatcher. It does not wait for acks. Closing twice is
a no-op. The bus is created and closed by `OpenMeshNode`'s lifecycle, after the transport stops
accepting and before the allocator is freed.

## 8. Design: telemetry

### 8.1 Placement and dependency rule

New package `org.openmesh.vm.telemetry`:

```
org.openmesh.vm.telemetry
├── Telemetry            facade: log, event, counter, gauge, snapshot, isEnabled
├── TelemetryConfig      node id, incarnation, bus, thresholds, intervals, extra metrics
├── Level                TRACE, DEBUG, INFO, WARN, ERROR
├── Origin               LOG, DOMAIN, METRIC
├── TelemetryEvent       type, level, origin, correlation fields, message, attrs, cause
├── TelemetrySink        onEvent(TelemetryEvent)
├── LogSink              System.Logger bridge, existing format
├── MetricsSink          counters and gauges, snapshot assembly
├── BusSink              CONTROL events and periodic HOT snapshots
├── TelemetrySnapshot    counts/gauges at an instant
├── TelemetryClient      subscribes to both topics, exposes callbacks + latest per node
├── TelemetryCodec       hand-encoded event and snapshot payloads
└── TelemetryStats
```

Dependency rule, enforced by `TelemetryPackageBoundaryTest`: `telemetry` imports `bus` and the
JDK only. It must not import `runtime`, `transport`, `store`, `api`, `socket`, `memory` or `cli`.
The runtime supplies node identity, incarnation and any extra metrics through
`TelemetryConfig`; no runtime type appears in the telemetry API.

### 8.2 One event, three projections

```java
record TelemetryEvent(
        String type,          // "peer.down", "actor.failed", "socket.rejected"
        Level level,
        Origin origin,        // LOG, DOMAIN, METRIC
        String nodeId,
        long incarnation,
        String actorId,       // nullable
        long epoch,           // -1 when not actor-scoped
        long requestId,       // -1 when absent
        long messageId,       // -1 when absent
        long snapshotId,      // -1 when absent
        Instant at,
        String message,
        Map<String, String> attributes,
        Throwable cause)      // local sinks only; not serialized by default
```

- **LogSink** renders `[nodeId] message` at the mapped JUL level through the existing
  `NodeLogging.PlainFormatter`. It is always installed, including when the bus is disabled or
  down. This preserves today's output shape and all test assertions.
- **MetricsSink** holds counters and gauges; `counter("tells.dropped").add(1)` is a local
  `LongAdder`, not an event. `snapshot()` assembles the map.
- **BusSink** publishes DOMAIN events and LOG events at or above `busMinLevel` (default WARN) to
  `telemetry.control`, and one snapshot per `snapshotInterval` (default 1 s) to
  `telemetry.metrics` when the bus reports a subscriber for that topic.

`Telemetry.log(level, message)` and `log(level, message, cause)` mirror `System.Logger`, so
adoption of the ~80 existing log sites is mechanical. `isEnabled(level)` keeps existing
`isLoggable` guards cheap.

### 8.3 Correlation rules

- `nodeId` + `incarnation` identify the emitting process instance. A subscriber that sees a
  **different** incarnation for a publisher resets that publisher's cursor and ignores frames
  from the old value. Incarnation is compared by equality, never by order; the runtime's
  millisecond value is not a fence against clock skew.
- Peer-scoped domain events (`peer.down`, `peer.up`, `peer.unreachable`) put the subject node in
  `attributes["peer"]`. The emitter stays in `nodeId`; a client must not read "the peer that
  died" from the event's own identity.
- `actorId` + `epoch` scope an event to one placement; a consumer must ignore an event whose
  epoch is lower than what it already saw for that actor. The bus does not enforce this.
- `requestId` ties `ASK`/`MOVE`/`DELETE`/`FLUSH`/`QUERY` pairs together; `messageId` ties
  `TELL` and `TELL_ACK`; `snapshotId` ties `STATE_SYNC` and `STATE_ACK`.
- `at` is wall-clock for display. Ordering within a publisher/topic uses the bus `seq`; across
  nodes there is no order. Clock skew must never be used to infer causality.

### 8.4 Metrics snapshot

`TelemetrySnapshot` contains `nodeId`, `incarnation`, `at`, `intervalMillis`, and three maps:
telemetry counters/gauges, bus stats, and runtime-supplied extra metrics. The runtime registers
`TelemetryConfig.extraMetrics(() -> node.metricMap())`, which is where `NodeHealth` values
(`peers`, `alivePeers`, `replicationLagActors`, `droppedFrames`, `allocatedBlocks`, …) enter the
snapshot. `NodeHealth` remains the point-in-time API; the snapshot is its cluster-shipped form,
not a replacement.

Snapshot size is capped (64 KiB encoded by default). When the cap is exceeded the map is
truncated deterministically (sorted keys, documented) and `telemetry.snapshot.truncated` is set.
No actor state, mailbox content or message payload is ever included.

### 8.5 TelemetryClient (the distributed consumer)

```java
TelemetryClient client = TelemetryClient.attach(bus);
client.onControl(event -> ...);                 // all publishers
client.onSnapshot(snapshot -> ...);             // latest per node
Map<String, TelemetrySnapshot> latest = client.latestSnapshots();
client.onGap((publisher, topic, fromSeq, toSeq) -> ...);
```

`attach` subscribes to both topics with `StartPosition.OLDEST_RETAINED`. Because forwarding is
targeted, one attach on one node sees every publisher that has a matching subscription
relationship — the host does not poll each node.

The client exposes `lastSeq(publisher, topic)`, `gaps`, `publishers()` and `stale()` so a host can
tell "no events because nothing happened" from "no events because the publisher is gone".
Staleness has two independent sources:

- **Timeout**: a publisher whose last snapshot is older than `3 x intervalMillis` (default 3 s)
  is stale. This works even when the client itself is partitioned and cannot receive
  `peer.down`.
- **Event**: a `peer.down` CONTROL event with `attributes["peer"] = X` marks `X` stale
  immediately, without waiting for the timeout. If several survivors report the same dead node,
  the client dedupes by target.

`latestSnapshots()` evaluates staleness lazily against the current clock; it starts no timer
thread. A stale publisher is kept in the map with its last snapshot and a `stale` flag, so a host
can show "last seen 12 s ago" instead of losing the series.

### 8.6 Event codec

Hand-encoded like `transport/Codec`, with fixed limits: type ≤ 128 bytes, message ≤ 4 KiB,
16 attributes, key ≤ 64 bytes, value ≤ 256 bytes, cause class/message ≤ 1 KiB, no stack trace by
default (`includeStackTraces=false`). Payload cap 1 MiB. The encoding starts with a version byte
so a later schema can be rejected explicitly rather than misparsed. The codec validates lengths
before reading and fails closed; a malformed payload is dropped and counted, never thrown into
the dispatcher.

### 8.7 What gets emitted in v1

- **Socket bridge**: `TcpTransport` gains a server-event sink owned by the runtime (for example
  `TcpTransport.setServerEvents(ServerEvents)`), composed after its own counters and
  `logThrottled`: the transport still increments `acceptFailures`/`inboundRejections` and still
  throttles, then forwards to the sink. The sink lives in `runtime` (a `TelemetryServerEvents`
  adapter) and maps to telemetry; neither `transport` nor `socket` imports `telemetry` or `bus`.
  `accepted` and `closed` become counters (and a local DEBUG line only where one exists today);
  they must not become one CONTROL event per connection. `acceptFailed`, `rejectedOverLimit`,
  `drained(cut/stuck)` and `DRAIN_TIMEOUT` become domain events, keeping today's log levels.
  Throttling stays before the adapter in v1, so a connection storm cannot become bus volume.
- **Runtime**: peer up/down, placement changes, promotion, actor create/delete, tell rejection,
  mailbox full, ask timeout, flush timeout, replica lag, queue drop. Existing log lines become
  `telemetry.log` calls with the same text.
- **Bus self-observation**: drops, gaps, subscriber counts and ack lag are local counters; their
  summaries ride in the metrics snapshot. A `bus.gap` event is emitted as CONTROL when a gap is
  detected.
- **Not migrated in v1**: `NodeListener` (host API, separate dispatcher) and store watch. A
  future adapter can bridge `NodeListener` callbacks into telemetry events.

## 9. Adoption and sequencing

Two plans, bus first, because telemetry is its first client:

1. **Bus package + wire frames + tests.** Unit tests against a fake `BusLink` (no sockets) for
   matching, cursors, retention, acks, dedupe, budgets, subscription retry and incarnation
   fencing; integration tests on real nodes for cross-node routing. Protocol version 3 and types
   36-39 land here.
2. **Telemetry package + codec + client.** Local sinks and snapshot tests first, then the client
   against two in-JVM nodes.
3. **Wiring.** `OpenMeshNode` creates the bus and telemetry, implements `BusLink`, dispatches
   `Bus*` frames, adds `node.bus()` / `node.telemetry()` and `Builder.telemetry(...)` /
   `Builder.busEnabled(false)`. `NodeMain` installs telemetry and keeps `NodeLogging`.
4. **Adoption.** Replace the socket bridge, then the runtime log sites package by package,
   keeping message text. Delete no log line until its telemetry call is in place. Run the full
   suite after each package.
5. **Spec sync.** New §3.4 (bus) and §3.5 (telemetry), wire table and version 3, §4 logging
   line, §6 structure, §8 acceptance rows, §11 limitations (no global order; best-effort).

The bus must be usable and green before telemetry depends on it. Telemetry must be green with
`busEnabled(false)` before adoption starts, so an adoption regression cannot be blamed on the
bus.

## 10. Testing strategy

Unit tests use a fake link and never sleep. Integration tests use real TCP on ephemeral ports
with `TestSupport.await` deadlines. One process test proves the cluster story.

### Bus acceptance

| ID | Criterion | Proof |
|---|---|---|
| B1 | Local publish/subscribe delivers exactly once and close stops delivery | `BusLocalTest` |
| B2 | A publish is sent only to peers with a matching subscription; `telemetry.*` matches both topics | `BusRoutingTest` (fake link) |
| B3 | Subscription sets replace correctly across changes, join, leave and a new incarnation; an unacked set is retried and surfaces `subscriptionUnconfirmedMillis` | `BusSubscriptionTest` |
| B4 | CONTROL is FIFO per publisher; duplicates are ignored by seq | `BusOrderingTest` |
| B5 | A 2 s session bounce inside a 10 s retention resumes and dedupes; a pause beyond retention yields a counted gap; ack advances past a queued drop | `BusResumeTest` |
| B6 | A blocked callback never delays publish, heartbeat or actor work; its queue drops are counted and ack advances | `BusBackpressureTest` |
| B7 | Per-peer budgets drop and count; a heartbeats/tells workload still moves | `BusBudgetTest` |
| B8 | `bus` imports only `transport` and the JDK | `BusPackageBoundaryTest` |
| B9 | No subscribers means no `BUS_PUBLISH` frames | `BusNoSubscriberTest` |
| B10 | All bus frames round-trip; an unknown type is skipped | `BusCodecTest` |
| B11 | Zero bus frames when the bus is disabled | `BusDisabledTest` |

### Telemetry acceptance

| ID | Criterion | Proof |
|---|---|---|
| T1 | Local log output keeps the `<ISO-8601> <LEVEL> [node] message` shape and the cause | `TelemetryLogTest` |
| T2 | 1,000 counter increments produce zero bus frames until one snapshot tick; the snapshot has one frame | `TelemetryMetricsTest` |
| T3 | With the bus down, logs and counters still work and `bus.publishDropped` rises | `TelemetryFallbackTest` |
| T4 | Correlation fields survive the event codec and the client | `TelemetryCodecTest` |
| T5 | A client attached to node C sees CONTROL and snapshots from A and B | `TelemetryClusterTest` (3 in-JVM nodes) |
| T6 | A slow client callback does not delay heartbeat or actor processing | `TelemetrySlowClientTest` |
| T7 | Staleness works from both the `3 x interval` timeout and a `peer.down` event whose `attributes["peer"]` names the dead node; emitter and target are not confused | `TelemetryCoverageTest` |
| T8 | A malformed payload is dropped and counted, not thrown | `TelemetryBadPayloadTest` |
| T9 | `telemetry` imports only `bus` and the JDK | `TelemetryPackageBoundaryTest` |
| T10 | Three JVMs: kill A, C's client saw A's events before and B's `peer.down` (target A) after | `ProcessTelemetryIT` |

## 11. Risks

| Risk | Impact | Mitigation |
|---|---|---|
| Bus subscription/ack state grows with peers and topics | Memory, subtle bugs | Full-set frames, bounded maps, incarnation resets, fake-link tests |
| Telemetry control floods the data queue | Delayed state syncs, not heartbeats | Data queue only; per-peer budget; WARN+ default; drops counted |
| A blocking callback stalls local dispatch | Delayed telemetry and acks, but not runtime | Bounded per-subscription queues, drop-oldest, documented non-blocking contract; callback exceptions counted |
| A lost subscription frame hides coverage | Subscriber sees silence, no gap | `BUS_SUBSCRIPTIONS_ACK`, retry with backoff, `subscriptionUnconfirmedMillis` |
| Incarnation collision across restarts | Old and new instance confused | Equality token; different value resets; reuse is a documented runtime limitation |
| Retention hides loss | Host believes it has complete history | Bounded ring, seq jump detection, explicit gap event/counter |
| Partition looks like silence | Wrong operational conclusion | `peer.down` event with target attribute, `publishers()`/`lastSeq`/`stale()`, coverage documented |
| Split brain produces contradictory events | Confusing diagnosis | Epoch fencing on actor events; bus events are hints |
| Adoption changes log output or volume | Broken tests, noisy logs | LogSink preserves format; throttling stays; per-package migration with full suite |
| Wire version 3 breaks mixed clusters | Upgrade friction | Explicit rejection, documented upgrade; no rolling upgrade in v0.x |
| Payload contains sensitive state | Leak into logs/network | No payload/state by default; field caps; log-safety rules; tests |
| Two dispatchers (NodeListener, bus) confuse ownership | Duplicate notifications | Separate contracts documented; no NodeListener migration in v1 |

## 12. Decisions taken in this design (owner can veto any)

| Decision | Call | Why |
|---|---|---|
| Components | Bus is its own package; telemetry is its first client; planned together | Owner's choice |
| Bus topology | Peer-to-peer targeted forwarding; no broker | No quorum/leader exists; a broker would blind the cluster |
| Delivery classes | CONTROL and HOT as defined in §7.5 | Volume separation; hot counters are snapshots, not events |
| Guarantee | Best-effort at-least-once within bounded retention; gaps counted | Honest under partitions without unbounded memory |
| Ordering | Per publisher FIFO; no global order | No consensus; clocks cannot order nodes |
| Subscription state | Full-set `BUS_SUBSCRIPTIONS` with version + incarnation; acked and retried | Simple reconciliation; a lost set cannot silently hide coverage |
| Peer lifecycle | Session bounce keeps set/cursors for `retentionAge`; member removal clears immediately | A 2 s reset resumes; a dead member does not pin retention forever |
| Acks | Batched highest-contiguous seq; advance only after callback delivery or a counted queue drop; dedupe on receive | Bounds frames; at-least-once is not perverted into ack-on-enqueue |
| Local dispatch | One dispatcher, callbacks inline, non-blocking contract | No thread per subscription; runtime and publisher remain isolated |
| Incarnation | Equality token, not ordering; different value resets cursors and seq | Clock skew cannot make a restart look old; reuse is a documented runtime limit |
| Queue mapping | Publishes on the data queue; subscribe/ack on control | Telemetry can never delay heartbeat or control replies |
| Budgets | 100/s + 256 KiB/s CONTROL, 10/s + 64 KiB/s HOT per peer | Protects runtime without dropping normal diagnosis |
| Local fallback | LogSink always on; bus can be disabled | Diagnosis must survive what it diagnoses |
| Hot metrics | One snapshot per node per second, only with a subscriber | Avoids per-event volume; idle cluster is silent |
| Telemetry scope | Facade with log/metrics/bus projections; no runtime types | Keeps the package extractable and testable |
| Log threshold over bus | WARN+ by default; domain events always | Log storms stay local unless asked for |
| Extra metrics | Runtime supplies a map through `TelemetryConfig` | Keeps `NodeHealth` in runtime; no upward dependency |
| Socket bridge | Runtime-owned `ServerEvents` sink injected into `TcpTransport`; high-volume facts are counters | Transport stays free of telemetry imports; accept storms are not bus volume |
| Client staleness | `3 x interval` timeout plus targeted `peer.down`; lazy evaluation | Works for a partitioned client; no timer thread |
| Wire | Types 36-39, `HELLO` version 3 | Additive but mixed versions are rejected; one clean bump |
| Adoption | Socket bridge first, then runtime logs, per package | Mechanical, testable, no double logging |
| Out of v1 | Bus durability, store watch, `NodeListener` migration, auth | Keeps the first bus small and honest |

## 13. Left to the builder

- Exact frame and payload encodings, including the event/snapshot schema version byte.
- Topic-name validation messages and the exact prefix-matching implementation.
- Default numbers not fixed above: ack batch thresholds, debounce, retention grace, dispatcher
  fairness, subscription retry ceiling, codec attribute ordering.
- How the bus shares the runtime's scheduler (or owns a thread) for ack, retry and debounce work.
- Which runtime signal drives `onPeerRemoved` (failure detector dead vs membership removal) and
  how that adapter is tested.
- Whether `TelemetryClient` keeps the full event history or only latest snapshots plus counters.
- The runtime metric-map adapter and which `NodeHealth` fields it exposes.
- Migration order of the ~80 log sites and the event-type naming convention.
- README example for a host attaching a `TelemetryClient`.
- Test helpers: fake link, recorded frames, and an in-JVM three-node harness.
