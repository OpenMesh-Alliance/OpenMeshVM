# Telemetry Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add `org.openmesh.vm.telemetry` as the first client of the cluster bus: one event model with log, metric and bus projections, local logging that survives a bus failure, periodic metric snapshots, and a client that sees every live node.

**Architecture:** `Telemetry` is a facade; `LogSink` always writes through `System.Logger`, `MetricsSink` keeps local counters, and `BusSink` publishes CONTROL events and periodic HOT snapshots to `org.openmesh.vm.bus`. `TelemetryClient` subscribes to both topics and merges publishers by `nodeId`/`incarnation`. The runtime supplies identity, incarnation and extra metrics; no runtime type appears in the telemetry API.

**Tech Stack:** Java 21, JDK only, JUnit 5, Maven wrapper, real TCP for integration tests.

**Spec:** [`docs/superpowers/specs/2026-12-05-bus-and-telemetry-design.md`](../specs/2026-12-05-bus-and-telemetry-design.md) (telemetry part, §8)

**Depends on:** `docs/superpowers/plans/2026-12-05-event-bus.md` (bus green first).

## Global Constraints

- Java 21 language level, `--release 21`; no runtime dependency; JUnit 5 test-scoped only.
- `org.openmesh.vm.telemetry` imports `org.openmesh.vm.bus` and the JDK only; no `runtime`, `transport`, `store`, `api`, `socket`, `memory`, `cli`.
- No actor state, mailbox content or message payload in a telemetry event; field caps from the spec.
- Local logging keeps the `<ISO-8601> <LEVEL> [nodeId] message` shape and the cause.
- Hot metrics travel as one snapshot per interval, never as one event per counter increment.
- Unit tests do not sleep; integration tests use `TestSupport.await`.
- Commands run from `OpenMeshVM/`; PowerShell uses `.\mvnw.cmd`.

## Review Focus

1. A log call must still reach the console when the bus is disabled, down, or dropping; the fallback is not optional (`TelemetryFallbackTest`, Task 2).
2. A throwing or slow client callback must not break the bus dispatcher or the runtime; its subscription queue drops are counted (`TelemetrySlowClientTest`, Task 3).
3. A peer that stops publishing must become visibly stale even if the client itself is partitioned and never receives `peer.down` (`TelemetryCoverageTest`, Task 3).
4. A malformed payload or an unknown event schema must be dropped and counted, never thrown into the dispatcher (`TelemetryBadPayloadTest`, Task 3).
5. A connection storm must not become control-topic volume: accepted/closed are counters, not events (`TelemetryServerEventsTest`, Task 5).

---

### Task 1: Telemetry core, local log and metrics sinks

**Files:**
- Create: `src/main/java/org/openmesh/vm/telemetry/Telemetry.java`
- Create: `src/main/java/org/openmesh/vm/telemetry/TelemetryConfig.java`
- Create: `src/main/java/org/openmesh/vm/telemetry/TelemetryEvent.java`
- Create: `src/main/java/org/openmesh/vm/telemetry/Level.java`
- Create: `src/main/java/org/openmesh/vm/telemetry/Origin.java`
- Create: `src/main/java/org/openmesh/vm/telemetry/TelemetrySink.java`
- Create: `src/main/java/org/openmesh/vm/telemetry/LogSink.java`
- Create: `src/main/java/org/openmesh/vm/telemetry/MetricsSink.java`
- Create: `src/main/java/org/openmesh/vm/telemetry/TelemetrySnapshot.java`
- Create: `src/main/java/org/openmesh/vm/telemetry/TelemetryStats.java`
- Create: `src/main/java/org/openmesh/vm/telemetry/Counter.java`
- Create: `src/main/java/org/openmesh/vm/telemetry/Gauge.java`
- Test: `src/test/java/org/openmesh/vm/telemetry/TelemetryLogTest.java`
- Test: `src/test/java/org/openmesh/vm/telemetry/TelemetryMetricsTest.java`
- Test: `src/test/java/org/openmesh/vm/telemetry/TelemetryConfigTest.java`

