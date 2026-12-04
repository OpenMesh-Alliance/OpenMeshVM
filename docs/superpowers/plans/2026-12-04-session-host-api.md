# Session-Host API Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the v0.1 session-host surface to OpenMeshVM: one-reply `ask`, local push endpoints, per-actor state capacity, actor deletion, and ownership notifications.

**Architecture:** Reuse the existing routing, replication, and failover in `OpenMeshNode`. Add two request/reply message pairs (`ASK`/`ASK_REPLY`, `DELETE`/`DELETE_REPLY`), carry `stateCapacity` and a `deleted` tombstone flag in the existing placement/state messages, and bump the handshake to protocol 2. New API lives in `api` (marker interfaces, exceptions, enums) and `runtime` (`NodeListener`, `ActorInfo`, `LocalEndpoint`); the transport stays protocol-only.

**Tech Stack:** Java 21 (`--release 21`), Maven wrapper, JUnit 5, JDK only. No runtime dependencies.

**Spec:** `docs/specs/SPEC-openmesh-vm.md` §12 (semantics) and §3.1 (wire changes).

## Global Constraints

- Runtime dependencies: none. The main tree stays JDK-only.
- Actor state remains off-heap; behavior classes remain stateless.
- Protocol version is **2**. A peer with a different version is rejected before any other frame. All nodes upgrade together; no rolling upgrade.
- Frames stay length-prefixed and capped at `Codec.MAX_BYTES` (16 MiB).
- Tests use real TCP on ephemeral ports. Unit tests do not sleep; integration tests use `TestSupport.await` with generous deadlines.
- Execute on a fresh branch/worktree. The current checkout has unrelated uncommitted socket-layer changes (`ConnectionRegistry.java`, `SocketServer.java`) that must not be mixed into this work.
- Spec first: if a semantic decision changes, update SPEC §12 before code.
- Every task ends with a commit.

## Review Focus

1. **Ask after delete or promotion must fail fast** with `ActorUnavailableException`, never hang until the caller's timeout.
2. **Ask timeout and retry can apply an event twice**; the tests must pin the documented at-least-once contract and the waiter cleanup.
3. **Capacity rounding must travel with the actor**: a replica or migration target that allocates a different class is a bug, not a silent truncation.
4. **Endpoint ids are never reused**: a closed connection's id must not deliver to a later connection.
5. **Tombstones must not lose to stale placements**: a placement with a lower epoch must never overwrite a delete.
6. **A slow listener must not delay heartbeat**: listener callbacks run off the runtime threads with a bounded queue.

---

## File Structure

- `src/main/java/org/openmesh/vm/api/`
  - `Durability.java`, `TellOutcome.java`, `Endpoint.java`, `RequestActor.java`, `Reply.java`, `AskResult.java`
  - `ActorUnavailableException.java`, `AskTimeoutException.java`, `ActorFailedException.java`, `UnreplicatedException.java`
  - `ActorContext.java` (add `sendEndpoint`, keep `send`)
  - `Message.java` (add `expectsReply` flag and `Message.ask` factory)
- `src/main/java/org/openmesh/vm/memory/`
  - `SizeClasses.java` (new), `OffHeapAllocator.java` (unchanged)
- `src/main/java/org/openmesh/vm/runtime/`
  - `OpenMeshNode.java` (API, routing, delete, listeners, inventory)
  - `ActorCell.java` (request dispatch, reply, dispose)
  - `Directory.java`, `Placement.java` (tombstone + capacity)
  - `NodeListener.java`, `ActorInfo.java`, `LocalEndpoint.java`, `PendingReply.java` (new)
- `ReplicaData.java` (state capacity)
  - `StateSnapshot.java` (epoch)
  - `NodeHealth.java` (new counters)
- `src/main/java/org/openmesh/vm/transport/`
  - `WireMessage.java`, `Codec.java`, `TcpTransport.java` (protocol 2, new messages)
- `src/main/java/org/openmesh/vm/cli/NodeMain.java`, `demo/CounterActor.java` (CLI parity)
- Tests under `src/test/java/org/openmesh/vm/...` as named in each task.

---

### Task 1: Protocol 2 wire layout

**Files:**
- Modify: `src/main/java/org/openmesh/vm/transport/WireMessage.java`
- Modify: `src/main/java/org/openmesh/vm/transport/Codec.java`
- Modify: `src/main/java/org/openmesh/vm/transport/TcpTransport.java`
- Test: `src/test/java/org/openmesh/vm/transport/CodecTest.java`
- Test: `src/test/java/org/openmesh/vm/transport/ProtocolVersionTest.java`

**Interfaces:**
- `Codec.PROTOCOL_VERSION = 2`
- `record Hello(String nodeId, int protocolVersion)` with a one-argument convenience constructor defaulting to 2
- `record Ask(ActorId actor, long requestId, byte[] payload)`
- `record AskReply(long requestId, boolean ok, String ownerNode, long epoch, byte[] payload, String error)`
- `record Delete(ActorId actor, long requestId)`
- `record DeleteReply(long requestId, boolean ok, String error)`
- `Placement` wire fields: `actor, nodeId, epoch, durable, type, stateCapacity, deleted`
- `StateSync` and `Transfer` gain `int stateCapacity`
- `QueryReply` gains `long epoch`

- [ ] **Step 1: Extend `CodecTest` with failing round-trips**

Add one test per new message and one per changed layout, exactly:

```java
assertEquals(message, Codec.decode(Codec.encode(message)));
```

Cover `Hello(node, 2)`, `Ask`, `AskReply` (ok and error), `Delete`, `DeleteReply`, `Placement` with `deleted=true`, `StateSync` with capacity, `Transfer` with capacity, and `QueryReply` with epoch.

- [ ] **Step 2: Run it to verify it fails**

Run: `.\mvnw.cmd test -Dtest=CodecTest`
Expected: FAIL — records/fields do not exist.

- [ ] **Step 3: Implement the records, codec, and version gate**

Assign type bytes 19-22. `Hello` writes the version after the node id. `TcpTransport` reads it before accepting any other frame and closes the session with one bounded `WARN` line when it differs from `Codec.PROTOCOL_VERSION`. Keep `WireMessage.Unknown` for unknown type bytes. Add compatibility constructors for the changed records (`Hello`, `Placement`, `StateSync`, `Transfer`, `QueryReply`) so the code compiles before Tasks 2/4/12 update the production call sites; the wire always carries the new fields.

- [ ] **Step 4: Run the codec and version tests**

Run: `.\mvnw.cmd test -Dtest=CodecTest,ProtocolVersionTest`
Expected: PASS. `ProtocolVersionTest` starts one in-JVM node configured with a non-running peer id, connects a raw socket as that peer with protocol version 1, and asserts the socket closes without an `ASK`/`TELL` being processed.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/transport src/test/java/org/openmesh/vm/transport
git commit -m "feat(transport): protocol 2 with ask and delete frames"
```

---

### Task 2: Directory tombstones and placement capacity

**Files:**
- Modify: `src/main/java/org/openmesh/vm/runtime/Placement.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/Directory.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java`
- Test: `src/test/java/org/openmesh/vm/runtime/DirectoryTest.java`
- Test: `src/test/java/org/openmesh/vm/runtime/PlacementTombstoneTest.java`

**Interfaces:**
- `Placement(ActorId actor, String nodeId, long epoch, boolean durable, String type, int stateCapacity, boolean deleted)`
- Five-argument convenience constructor: capacity 1024, `deleted=false`
- `Directory.apply` keeps the `(epoch, nodeId)` rule; a tombstone is an ordinary candidate

- [ ] **Step 1: Write the failing tombstone tests**

```java
directory.apply(new Placement(id, "a", 1, true, "session", 4096, false));
directory.apply(new Placement(id, "a", 2, true, "session", 4096, true));
assertTrue(directory.get(id).orElseThrow().deleted());
directory.apply(new Placement(id, "b", 1, true, "session", 4096, false));
assertTrue(directory.get(id).orElseThrow().deleted()); // stale loses
```

Also assert a re-create candidate with epoch 3 wins and keeps its capacity.

- [ ] **Step 2: Run it to verify it fails**

Run: `.\mvnw.cmd test -Dtest=PlacementTombstoneTest`
Expected: FAIL — no `deleted`/`stateCapacity` fields.

- [ ] **Step 3: Add the fields and update the node's placement handling**

`createActor` reads the existing placement: if absent or `deleted`, use `epoch + 1`; if live, throw. Carry `stateCapacity` into the placement and every `STATE_SYNC`/`TRANSFER` construction, including the `toPlacement`/`placementMessage` broadcast helpers. The five-argument `Placement` constructor is for tests only; production call sites pass both new fields explicitly so a broadcast never drops the capacity or the tombstone flag.

- [ ] **Step 4: Run the directory tests**

Run: `.\mvnw.cmd test -Dtest=DirectoryTest,PlacementTombstoneTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/runtime src/test/java/org/openmesh/vm/runtime/DirectoryTest.java src/test/java/org/openmesh/vm/runtime/PlacementTombstoneTest.java
git commit -m "feat(runtime): tombstone placements carry state capacity"
```

---

### Task 3: Size classes and per-actor capacity

**Files:**
- Create: `src/main/java/org/openmesh/vm/memory/SizeClasses.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java`
- Test: `src/test/java/org/openmesh/vm/memory/SizeClassesTest.java`
- Test: `src/test/java/org/openmesh/vm/runtime/StateCapacityConfigTest.java`

**Interfaces:**
- `public final class SizeClasses`
  - `public static final int MIN = 1024;`
  - `public static final int MAX = 4 * 1024 * 1024;`
  - `public static int capacityFor(int requested)` — rounds up to 1 KiB, 4 KiB, 16 KiB, 64 KiB, 256 KiB, 1 MiB, or 4 MiB; throws below 64 or above `MAX`
- `OpenMeshNode.createActor(ActorId id, String type, boolean durable, int stateCapacity)`
- `Builder.stateCapacity(int)` selects the default class for the three-argument overloads

- [ ] **Step 1: Write the failing rounding test**

```java
assertEquals(1024, SizeClasses.capacityFor(64));
assertEquals(4096, SizeClasses.capacityFor(1025));
assertEquals(4 * 1024 * 1024, SizeClasses.capacityFor(4 * 1024 * 1024));
assertThrows(IllegalArgumentException.class, () -> SizeClasses.capacityFor(63));
```

- [ ] **Step 2: Run it to verify it fails**

Run: `.\mvnw.cmd test -Dtest=SizeClassesTest`
Expected: FAIL — class missing.

- [ ] **Step 3: Implement `SizeClasses` and the allocator map**

Replace the single `OffHeapAllocator` field with `Map<Integer, OffHeapAllocator>`; allocate from the class matching `SizeClasses.capacityFor(requested)`, creating the allocator lazily with `slabSize = max(class, 64 KiB)`. `free` dispatches on `block.capacity()`. Sum `allocatedBlocks` and `slabCount` for health.

- [ ] **Step 4: Run the capacity tests**

Run: `.\mvnw.cmd test -Dtest=SizeClassesTest,StateCapacityConfigTest`
Expected: PASS. `StateCapacityConfigTest` asserts `state.capacity()` is the class size for 100, 5000, and 100_000-byte requests.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/memory/SizeClasses.java src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java src/test/java/org/openmesh/vm/memory/SizeClassesTest.java src/test/java/org/openmesh/vm/runtime/StateCapacityConfigTest.java
git commit -m "feat(memory): size classes and per-actor state capacity"
```