**Interfaces:**
- Consumes: JDK only in this task (`Bus` is nullable until Task 2).
- Produces:
  - `enum Level { TRACE, DEBUG, INFO, WARN, ERROR }` with `java.util.logging.Level toJul()`.
  - `enum Origin { LOG, DOMAIN, METRIC }`.
  - `record TelemetryEvent(String type, Level level, Origin origin, String nodeId, long incarnation, String actorId, long epoch, long requestId, long messageId, long snapshotId, Instant at, String message, Map<String, String> attributes, Throwable cause)` with a builder: `TelemetryEvent.builder(type, level, origin)`, `.node(String nodeId, long incarnation)`, `.actorId(String)`, `.epoch(long)`, `.requestId(long)`, `.messageId(long)`, `.snapshotId(long)`, `.message(String)`, `.attribute(String, String)`, `.cause(Throwable)`, `.build()`.
  - `TelemetryConfig.builder()` with `nodeId`, `incarnation`, `bus` (nullable), `busMinLevel`, `snapshotInterval`, `includeStackTraces`, `maxEventBytes`, `maxSnapshotBytes`, `extraMetrics(Supplier<Map<String, Long>>)`, `clock`.
  - `final class Telemetry implements AutoCloseable`; `static Telemetry create(TelemetryConfig)`, `log(Level, String)`, `log(Level, String, Throwable)`, `event(TelemetryEvent)`, `isEnabled(Level)`, `Counter counter(String)`, `Gauge gauge(String)`, `TelemetrySnapshot snapshot()`, `TelemetryStats stats()`, `close()`.
  - `record TelemetrySnapshot(String nodeId, long incarnation, Instant at, long intervalMillis, Map<String, Long> counters, Map<String, Long> gauges, Map<String, Long> extra, boolean truncated)`.

- [ ] **Step 1: Write the failing log and metrics tests**

```java
@Test void logsWithNodePrefixAndCause() {
    TestLogs.CapturingHandler capture = new TestLogs.CapturingHandler();
    Logger root = Logger.getLogger("");
    root.addHandler(capture);
    try (Telemetry telemetry = Telemetry.create(TelemetryConfig.builder().nodeId("a").build())) {
        RuntimeException cause = new RuntimeException("boom");
        telemetry.log(Level.WARN, "peer b down", cause);
        assertEquals(1, capture.records.size());
        assertEquals(java.util.logging.Level.WARNING, capture.records.get(0).getLevel());
        assertTrue(capture.records.get(0).getMessage().contains("[a] peer b down"));
        assertSame(cause, capture.records.get(0).getThrown());
    } finally {
        root.removeHandler(capture);
    }
}

@Test void countersAndGaugesAppearInSnapshot() {
    try (Telemetry telemetry = Telemetry.create(TelemetryConfig.builder().nodeId("a").build())) {
        telemetry.counter("tells.dropped").add(3);
        telemetry.counter("tells.dropped").add(4);
        telemetry.gauge("peers").set(2);
        TelemetrySnapshot snapshot = telemetry.snapshot();
        assertEquals(7L, snapshot.counters().get("tells.dropped"));
        assertEquals(2L, snapshot.gauges().get("peers"));
        assertEquals("a", snapshot.nodeId());
    }
}
```

Config test: blank `nodeId`, non-positive interval, `maxEventBytes` over 1 MiB, and a negative attribute count are rejected.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `.\mvnw.cmd test -Dtest=TelemetryLogTest,TelemetryMetricsTest,TelemetryConfigTest`
Expected: FAIL — the package does not exist.

- [ ] **Step 3: Implement**

`LogSink` maps `Level` to JUL and formats `[nodeId] message` through `NodeLogging`-compatible output (the root formatter stays in charge). `Telemetry.event` stamps its own `nodeId`/`incarnation`/`at` when the builder left them unset, writes to the log sink if the level is loggable, and records the event in stats. `MetricsSink` uses `LongAdder` for counters and `AtomicLong` for gauges. `snapshot()` merges telemetry counters/gauges, the extra supplier (if present) and bus stats (empty until Task 2).