---

### Task 4: Capacity across replication and migration

**Files:**
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/ActorCell.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/ReplicaData.java`
- Test: `src/test/java/org/openmesh/vm/runtime/StateCapacityTest.java`
- Test: `src/test/java/org/openmesh/vm/runtime/StateCapacityMigrationTest.java`

**Interfaces:**
- `StateSync`/`Transfer` carry `stateCapacity`
- `ReplicaData` gains `int stateCapacity` so promotion allocates the same class
- A replica or move target allocates `Placement.stateCapacity()`
- Capacity mismatch throws `IllegalStateException` and is logged; the actor stays on the owner

- [ ] **Step 1: Write the failing replication test**

Create a durable actor with `stateCapacity = 65536` on A; wait for the replica on B; assert B's replica cell capacity is 65536. Move the actor to B; assert B's owner cell capacity is 65536 and A has no cell.

- [ ] **Step 2: Run it to verify it fails**

Run: `.\mvnw.cmd test -Dtest=StateCapacityTest,StateCapacityMigrationTest`
Expected: FAIL — replica/target still use the default class.

- [ ] **Step 3: Thread the capacity through allocation and validation**

`newCell` takes the capacity; `STATE_SYNC` and `TRANSFER` handlers pass `message.stateCapacity()`; store it in `ReplicaData`; if a replica for the actor already exists, reject a sync whose class differs. `promoteOne` allocates the replica's declared capacity.

- [ ] **Step 4: Run the tests**

Run: `.\mvnw.cmd test -Dtest=StateCapacityTest,StateCapacityMigrationTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/runtime src/test/java/org/openmesh/vm/runtime/StateCapacityTest.java src/test/java/org/openmesh/vm/runtime/StateCapacityMigrationTest.java
git commit -m "feat(runtime): carry capacity through replica and migration"
```

---

### Task 5: Local ask/reply

**Files:**
- Create: `src/main/java/org/openmesh/vm/api/RequestActor.java`
- Create: `src/main/java/org/openmesh/vm/api/Reply.java`
- Create: `src/main/java/org/openmesh/vm/api/Durability.java`
- Create: `src/main/java/org/openmesh/vm/api/AskResult.java`
- Create: `src/main/java/org/openmesh/vm/api/ActorUnavailableException.java`
- Create: `src/main/java/org/openmesh/vm/api/AskTimeoutException.java`
- Create: `src/main/java/org/openmesh/vm/api/ActorFailedException.java`
- Create: `src/main/java/org/openmesh/vm/api/UnreplicatedException.java`
- Create: `src/main/java/org/openmesh/vm/runtime/PendingReply.java`
- Modify: `src/main/java/org/openmesh/vm/api/Message.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/ActorCell.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java`
- Test: `src/test/java/org/openmesh/vm/runtime/AskTest.java`
- Test: `src/test/java/org/openmesh/vm/TestActors.java` (add `RequestEchoActor`, `BlockingRequestActor`, `ThrowingRequestActor`, `NonRequestActor`)

**Interfaces:**
- `public interface RequestActor extends Actor { void onRequest(ActorContext ctx, Message msg, Reply reply); }`
- `public interface Reply { void send(byte[] payload); void fail(String code); }`
- `public enum Durability { NONE, REPLICA_ACK }` (`REPLICA_ACK` is wired in Task 7; until then the overload rejects it)
- `public record AskResult(byte[] payload, String ownerNode, long epoch)`
- `public final class ActorFailedException extends RuntimeException { public String code(); }`
- `public byte[] ask(ActorId actor, byte[] payload, Duration timeout)`
- `public byte[] ask(ActorId actor, byte[] payload, Duration timeout, Durability durability)`
- `public AskResult askResult(ActorId actor, byte[] payload, Duration timeout)`
- `public CompletableFuture<byte[]> askAsync(ActorId actor, byte[] payload, Duration timeout)`
- `Message.ask(long id, String sender, byte[] payload)` sets `expectsReply`; `Message.expectsReply()` reads it
- `ActorCell.process` dispatches asks to `RequestActor.onRequest`; a non-`RequestActor` gets `reply.fail("failed")`

- [ ] **Step 1: Write the failing local ask tests**

```java
byte[] first = node.ask(id, bytes(2), Duration.ofSeconds(1));
assertEquals(2, asLong(first));
AskResult result = node.askResult(id, bytes(3), Duration.ofSeconds(1));
assertEquals(5, asLong(result.payload()));
assertEquals("a", result.ownerNode());
assertEquals(1, result.epoch());
```

Also assert: a blocking actor with a 50 ms ask timeout throws `AskTimeoutException`; a throwing actor throws `ActorFailedException`; a plain `Actor` throws `ActorFailedException`; a twice-replying actor returns the first reply and does not wedge.

- [ ] **Step 2: Run it to verify it fails**

Run: `.\mvnw.cmd test -Dtest=AskTest`
Expected: FAIL — `ask` and `RequestActor` do not exist.

- [ ] **Step 3: Implement the local waiter and reply path**

For a local owner, create `Message.ask(requestId, nodeId, payload)`, register `CompletableFuture<AskResult>` under `requestId`, enqueue with `cell.offer`, and wait with the caller's deadline. Fill `ownerNode`/`epoch` from `placement(actor)`; `ask` delegates to `askResult(...).payload()`. `Reply` completes the future once; `fail` completes exceptionally with `ActorFailedException` carrying the bounded code (unknown codes map to `failed`). Remove the waiter on timeout and increment a local ask-timeout counter (exposed in Task 9). `ActorCell` catches a throwable from `onRequest` and calls `reply.fail("failed")` only if the reply was not already sent. Filter messages with `expectsReply()` out of every mailbox snapshot (`freezeAndDrain`, `snapshot`, and the late-mailbox push path): a queued ask is owner-local and is lost on failover.

- [ ] **Step 4: Run the test**

Run: `.\mvnw.cmd test -Dtest=AskTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/api src/main/java/org/openmesh/vm/runtime src/test/java/org/openmesh/vm/runtime/AskTest.java src/test/java/org/openmesh/vm/TestActors.java
git commit -m "feat(runtime): local ask with typed failures"
```

---

### Task 6: Remote ask

**Files:**
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java`
- Modify: `src/main/java/org/openmesh/vm/transport/TcpTransport.java`
- Test: `src/test/java/org/openmesh/vm/runtime/AskRemoteTest.java`

**Interfaces:**
- `ASK` routed to the owner like `TELL`, with retry until the caller's deadline
- `ASK_REPLY` maps `ok=false` codes to `ActorUnavailableException("gone")` or `ActorFailedException("failed")`
- A local `ask` uses the same waiter map; `Message.sender` decides whether the reply is local or on the wire
- The owner caches a completed reply by `(requester, requestId)` for `callTimeout`, bounded by `maxPendingTells` entries and `maxPendingTellBytes` bytes; a retransmitted `ASK` returns the cache instead of applying twice

- [ ] **Step 1: Write the failing remote test**

Two nodes, actor on A. `b.ask(id, bytes(7), Duration.ofSeconds(2))` returns 7. After `a.crash()`, a queued ask fails rather than hanging forever; an ask to an unknown id throws `ActorUnavailableException`. A duplicated `ASK` with the same requester and request id returns the cached reply and advances the actor once.

- [ ] **Step 2: Run it to verify it fails**

Run: `.\mvnw.cmd test -Dtest=AskRemoteTest`
Expected: FAIL — `ASK` is decoded but not routed.

- [ ] **Step 3: Implement routing and reply mapping**

On `ASK` receive: check the reply cache first; on a miss, resolve the local cell, create `Message.ask(requestId, requesterNode, payload)`, enqueue, and cache the completed reply for `callTimeout` (bounded by `maxPendingTells` entries and `maxPendingTellBytes` bytes). The reply sink sends `ASK_REPLY` to `message.sender()` with the current owner and epoch; if the cell is absent, reply `ok=false, error="gone"`. Validate that an error code is 1-32 ASCII characters and map anything else to `failed`. On `ASK_REPLY`, complete the waiter with `AskResult(payload, ownerNode, epoch)` and remove it. Retry the `ASK` on the same backoff schedule as `TELL`.