- [ ] **Step 4: Run the tests to verify they pass**

Run: `.\mvnw.cmd test -Dtest=TelemetryLogTest,TelemetryMetricsTest,TelemetryConfigTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/telemetry src/test/java/org/openmesh/vm/telemetry
git commit -m "feat(telemetry): add the event model and local log/metric sinks"
```

---

### Task 2: Event codec, bus sink and fallback

**Files:**
- Create: `src/main/java/org/openmesh/vm/telemetry/TelemetryCodec.java`
- Create: `src/main/java/org/openmesh/vm/telemetry/BusSink.java`
- Modify: `src/main/java/org/openmesh/vm/telemetry/Telemetry.java`
- Test: `src/test/java/org/openmesh/vm/telemetry/TelemetryCodecTest.java`
- Test: `src/test/java/org/openmesh/vm/telemetry/TelemetryFallbackTest.java`
- Modify: `src/test/java/org/openmesh/vm/telemetry/TelemetryMetricsTest.java`
- Test: `src/test/java/org/openmesh/vm/telemetry/TelemetryPackageBoundaryTest.java`

**Interfaces:**
- Consumes: `Bus`, `BusConfig`, `DeliveryClass`, `PublishResult`.
- Produces:
  - `TelemetryCodec.encodeEvent(TelemetryEvent)`, `decodeEvent(byte[])`, `encodeSnapshot(TelemetrySnapshot)`, `decodeSnapshot(byte[])`; both throw `IllegalArgumentException` on a malformed or oversized payload.
  - `BusSink` publishes DOMAIN events and LOG events at or above `busMinLevel` to `telemetry.control`; `Telemetry.publishSnapshot()` publishes one HOT snapshot to `telemetry.metrics` only when `bus.hasSubscriber(topic)`.
  - `TelemetryStats` adds `eventsPublished`, `publishDropped`, `snapshotsPublished`, `snapshotsDropped`, `decodeFailures`.

- [ ] **Step 1: Write the failing codec and fallback tests**

```java
@Test void eventRoundTripsWithCorrelationFields() {
    TelemetryEvent event = TelemetryEvent.builder("tell.rejected", Level.WARN, Origin.DOMAIN)
            .node("a", 7L).actorId("counter-1").epoch(3L).requestId(55L).messageId(42L)
            .message("mailbox full").attribute("peer", "b").build();
    TelemetryEvent decoded = TelemetryCodec.decodeEvent(TelemetryCodec.encodeEvent(event));
    assertEquals(event.type(), decoded.type());
    assertEquals(42L, decoded.messageId());
    assertEquals("b", decoded.attributes().get("peer"));
}
```

Fallback test: build `Bus.create(BusConfig.builder().nodeId("a").enabled(false).build())`, create telemetry with that bus, log WARN and call `publishSnapshot()`; the JUL capture still sees the line, `stats().publishDropped()` is `>= 0`, and nothing throws. Metrics test: 1,000 counter increments leave `bus.stats().published() == 0`; one `publishSnapshot()` with a subscriber makes it `1`.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `.\mvnw.cmd test -Dtest=TelemetryCodecTest,TelemetryFallbackTest,TelemetryMetricsTest`
Expected: FAIL — codec and bus sink do not exist.

- [ ] **Step 3: Implement**