- [ ] **Step 4: Run the tests**

Run: `.\mvnw.cmd test -Dtest=AskTest,AskRemoteTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/runtime src/main/java/org/openmesh/vm/transport src/test/java/org/openmesh/vm/runtime/AskRemoteTest.java
git commit -m "feat(runtime): remote ask with retry and typed replies"
```

---

### Task 7: Durable ask

**Files:**
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java`
- Test: `src/test/java/org/openmesh/vm/runtime/AskDurableTest.java`

**Interfaces:**
- `ask(actor, payload, timeout, Durability.REPLICA_ACK)` = ask, then `flush(actor, remaining)`; return only after the flush acknowledges
- Volatile actor or durable actor without a live replica → `UnreplicatedException`
- A failed/timed-out flush → `AskTimeoutException` or `UnreplicatedException`, never a success

- [ ] **Step 1: Write the failing durability test**

Create a durable actor with a replica, `ask(..., REPLICA_ACK)`, crash the owner, wait for promotion, and assert the next ask sees the value. Create a volatile actor and assert `UnreplicatedException`. Queue an ask behind a blocking message, flush, and assert the replicated mailbox does not contain the ask.

- [ ] **Step 2: Run it to verify it fails**

Run: `.\mvnw.cmd test -Dtest=AskDurableTest`
Expected: FAIL — the overload ignores the durability.

- [ ] **Step 3: Implement ask + flush under one deadline**

After the reply bytes arrive, check `placement(actor).durable()`; call `flush(actor, remaining)`; map its failure to `UnreplicatedException`/`AskTimeoutException`. Do not return the bytes when the flush fails.

- [ ] **Step 4: Run the test**

Run: `.\mvnw.cmd test -Dtest=AskDurableTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/runtime src/test/java/org/openmesh/vm/runtime/AskDurableTest.java
git commit -m "feat(runtime): durable ask acknowledges the replica"
```

---

### Task 8: Local push endpoints

**Files:**
- Create: `src/main/java/org/openmesh/vm/api/Endpoint.java`
- Create: `src/main/java/org/openmesh/vm/runtime/LocalEndpoint.java`
- Modify: `src/main/java/org/openmesh/vm/api/ActorContext.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java`
- Test: `src/test/java/org/openmesh/vm/runtime/EndpointTest.java`

**Interfaces:**
- `@FunctionalInterface public interface Endpoint { boolean deliver(byte[] payload); }`
- `public final class LocalEndpoint implements AutoCloseable { public long id(); public void close(); }`
- `public LocalEndpoint openEndpoint(Endpoint sink)`
- `public boolean ActorContext.sendEndpoint(long endpointId, byte[] payload)`
- Ids are monotonic and never reused

- [ ] **Step 1: Write the failing endpoint test**

Register a sink that records payloads. An actor sends `sendEndpoint(id, bytes)`; assert delivery. Close the endpoint; assert `sendEndpoint` returns false and the sink is not called. Open a second endpoint; assert its id is greater than the closed one.

- [ ] **Step 2: Run it to verify it fails**

Run: `.\mvnw.cmd test -Dtest=EndpointTest`
Expected: FAIL — endpoint API missing.

- [ ] **Step 3: Implement the registry and context hook**

Keep `ConcurrentHashMap<Long, Endpoint>` and an `AtomicLong`; `openEndpoint` allocates and registers; `close` removes. `ActorContext` gets an `EndpointSink` constructor parameter and `sendEndpoint` delegates. Increment a local endpoint-drop counter; Task 9 exposes it in `NodeHealth`.

- [ ] **Step 4: Run the test**

Run: `.\mvnw.cmd test -Dtest=EndpointTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/api src/main/java/org/openmesh/vm/runtime src/test/java/org/openmesh/vm/runtime/EndpointTest.java
git commit -m "feat(runtime): node-local push endpoints"
```

---

### Task 9: Tell outcome and health counters

**Files:**
- Create: `src/main/java/org/openmesh/vm/api/TellOutcome.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/ActorCell.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/NodeHealth.java`
- Test: `src/test/java/org/openmesh/vm/runtime/TellOutcomeTest.java`
- Test: `src/test/java/org/openmesh/vm/runtime/MailboxBoundTest.java` (extend)

**Interfaces:**
- `public enum TellOutcome { QUEUED, MAILBOX_FULL, UNKNOWN_ACTOR }`
- `public TellOutcome tell(ActorId actor, byte[] payload)`
- Cross-node tell returns `QUEUED` after routing; a local full mailbox returns `MAILBOX_FULL`; a locally unknown id returns `UNKNOWN_ACTOR`
- The return-type change is source-compatible for callers that ignore it but binary-incompatible; recompile every consumer
- `NodeHealth` adds `mailboxRejected`, `endpointDropped`, `askTimeouts`, `tombstones`

- [ ] **Step 1: Write the failing outcome test**

A local actor with `maxMailboxSize(1)` and a blocking behavior: the first tell is `QUEUED`, the second is `MAILBOX_FULL`, and `health().mailboxRejected()` is 1. An unknown id returns `UNKNOWN_ACTOR`.

- [ ] **Step 2: Run it to verify it fails**

Run: `.\mvnw.cmd test -Dtest=TellOutcomeTest`
Expected: FAIL — `tell` returns void.

- [ ] **Step 3: Return the outcome and count drops**

Make `routeTell` return `TellOutcome`; return `cell.offer` failures as `MAILBOX_FULL` only when `cell.isFull(...)`, otherwise `QUEUED` (deferred for a move). Increment the counters at the existing drop sites; `tombstones` stays 0 until Task 10 wires the directory count. Update `NodeHealth` construction and all affected tests.

- [ ] **Step 4: Run the tests**

Run: `.\mvnw.cmd test -Dtest=TellOutcomeTest,MailboxBoundTest,HealthSnapshotTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/api/TellOutcome.java src/main/java/org/openmesh/vm/runtime src/test/java/org/openmesh/vm/runtime/TellOutcomeTest.java src/test/java/org/openmesh/vm/runtime/MailboxBoundTest.java
git commit -m "feat(runtime): report tell backpressure"
```

---

### Task 10: Local deletion

**Files:**
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/ActorCell.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/Directory.java`
- Test: `src/test/java/org/openmesh/vm/runtime/DeleteTest.java`
- Test: `src/test/java/org/openmesh/vm/runtime/TombstoneGcTest.java`

**Interfaces:**
- `public boolean deleteActor(ActorId actor, Duration timeout)`
- Local delete: freeze, drop mailbox, remove cell, `cell.dispose()`, apply tombstone `(epoch + 1, deleted = true, stateCapacity preserved)`, broadcast, fire `onActorRemoved`
- Idempotent: unknown or already-deleted → `false`
- `ask` against a tombstoned placement → `ActorUnavailableException`
- `Builder.directoryTombstoneTtl(Duration)` (default 10 minutes)
- `Directory` takes a `LongSupplier nowNanos` (default `System::nanoTime`) so the TTL test is deterministic
- `Directory.apply` records the deletion time when a tombstone wins and clears it when a live placement wins
- `Directory.gcTombstones(long ttlNanos)` removes only deleted entries older than the TTL

- [ ] **Step 1: Write the failing deletion and TTL tests**

Create with capacity 4096; record `allocatedBlocks()`; delete; assert `allocatedBlocks()` decreased by one, `placement(id).deleted()` is true, `localActors()` is empty, a second delete returns false, and `createActor` with the same id succeeds with epoch 3 (one above the tombstone) and zero state.

`TombstoneGcTest`: inject a fake clock, delete an actor, advance the clock past the TTL, run `gcTombstones`, and assert the placement is gone; a live placement survives.