Payload: version byte, type, level, origin, nodeId, incarnation, nullable actor id, epoch/request/message/snapshot (`-1` for absent), timestamp, message, attribute count and key/value pairs, cause class/message. Caps: type ≤128, message ≤4 KiB, 16 attributes, key ≤64, value ≤256, cause ≤1 KiB; snapshot ≤64 KiB with deterministic sorted truncation. `BusSink` counts `DROPPED`/`NO_SUBSCRIBERS`; it never throws. `Telemetry` owns a single-thread scheduled executor for the snapshot interval; `close()` stops it.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `.\mvnw.cmd test -Dtest=TelemetryCodecTest,TelemetryFallbackTest,TelemetryMetricsTest,TelemetryPackageBoundaryTest`
Expected: PASS, including the source-scan test that `telemetry` imports only `bus` and the JDK.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/telemetry src/test/java/org/openmesh/vm/telemetry
git commit -m "feat(telemetry): encode events and publish them through the bus"
```

---

### Task 3: TelemetryClient — merge publishers, detect gaps and staleness

**Files:**
- Create: `src/main/java/org/openmesh/vm/telemetry/TelemetryClient.java`
- Create: `src/main/java/org/openmesh/vm/telemetry/PublisherView.java`
- Create: `src/test/java/org/openmesh/vm/telemetry/MutableClock.java`
- Test: `src/test/java/org/openmesh/vm/telemetry/TelemetryCoverageTest.java`
- Test: `src/test/java/org/openmesh/vm/telemetry/TelemetryBadPayloadTest.java`
- Test: `src/test/java/org/openmesh/vm/telemetry/TelemetrySlowClientTest.java`

**Interfaces:**
- Consumes: `Bus`, `BusEvent`, `Subscription`, `StartPosition`, `TelemetryCodec`.
- Produces:
  - `final class TelemetryClient implements AutoCloseable`; `static TelemetryClient attach(Bus bus)`, `static TelemetryClient attach(Bus bus, Clock clock)`.
  - `onControl(Consumer<TelemetryEvent>)`, `onSnapshot(Consumer<TelemetrySnapshot>)`, `onGap(GapListener)` where `GapListener` is `(String publisher, String topic, long fromSeq, long toSeq)`.
  - `Map<String, PublisherView> publishers()`, `Map<String, TelemetrySnapshot> latestSnapshots()`.
  - `record PublisherView(String publisher, TelemetrySnapshot lastSnapshot, long lastSeq, long gaps, boolean stale)`.
  - `TelemetryClient` subscribes to `telemetry.control` and `telemetry.metrics` with `StartPosition.OLDEST_RETAINED`, dedupes by `(publisher, seq)`, and turns a seq jump into `onGap`.
  - Staleness: `now - lastSnapshot.at > 3 * intervalMillis`, or a `peer.down` control event with `attributes["peer"] = X`.

- [ ] **Step 1: Write the failing tests**

```java
@Test void aPeerDownEventMarksTheTargetStaleNotTheEmitter() {
    MutableClock clock = new MutableClock();
    try (Bus bus = Bus.create(BusConfig.builder().nodeId("host").clock(clock).build());
         TelemetryClient client = TelemetryClient.attach(bus, clock)) {
        bus.publish("telemetry.control", DeliveryClass.CONTROL,
                TelemetryCodec.encodeEvent(TelemetryEvent.builder("peer.down", Level.WARN, Origin.DOMAIN)
                        .node("b", 1L).attribute("peer", "a").build()));
        await(() -> client.publishers().get("a") != null && client.publishers().get("a").stale());
        assertFalse(client.publishers().get("b").stale());
    }
}
```

Coverage test also advances the clock past `3 x interval` and asserts a publisher with an old snapshot becomes stale without any event. Gap test: feed the client's package-private `onBusEvent(BusEvent)` a `seq=1` event and then a `seq=3` event and assert `onGap(publisher, topic, 2, 2)` fires and `PublisherView.gaps()` increments. Bad payload: publish `{0x7f}` to `telemetry.control`; the client counts a decode failure and keeps delivering later events. Slow client: a control callback blocks on a latch; publishing and snapshots keep working, and the subscription queue drops are counted.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `.\mvnw.cmd test -Dtest=TelemetryCoverageTest,TelemetryBadPayloadTest,TelemetrySlowClientTest`
Expected: FAIL — `TelemetryClient` does not exist.

- [ ] **Step 3: Implement**

The client keeps per-publisher `lastSeq`, last snapshot and a gap count. Callbacks run on the bus dispatcher; the client catches `RuntimeException` and counts it. `peer.down` is matched by `attributes["peer"]`; the event's own `nodeId` is the emitter. Unknown event versions or malformed payloads are dropped and counted, never rethrown.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `.\mvnw.cmd test -Dtest=TelemetryCoverageTest,TelemetryBadPayloadTest,TelemetrySlowClientTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/telemetry src/test/java/org/openmesh/vm/telemetry
git commit -m "feat(telemetry): add the cluster client with gaps and staleness"
```

---

### Task 4: Wire telemetry into OpenMeshNode

**Files:**
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java`
  - create `Telemetry` after the bus; `public Telemetry telemetry()`
  - reuse `Builder.busEnabled(false)` from the bus plan: telemetry still logs locally, but no bus frames are sent
  - `metricMap()` adapter from `NodeHealth` and transport statistics