- [ ] **Step 2: Run them to verify they fail**

Run: `.\mvnw.cmd test -Dtest=DeleteTest,TombstoneGcTest`
Expected: FAIL — `deleteActor` and the TTL builder are missing.

- [ ] **Step 3: Implement the local path and the GC tick**

Use the existing freeze/dispose path from a failed move. Record the deletion time in `Directory` when a tombstone wins, clear it when a live placement wins, and run `gcTombstones` from the existing directory-sync tick. Apply the tombstone through `Directory.apply` and broadcast it. Expose `Directory.tombstoneCount()` as `NodeHealth.tombstones`. Update `ask`/`tell` resolution to treat a tombstone as `ActorUnavailableException`/`UNKNOWN_ACTOR`. Pending asks in the dropped mailbox are not answered; the caller times out.

- [ ] **Step 4: Run the tests**

Run: `.\mvnw.cmd test -Dtest=DeleteTest,TombstoneGcTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/runtime src/test/java/org/openmesh/vm/runtime/DeleteTest.java src/test/java/org/openmesh/vm/runtime/TombstoneGcTest.java
git commit -m "feat(runtime): delete actors with expiring tombstones"
```

---

### Task 11: Remote deletion and replica cleanup

**Files:**
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java`
- Test: `src/test/java/org/openmesh/vm/runtime/DeleteRemoteTest.java`

**Interfaces:**
- `DELETE` routed to the owner; `DELETE_REPLY(ok, error)` maps to the boolean result
- A replica node drops its replica when a deleted placement wins
- A tombstone with a higher epoch closes a stale local cell (defensive)

- [ ] **Step 1: Write the failing remote test**

Actor on A, replica on B. `b.deleteActor(id)` returns true; `a.localActors()` is empty; B has no replica; `b.placement(id).deleted()` is true; `b.createActor(id, "session", true, 4096)` succeeds with epoch 3. Also apply a winning tombstone to a node that still holds a replica and assert `promoteReplicas` drops it instead of promoting.

- [ ] **Step 2: Run it to verify it fails**

Run: `.\mvnw.cmd test -Dtest=DeleteRemoteTest`
Expected: FAIL — `DELETE` is not routed.

- [ ] **Step 3: Implement routing and tombstone handling**

Route like `FLUSH`: local owner → local delete; otherwise send `DELETE` and wait for `DELETE_REPLY`. On any node, a winning `deleted` placement removes a held replica and calls `dispose()`; if a local cell's epoch is lower, close and dispose it. `promoteOne` refuses to promote a replica whose directory entry is a winning tombstone and drops it instead. Idempotent unknown ids return `ok=true` with `false` on the API.

- [ ] **Step 4: Run the tests**

Run: `.\mvnw.cmd test -Dtest=DeleteTest,DeleteRemoteTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/runtime src/test/java/org/openmesh/vm/runtime/DeleteRemoteTest.java
git commit -m "feat(runtime): remote delete and replica cleanup"
```

---

### Task 12: Ownership listeners and inventory

**Files:**
- Create: `src/main/java/org/openmesh/vm/runtime/NodeListener.java`
- Create: `src/main/java/org/openmesh/vm/runtime/ActorInfo.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/StateSnapshot.java`
- Test: `src/test/java/org/openmesh/vm/runtime/NodeListenerTest.java`
- Test: `src/test/java/org/openmesh/vm/runtime/ActorInventoryTest.java`

**Interfaces:**
- `public interface NodeListener` with the five default callbacks from SPEC §12.5
- `public AutoCloseable addListener(NodeListener listener)`
- `public record ActorInfo(ActorId actor, String type, boolean durable, long version, int mailboxDepth, String replicaNode, long epoch, int capacity)`
- `public List<ActorInfo> localActors()`, `public Optional<ActorInfo> localActor(ActorId id)`
- `StateSnapshot` gains `long epoch()`

- [ ] **Step 1: Write the failing listener tests**

Create → `onPlacement`; delete → `onActorRemoved`; crash the peer in-JVM → `onPromotion` and `onPeerDown`; start a late peer → `onPeerUp`; close the listener handle → no further callbacks; a listener that throws does not stop the next callback; a listener that blocks 300 ms does not delay heartbeat (`isAlive` stays true).

- [ ] **Step 2: Run it to verify it fails**

Run: `.\mvnw.cmd test -Dtest=NodeListenerTest`
Expected: FAIL — no listener API.

- [ ] **Step 3: Implement the dispatcher and inventory**

One daemon dispatcher thread with a bounded queue (1024) and a drop counter; callbacks never run under a runtime lock. Fire `onPlacement` from every directory-changing path (`createActor`, inbound placement, promotion, move), `onPromotion` from `promoteOne`, `onActorRemoved` from delete, and peer events from the failure detector. Build `ActorInfo` from `cells`; add `epoch` to `StateSnapshot` and `QueryReply`.

- [ ] **Step 4: Run the tests**

Run: `.\mvnw.cmd test -Dtest=NodeListenerTest,ActorInventoryTest,HealthSnapshotTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src/main/java/org/openmesh/vm/runtime src/test/java/org/openmesh/vm/runtime/NodeListenerTest.java src/test/java/org/openmesh/vm/runtime/ActorInventoryTest.java
git commit -m "feat(runtime): ownership listeners and actor inventory"
```

---

### Task 13: CLI parity, process acceptance, docs

**Files:**
- Modify: `src/main/java/org/openmesh/vm/cli/NodeMain.java`
- Modify: `src/main/java/org/openmesh/vm/demo/CounterActor.java`
- Test: `src/test/java/org/openmesh/vm/cli/NodeMainCommandTest.java`
- Create: `src/test/java/org/openmesh/vm/it/SessionFailoverIT.java`
- Modify: `README.md`
- Modify: `tasks/plan.md` (verification log)
- Modify: `docs/specs/SPEC-openmesh-vm.md` only if the implementation exposed a semantic gap

**Interfaces:**
- CLI: `CREATE <id> durable|volatile [capacity]`, `ASK <id>`, `DELETE <id>`; `ASK` prints `ASK <long>`
- `CounterActor implements RequestActor`; an empty-payload ask replies with the current value
- Process test: create durable with capacity, ask, tell, ask, flush, kill A, ask on B, tell, ask, delete

- [ ] **Step 1: Write the failing CLI and process tests**

`NodeMainCommandTest` asserts `CREATE s durable 16384`, `ASK s`, and `DELETE s` are accepted and produce `ASK 0` / `DELETE ok`. `SessionFailoverIT` drives two real JVMs with `destroyForcibly()` on A and asserts the post-kill `ASK` returns the flushed value.

- [ ] **Step 2: Run them to verify they fail**

Run: `.\mvnw.cmd test -Dtest=NodeMainCommandTest,SessionFailoverIT`
Expected: FAIL — commands unknown.

- [ ] **Step 3: Implement CLI parsing and the demo reply**

Parse the optional capacity, call `createActor(id, type, durable, capacity)`, `ask(id, new byte[0], callTimeout)`, and `deleteActor(id, callTimeout)`. Keep the existing output contract.

- [ ] **Step 4: Run the full suite**

Run: `.\mvnw.cmd test`
Expected: PASS, including `ProcessFailoverIT` and `SessionFailoverIT`.

- [ ] **Step 5: Update README and the verification log, then commit**

Add an embedding snippet for `ask`/`Reply`, capacity, endpoints, and delete; document the session-host limitations (at-least-once ask, no quorum, no store). Record the exact full-suite command and result in `tasks/plan.md`.

```powershell
git add README.md tasks/plan.md src/main/java/org/openmesh/vm/cli src/main/java/org/openmesh/vm/demo src/test/java/org/openmesh/vm/cli src/test/java/org/openmesh/vm/it
git commit -m "feat(v0.1): session-host API end to end"
```

---

## Self-Review Notes

- Spec coverage: §12.1 Tasks 5-7; §12.2 Task 8; §12.3 Tasks 3-4; §12.4 Tasks 10-11; §12.5 Task 12; §12.6 Task 9; §12.7 Task 12 (inventory) and Task 13 (drain documented); §12.8 deferred, no task.
- Wire compatibility: Task 1 is the only place that changes frame layout; every later task uses those messages.
- Type consistency: `Reply.send/fail`, `TellOutcome`, `Durability`, `LocalEndpoint.id()`, and `ActorInfo` are defined once and referenced by name in later tasks.
- Deferred on purpose: durable timers, clustered store, watch/subscribe, quorum, incremental replication, TLS/auth.
- Consumption: the web host builds against `0.1.0-SNAPSHOT` via `.\mvnw.cmd install`; publishing a versioned artifact is a separate CI/release task, not part of this plan.