- Test: `src/test/java/org/openmesh/vm/runtime/TelemetryClusterTest.java`
- Test: `src/test/java/org/openmesh/vm/runtime/TelemetryNodeTest.java`

**Interfaces:**
- Consumes: `Telemetry`, `TelemetryConfig`, `TelemetryClient`, `Level`, `Origin`.
- Produces: `node.telemetry()`; telemetry is local-only when `Builder.busEnabled(false)`; a metric map containing at least `node.peers`, `node.alivePeers`, `node.replicationLagActors`, `node.droppedFrames`, `node.allocatedBlocks`, plus bus counters.

- [ ] **Step 1: Write the failing cluster test**

```java
@Test void clientOnOneNodeSeesControlAndSnapshotsFromAllNodes() {
    // three counterNode(...) instances, each with the other two as peers
    // start all, awaitContact
    try (TelemetryClient client = TelemetryClient.attach(c.bus())) {
        a.telemetry().event(TelemetryEvent.builder("test.event", Level.INFO, Origin.DOMAIN)
                .message("hello").attribute("x", "1").build());
        await(() -> client.publishers().containsKey("a"));
        await(() -> client.latestSnapshots().containsKey("a")
                && client.latestSnapshots().containsKey("b")
                && client.latestSnapshots().containsKey("c"));
        a.crash();
        await(() -> client.publishers().containsKey("a") && client.publishers().get("a").stale());
    }
}
```

`TelemetryNodeTest`: a node logs through telemetry with `[<id>]`; with `.busEnabled(false)` the same log line appears but `bus.stats().published()` stays `0`.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `.\mvnw.cmd test -Dtest=TelemetryClusterTest,TelemetryNodeTest`
Expected: FAIL — `telemetry()` does not exist.

- [ ] **Step 3: Implement the wiring**

Create telemetry after the bus with `nodeId`, `incarnation`, `bus`, `busMinLevel(WARN)`, `snapshotInterval(1 s)`, `includeStackTraces(false)`, `extraMetrics(this::metricMap)`. `metricMap()` reads `health()` and `transport` statistics; it must not allocate unbounded maps. Close telemetry before the bus in `shutdown`.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `.\mvnw.cmd test -Dtest=TelemetryClusterTest,TelemetryNodeTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/runtime src/test/java/org/openmesh/vm/runtime
git commit -m "feat(runtime): wire telemetry into the node"
```

---

### Task 5: Replace the socket bridge with a runtime adapter

**Files:**
- Modify: `src/main/java/org/openmesh/vm/transport/TcpTransport.java` (`setServerEvents`, compose `inboundEvents`)
- Create: `src/main/java/org/openmesh/vm/runtime/TelemetryServerEvents.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java` (install the adapter)
- Test: `src/test/java/org/openmesh/vm/runtime/TelemetryServerEventsTest.java`

**Interfaces:**
- Consumes: `ServerEvents`, `CloseReason`, `Telemetry`.
- Produces:
  - `TcpTransport.setServerEvents(ServerEvents sink)`; the transport keeps its counters and `logThrottled`, then forwards each callback to the sink. Default is `ServerEvents.NOOP`.
  - `TelemetryServerEvents` maps: `accepted`/`closed` → counters; `acceptFailed`/`rejectedOverLimit` → domain events (the transport already logged them); `draining`/`drained` → the same WARN/DEBUG lines as today; `listenerBound`/`suspend`/`resume` → counters; `DRAIN_TIMEOUT` → the existing DEBUG line.
  - No `socket.accepted`/`closed` CONTROL event per connection.

- [ ] **Step 1: Write the failing adapter test**

```java
@Test void rejectedConnectionIsACountedEventNotPerConnectionNoise() throws Exception {
    try (Bus bus = Bus.create(BusConfig.builder().nodeId("a").build());
         Telemetry telemetry = Telemetry.create(TelemetryConfig.builder().nodeId("a").bus(bus).build())) {
        List<TelemetryEvent> events = new CopyOnWriteArrayList<>();
        CountDownLatch received = new CountDownLatch(1);
        try (Subscription sub = bus.subscribe("telemetry.control", StartPosition.NOW, e -> {
            events.add(TelemetryCodec.decodeEvent(e.payload()));
            received.countDown();
        })) {
            TelemetryServerEvents adapter = new TelemetryServerEvents(telemetry);
            adapter.accepted(new InetSocketAddress("127.0.0.1", 1), 1);
            adapter.rejectedOverLimit(new InetSocketAddress("127.0.0.1", 2), 0);
            assertTrue(received.await(5, TimeUnit.SECONDS));
            assertEquals(1, events.size());
            assertEquals("socket.rejected", events.get(0).type());
            assertEquals(1L, telemetry.stats().eventsPublished());
        }
    }
}
```

Also assert that `DRAIN_TIMEOUT` produces the same log line as before and that `accepted` increments `telemetry.counter("socket.accepted")`.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `.\mvnw.cmd test -Dtest=TelemetryServerEventsTest`
Expected: FAIL — the adapter and setter do not exist.

- [ ] **Step 3: Implement**

Split `TcpTransport.inboundEvents()` into the existing counter/throttle logic plus a `serverEvents` field. Remove the `DRAIN_TIMEOUT`/`drained` log lines from the transport and put them in the adapter so there is exactly one emitter. Install the adapter in `OpenMeshNode` before `transport.start()`.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `.\mvnw.cmd test -Dtest=TelemetryServerEventsTest,TcpTransportTest,ReadTimeoutTest,HandlerFailureTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/transport src/main/java/org/openmesh/vm/runtime src/test/java/org/openmesh/vm/runtime
git commit -m "refactor(transport): route socket events through telemetry"
```

---

### Task 6: Adopt runtime logging and emit domain events

**Files:**
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java` (peer, placement, promotion, replication, flush, tell, ask log sites)
- Modify: `src/main/java/org/openmesh/vm/runtime/ActorCell.java` (constructor takes `Telemetry`; failure logs)
- Test: `src/test/java/org/openmesh/vm/runtime/TelemetryDomainEventsTest.java`
- Modify: `src/test/java/org/openmesh/vm/runtime/NodeLogAttributionTest.java` only if the logger name changes (it should not need to)

**Interfaces:**
- Consumes: `Telemetry`, `TelemetryEvent`, `Level`, `Origin`.
- Produces: domain events `peer.up`, `peer.down`, `actor.created`, `actor.deleted`, `placement.changed`, `replica.promoted`, `tell.rejected`, `mailbox.full`, `flush.timeout`, `ask.timeout`, `replica.lag`. All peer-scoped events carry `attributes["peer"]`; actor events carry `actorId` and `epoch`; request/reply events carry the matching id.

- [ ] **Step 1: Write the failing domain-event test**

```java
@Test void crashOfAPeerEmitsPeerDownWithTheTargetInAttributes() {
    // two counter nodes, client attached to b
    a.crash();
    await(() -> client.publishers().get("b").lastSnapshot() != null);
    // peer.down is published by b about a
    await(() -> b.telemetry().stats().eventsPublished() > 0);
    // assert the captured event type is peer.down and attributes["peer"] is "a"
}
```

Also assert `placement.changed` on `createActor` and `replica.promoted` after a crash, and that the existing log text/level assertions in `NodeLogAttributionTest` still pass.

- [ ] **Step 2: Run the test to verify it fails**

Run: `.\mvnw.cmd test -Dtest=TelemetryDomainEventsTest`
Expected: FAIL — no domain events.

- [ ] **Step 3: Implement**

Replace `LOG.log(level, message)` with `telemetry.log(level, message)` in the touched regions, keeping the exact message text. Replace `LOG.isLoggable(DEBUG)` with `telemetry.isEnabled(DEBUG)`. Add domain events at the existing decision points: `markDead`, rejoin/restart heartbeat, `onPlacement` acceptance, `promote`, create/delete, tell rejection, mailbox full, flush/ask timeout, replica lag warning. Do not emit payload bytes or actor state. Do the peer/placement/failover paths first, then replication/data paths; run the suite after each half.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `.\mvnw.cmd test -Dtest=TelemetryDomainEventsTest,NodeLogAttributionTest,TransportFailureLogTest,FailureTelemetryTest`
Expected: PASS.

- [ ] **Step 5: Run the full suite**

Run: `.\mvnw.cmd test`
Expected: BUILD SUCCESS, 0 failures, 0 errors.

- [ ] **Step 6: Commit**

```powershell
git add src/main/java/org/openmesh/vm/runtime src/test/java/org/openmesh/vm/runtime
git commit -m "refactor(runtime): log through telemetry and emit domain events"
```

---

### Task 7: CLI watch, process proof, spec and README

**Files:**
- Modify: `src/main/java/org/openmesh/vm/cli/NodeMain.java` (`WATCH <topic>`)
- Modify: `src/test/java/org/openmesh/vm/it/NodeProcess.java` (`awaitLineContaining`)
- Create: `src/test/java/org/openmesh/vm/it/ProcessTelemetryIT.java`
- Modify: `docs/specs/SPEC-openmesh-vm.md` (§3.5 telemetry, §4 logging, §6 structure, §8 acceptance, §11 limitations)
- Modify: `README.md` (host client example)
- Modify: `tasks/plan.md` (verification log)

**Interfaces:**
- Consumes: `TelemetryClient`, `TelemetrySnapshot`, `TelemetryEvent`.
- Produces: CLI `WATCH <topic>` → response `WATCHING <topic>`; each control event prints `EVENT <publisher> <type> key=value ...`; each snapshot prints `SNAPSHOT <nodeId> ...`. `STOP` closes the client.

- [ ] **Step 1: Write the failing process test**

```java
@Test void hostOnOneNodeSeesAnotherNodesDeathEvent() throws Exception {
    // start a, b, c with all peers; c.command("WATCH telemetry.control");
    // await "WATCHING telemetry.control"
    a.kill();
    c.awaitLineContaining("EVENT ", "peer.down", "peer=a");
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `.\mvnw.cmd test -Dtest=ProcessTelemetryIT`
Expected: FAIL — `WATCH` is unknown.

- [ ] **Step 3: Implement the CLI command**

Keep the client in `NodeMain` until STOP/EOF. Print one line per event, sanitizing attribute values (no newlines). `WATCH *` subscribes `telemetry.*`; otherwise the exact topic. Update the usage text.

- [ ] **Step 4: Run the process test**

Run: `.\mvnw.cmd test -Dtest=ProcessTelemetryIT`
Expected: PASS with generous margins; no flaky polling tighter than `TestSupport.WAIT`.

- [ ] **Step 5: Update the spec and README**

Add §3.5 with the facade, three projections, topics, snapshots, client and staleness. Update §4 to say telemetry is the logging facade (JUL remains the formatter). Add `telemetry` to §6, acceptance rows to §8, and the v0.1 limitation (best-effort coverage, no global order). README shows `TelemetryClient.attach(node.bus())`.

- [ ] **Step 6: Run the full suite and record it**

Run: `.\mvnw.cmd test`
Expected: BUILD SUCCESS, 0 failures, 0 errors. Record the command and count in `tasks/plan.md`.

- [ ] **Step 7: Commit**

```powershell
git add src/main/java/org/openmesh/vm/cli src/test/java/org/openmesh/vm/it src/main/java/org/openmesh/vm/runtime src/test/java/org/openmesh/vm/runtime docs/specs/SPEC-openmesh-vm.md README.md tasks/plan.md
git commit -m "docs: document telemetry and prove the cluster client"
```
