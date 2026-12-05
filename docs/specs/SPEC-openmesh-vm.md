# Spec: OpenMeshVM v0

Status: v0 approved by the active session objective (2026-11-30); §12 and the wire changes are proposed 2026-12-04. Any change to this spec must be made here first.

Related intent: [`docs/intent/openmesh-vm.md`](../intent/openmesh-vm.md)

## 1. Objective

OpenMeshVM is a Java runtime for distributed actors. It must make three things true:

1. An actor's mutable state lives in **off-heap memory** owned by the runtime, never in a Java object graph. State is a contiguous byte region with an explicit layout; it can be exported as `byte[]` and imported losslessly.
2. Actors are **location transparent**. A caller addresses an actor by id; the runtime routes the message to whichever node currently owns it.
3. An actor can be **moved** to another node, and a **durable** actor survives the abrupt death of its owner node by being promoted on a replica node, with the last acknowledged replicated state.

v0.1 (proposed 2026-12-04) adds the session-host surface in §12: request/reply, local push
endpoints, per-actor state capacity, deletion, and ownership notifications. It does not change
the three guarantees above.

The first user is the author. The product target is a platform third parties build on, so the public API and wire format must be documented, versioned, and free of accidental heap-state leaks.

### Non-goals for v0

- Disk persistence, event sourcing, snapshots on stable storage.
- Exactly-once delivery, transactions, distributed locks.
- Split-brain prevention / quorum consensus (v0 uses best-effort failure detection).
- Hot code reload, actor code upgrade.
- Multi-tenancy, authentication, authorization, TLS.
- Cross-language actors.
- Rebalancing beyond an explicit `move` command.
- Automatic replica re-placement when nodes join.
- Cluster-wide create-if-absent: a partitioned owner can still create a second cell.
- A watchable or pub/sub CRDT store; the clustered store is opt-in and has no change feed.
- Durable timers; the host application schedules and re-arms them.

## 2. Semantics

### 2.1 Actor model

- An actor is identified by a cluster-unique `ActorId` (string, e.g. `counter-1`).
- An actor has **behavior** (stateless Java object implementing `Actor`) and **state** (off-heap bytes).
- Behaviors MUST NOT keep mutable state in Java fields. All mutable state is read and written through `ActorState` inside `onMessage` (or `onRequest`, §12.1).
- Each actor processes one message at a time. Messages for the same actor are processed in enqueue order.
- An uncaught exception from `onMessage` or `onRequest` is logged and the message is dropped; the actor stays alive. (Supervision trees are a later project.)

### 2.2 State

- Every actor owns a fixed-capacity off-heap block (`state.capacity()`, default 1024 bytes).
- The block is allocated by the project's own slab allocator from direct `ByteBuffer` slabs. No `java.lang.foreign.Arena`, no `Unsafe`, no third-party allocator.
- State is opaque to the runtime. Codecs are the actor author's responsibility; `ActorState` exposes primitives and byte-array access with bounds checks.
- Serialization for transport is an exact copy of the block's used region (`0..size()`), with `size` tracked explicitly.

### 2.3 Durability and replication

- Durability is **opt-in per actor** at creation time.
- A durable actor gets one replica on another live node, chosen deterministically by rendezvous hashing over the actor id.
- Replication is **asynchronous** and coalesced:
  - Continuous replication is **coalesced**: after processing, the owner marks the actor dirty; a tick (default 50 ms) sends `(version, state bytes, empty mailbox)` once the mailbox has drained, and never copies a non-empty mailbox.
  - The **mailbox** is shipped in full on the initial sync, on `flush`, and on migration. It is not re-sent every tick, so a draining backlog does not amplify replication.
  - The replica stores state when its version is newer; a snapshot from a different owner/epoch replaces the old replica even at the same version. It replies `STATE_ACK(version)`.
  - A sync carries the owner, epoch, durability, and type, so a replica can repair a missed placement broadcast.
- `flush(actorId)` sends state **plus the current mailbox** and completes when the replica acknowledges that snapshot. It is the only state+mailbox durability barrier. A durable actor without a live replica cannot be flushed: the call fails with `IllegalStateException` locally and the owner answers a remote `FLUSH` with `ok = false`. The waiter honours the caller's explicit timeout; a remote `FLUSH` carries no deadline, so the owner applies its `callTimeout` and the requester's own timeout bounds its wait.
- On owner death the replica promotes with the last acknowledged state and mailbox. Messages enqueued after the last flush are not covered by that barrier and may be lost; they are never replayed on top of a newer state.
- Durability is **best effort**. State and mailbox changes after the last acknowledged `flush` can be lost. This is a deliberate v0 trade-off.

### 2.4 Migration

- `move(actorId, targetNode)` is an explicit command, initiated on any node and routed to the owner.
- Protocol: freeze the actor, snapshot state and mailbox, send `TRANSFER`, wait for `TRANSFER_ACK`, flush messages that arrived during the freeze with `MAILBOX_PUSH`, drop the local actor, announce the new placement with `epoch + 1`.
- `MAILBOX_PUSH` is retried with exponential backoff until `MAILBOX_PUSH_ACK` or the call deadline, so a lost ack does not re-encode the whole late mailbox on every tick. Each push carries a `pushId` that the ack echoes; a late ack for a previous push cannot acknowledge or discard the messages of a newer one.
- Migration MUST preserve the state byte-for-byte, including the used length. The actor resumes on the target and continues processing.
- During a freeze, incoming messages are still enqueued (not rejected) and are pushed to the target after the transfer — unless the configured mailbox bound is reached. At the bound the message is rejected and logged at `WARN`; this is the same backpressure contract as a running actor.
- Migration fails cleanly if the target is unknown, dead, or the actor is not found. The actor stays on the owner.

### 2.5 Delivery

- `tell` is fire-and-forget from the caller's perspective. The runtime retries **while an owner is reachable**:
  - Every cross-node `TELL` carries a message id and its sender; the receiver acknowledges after enqueueing.
  - A payload that cannot fit a `TELL` frame is rejected immediately with `IllegalArgumentException`; a local encode failure drops only that frame and never closes a healthy session.
  - The sender retries unacknowledged messages with exponential backoff (starting at 200 ms, doubling, capped at 1 s) until the default 5 s deadline, re-resolving the owner each time.
  - The receiver deduplicates best effort by `(sender, messageId)`. Duplicates are allowed by the contract.
- Continuous replication is state-only. The mailbox reaches a replica on the initial sync, on `flush`, and on migration. Each replication tick sends the new state with an empty mailbox, which discards the replica's previously flushed mailbox; a message acknowledged by an owner that dies before the next `flush` can therefore be lost, but is never replayed on top of newer state. `flush` sends state plus the current mailbox but does not drain or process pending messages.
- Local `tell` enqueues directly. If the owner cell is closing during a move, the message is kept pending and retried against the new owner instead of being dropped.
- Messages sent to an unknown actor are dropped after resolution fails; callers can use `query`/`flush` to observe state.

### 2.6 Failure detection

- Nodes exchange heartbeats every 200 ms (configurable).
- A peer that has not been heard from for `failureTimeout` (default 1500 ms) is marked dead once.
- On death, every locally held replica whose owner is the dead node is promoted.
- v0 has no quorum: a partitioned but alive owner can continue writing, and promotion can create two owners. This is documented, not solved.
- A node that is stopped gracefully announces `LEAVE` carrying its incarnation; peers treat it as dead immediately and record the incarnation as a tombstone. A later heartbeat for that peer is admitted only when its incarnation is strictly newer than the tombstone, so a delayed `LEAVE` from a stopped process cannot exclude the restarted one.
- A heartbeat with a higher incarnation than the one already recorded means the peer restarted, even if it was never marked dead (a restart faster than `failureTimeout`). The surviving peers then reconcile: replicas of that peer's actors are promoted, durable actors it held a replica for send a fresh full snapshot, and the restarted node receives the current directory.

### 2.7 Cluster membership

- Static membership for v0: every node is started with its own id/port and the full peer list.
- Node ids are stable strings, 1-128 characters, without control characters. Ports may be ephemeral (useful for tests), but peers need the real port, so process-level tests pick free ports up front. A rejected handshake identity is never logged verbatim: it is validated first and rendered bounded and single-line.
- Placement directory is replicated by broadcast; conflicts are resolved by `(epoch, nodeId)` with the higher epoch winning.
- On first contact a node bootstraps the peer from a directory snapshot in paced chunks. It defers while the outbound queue is under pressure instead of dropping placements beyond the queue bound. The periodic path re-sends the directory only when it changed since that peer's last completed snapshot, at most once per `directorySyncInterval` (default 10 s), so a placement lost to a transient write failure converges and an idle directory produces no traffic. The event-driven path is separate: one full snapshot is sent when a new session is registered (a reconnect may have missed frames whose directory version did not change) and when a peer rejoins after a restart or `LEAVE`. A newer snapshot supersedes an in-flight one.

## 3. Architecture

```
┌───────────────────────────── OpenMeshNode ─────────────────────────────┐
│  public API: create / tell / move / query / flush / registerActorType  │
│                                                                        │
│  Directory (actorId → Placement{node, epoch, durable, type})           │
│  ActorCell (behavior, OffHeap state, mailbox, version, lock)           │
│  Scheduler (per-actor serialized execution on a shared executor)       │
│  Replicator (dirty actors → state-only STATE_SYNC every tick)                     │
│  FailureDetector (heartbeats, timeouts, promotion)                     │
│  PendingTells (retry until TELL_ACK, re-resolve owner)                 │
└───────────────┬────────────────────────────────────────────────────────┘
                │  WireMessage codec (length-prefixed frames)
        ┌───────┴────────┐
   TcpTransport      (tests) direct localhost sockets
```

The boxes are responsibilities, not classes. For v0 they all live in `OpenMeshNode` (about 2,600 lines); the class stays a single unit until it passes roughly 3,000 lines or a second project needs its replication/failure-detection pieces. Splitting those two into package-private collaborators is the first structural step when that boundary is reached. `ActorCell` owns per-actor state and locks; `Directory` owns placement convergence.

### 3.1 Wire protocol

One frame = `int length` + payload. The first frame on every connection is `HELLO(nodeId, protocolVersion)`. Payload starts with a message type byte. All strings are `int length + UTF-8`; byte arrays are `int length + bytes`.

Message types:

| Byte | Type | Fields | Direction |
|---|---|---|---|
| 1 | `HELLO` | nodeId, protocolVersion | connect |
| 2 | `HEARTBEAT` | nodeId, incarnation | broadcast |
| 3 | `LEAVE` | nodeId, incarnation | broadcast |
| 4 | `PLACEMENT` | actorId, nodeId, epoch, durable, type, stateCapacity, deleted | broadcast |
| 5 | `TELL` | actorId, messageId, payload | sender → owner |
| 6 | `TELL_ACK` | actorId, messageId | owner → sender |
| 7 | `STATE_SYNC` | actorId, ownerNode, epoch, durable, type, stateCapacity, version, mailboxIncluded, mailboxVersion, stateBytes, mailbox, snapshotId | owner → replica |
| 8 | `STATE_ACK` | actorId, version, snapshotId | replica → owner |
| 9 | `TRANSFER` | actorId, epoch, durable, type, stateCapacity, version, stateBytes, mailbox | owner → target |
| 10 | `TRANSFER_ACK` | actorId, epoch | target → owner |
| 11 | `MAILBOX_PUSH` | actorId, epoch, pushId, mailbox | owner → target |
| 12 | `MOVE` | actorId, targetNode, requestId | any → owner |
| 13 | `MOVE_REPLY` | requestId, ok, error | owner → requester |
| 14 | `QUERY` | actorId, requestId | any → owner |
| 15 | `QUERY_REPLY` | requestId, found, actorId, ownerNode, epoch, version, stateBytes, mailboxSize | owner → requester |
| 16 | `FLUSH` | actorId, requestId | any → owner |
| 17 | `FLUSH_REPLY` | requestId, ok, version, error | owner → requester |
| 18 | `MAILBOX_PUSH_ACK` | actorId, epoch, pushId | target → owner |
| 19 | `ASK` | actorId, requestId, payload | any → owner |
| 20 | `ASK_REPLY` | requestId, ok, ownerNode, epoch, payload, error | owner → requester |
| 21 | `DELETE` | actorId, requestId | any → owner |
| 22 | `DELETE_REPLY` | requestId, ok, error | owner → requester |
| 23 | `STORE_HELLO` | nodeId, storeEpoch, replicaFactor, shardCount, codecIds | connect |
| 24 | `STORE_OP` | opId, key, opcode, delta | coordinator → replica |
| 25 | `STORE_OP_ACK` | key, opId, ok, error | replica → coordinator |
| 26 | `STORE_READ` | key, requestId, mode | requester → replica |
| 27 | `STORE_READ_REPLY` | requestId, found, type, typeHlc, state, versions, deadline | replica → requester |
| 28 | `STORE_READ_BATCH` | requestId, mode, keys, maxBytes | requester → replica |
| 29 | `STORE_READ_BATCH_REPLY` | requestId, entries, truncated | replica → requester |
| 30 | `STORE_SHARD_DIGEST` | syncId, rootHash, shardHashes | replica → replica |
| 31 | `STORE_KEY_DIGEST` | syncId, shard, cursor, entries | replica → replica |
| 32 | `STORE_STATE` | syncId, key, type, typeHlc, state, versions, deadline | replica → replica |
| 33 | `STORE_STATE_ACK` | syncId, key, versions | replica → replica |
| 34 | `STORE_RANGE_SYNC` | syncId, reason, shardFrom, shardCount, phase, entries | donor → returning node |
| 35 | `STORE_RANGE_SYNC_ACK` | syncId, shardFrom, shardCount, phase | returning node → donor |
| 36–39 | reserved | cluster event bus and telemetry (`docs/superpowers/specs/2026-12-05-bus-and-telemetry-design.md`) | — |
| 40 | `HEALTH_REQUEST` | requestId, nodeId | any → member |
| 41 | `HEALTH_REPLY` | requestId, ok, nodeId, error, health? | member → requester |

A `HEALTH_REPLY` carries a health snapshot only when `ok`; a failed probe carries `error` and no
health. The snapshot is, in order: nodeId, started, closed, localActors, heldReplicas,
unreplicatedDurableActors, peers, alivePeers, deadPeers, deadPeerIds (`int count` then each peer
id), oldestDeadPeerAgeMillis, pendingTells, oldestPendingTellAgeMillis, pendingPushes, pendingMoves,
directoryEntries, pendingFlushes, oldestPendingFlushAgeMillis, unsyncedMailboxes,
replicationLagActors, mailboxDepth, outboundQueueDepth, droppedFrames, inboundDroppedFrames,
inboundRejections, acceptFailures, outboundQueuedBytes, pendingRepairs,
oldestPendingRepairAgeMillis, allocatedBlocks, slabCount, mailboxRejected, endpointDropped,
askTimeouts, tombstones, store. `store` is a presence byte followed by keys, bytes, shards,
readyShards, syncShards, replicas, deltasOut, deltasDropped, hints, hintBytes, repairs,
repairAgeMillis, digestBytes, collections, indexBytes, sweeps, liveNodes; the byte is 0 when the
store is disabled. Node and peer ids are limited to 255 UTF-8 bytes, and a reply carries at most
1024 dead peer ids; both bounds are enforced when encoding and when decoding, so a value beyond
either bound is rejected before allocation.

A mailbox is encoded as `int count`, then per message: `long messageId`, `string sender`, `bytes payload`. Ask messages are owner-local and are never encoded into a mailbox snapshot (§12.1). Sender ids are limited to 128 characters and their UTF-8 bytes count toward the mailbox byte budget alongside the payload, both for a live mailbox and for a stored replica. Continuous replication is skipped while the mailbox is non-empty, so it cannot erase a flushed mailbox; once the mailbox drains, the owner sends the new state with an empty mailbox. A `STATE_SYNC` with `mailboxIncluded = false` keeps the replica's existing mailbox, and the replica ignores it when the mailbox version does not match. Every state sync carries a unique `snapshotId`, echoed by `STATE_ACK`; a flush completes only when the ack names the snapshot that included its mailbox.

Unknown message types decode to an internal `Unknown` marker, are logged at `DEBUG`, and the frame is skipped; the connection stays open (forward compatibility). Encoding an unknown type is rejected.

There are 37 message types in v0.1, as listed above. Types 23-35 belong to the optional
cluster store plane (`Builder.store(StoreOptions)`), types 36-39 are reserved for the cluster
event bus and telemetry, and types 40-41 report remote health.

`HELLO` carries protocol version 3. The handshake fails and the session is closed when the
versions differ; v0.1 has no rolling upgrade. Unknown message types are still skipped for
forward compatibility, but a version mismatch is rejected before any other frame. Version 3
bumps the wire version once for the reserved bus/telemetry frames and the health frames; the
existing frames are unchanged.

`PLACEMENT` is accepted from any configured member, because a move's source announces the new owner (which may be another node). Members are trusted in v0: there is no authentication, so a member can forge any control frame; the static-membership allowlist only keeps non-members out.

### 3.2 Threading

- Transport: the listener is owned by `org.openmesh.vm.socket` (§3.3): accept, inbound admission
  limits, drain, and listener lifecycle live there, and each accepted socket is handed to the
  transport as a `Connection` whose thread runs that peer's read loop. The write watchdog runs on a
  virtual thread; each peer's outbound writer is a platform daemon thread. A peer's inbound reader
  is the socket layer's platform daemon thread: JDK 25 can lose a wakeup when a virtual reader and
  writer park on the same socket (`BUG-048`). One serial outbound writer per peer with three bounded queues drained in order - liveness (heartbeat/`LEAVE`), control (queries, moves, health probes, and their replies, acknowledgements), and data (tells, flush requests, state snapshots, transfers, mailbox pushes). Liveness and control are normally served first, but after 32 consecutive control frames one queued data frame is written so a sustained control stream cannot starve tells, state syncs, transfers, or flush barriers. A flush request stays on the data queue because it is the barrier for earlier tells; its reply is prioritized. Inbound frames other than liveness/placement are serialized per peer on the actor executor so a handler waiting on an actor lock cannot block heartbeats. A remote `FLUSH` is handled on the peer's control queue but first waits until every data frame received earlier from that peer has been handled, so a tell sent before a flush is included in the flushed snapshot. Each peer has two inbound queues (data and control), each bounded by `maxInboundQueue` frames and `maxInboundQueueBytes` retained bytes (default 64 MiB), so up to twice those bounds per peer can be in flight. Both nodes may connect to each other at once: the socket initiated by the lexicographically smaller node id wins, and session registration is serialized per peer so both sides keep the same socket. A writer that makes no write progress for more than 5 s closes its session, so a peer that keeps reading is not disconnected mid-transfer while a peer that stops reading cannot starve heartbeats indefinitely.
- Actors: a shared `ExecutorService` of virtual threads; per-actor `scheduled` flag guarantees serial execution and ordering.
- Snapshots pair state (under `stateLock`) and mailbox (under `mailboxLock`); `snapshotLock` serializes snapshot copies and is taken before either of those locks, so a slow actor cannot interleave two copies. Queries use a state-only view plus the volatile mailbox depth. `HEARTBEAT`, `LEAVE`, `PLACEMENT`, and `HELLO` bypass the per-peer inbound queue.
- Timers: heartbeat/tell-retry and replication each have their own single-thread scheduled executor. The split is deliberate: a replication snapshot waiting on a slow actor must not starve heartbeats. Neither timer mutates actor state without the actor lock.
- Ask waiters: a local `ask` registers a waiter keyed by its request id. The reply completes it; a timeout removes the waiter but does not cancel the message. `ASK_REPLY` travels on the control queue.
- Endpoints: `openEndpoint` registers a node-local sink in a concurrent map. `ActorContext.sendEndpoint` calls the sink on the actor thread; the sink must not block. Endpoints are not replicated and are addressed by a node-local `long` that is never reused.
- Listeners: one dispatcher thread per node with a bounded queue. Callbacks never run while a runtime lock is held; exceptions are caught and logged; a slow listener cannot block heartbeat, replication, or actor processing.

### 3.3 Socket layer

`org.openmesh.vm.socket` is the accepted-connection foundation: one listener per server,
`start`/`suspend`/`resume`/`stop(grace)` with drain and a quiescent stop when the grace suffices (a
handler that ignores the cut is reported, not hidden), per-acceptor admission
limits with throttling on a separate admission thread, read/handshake timeouts, connection
accounting, and a `ServerEvents` seam. It has no logging and no dependency on any other VM package
(`PackageBoundaryTest` enforces that).

The application contract is `ConnectionHandler.onConnection(Connection)`: it runs on the
connection's thread and owns the protocol. `Connection` is retainable, thread-safe, and closable
from any thread (the transport closes session sockets from its registry, its watchdog, and its
simultaneous-connect arbitration). The close reason is derived from what escapes the handler, so a
reader that wants a truthful reason lets `EOFException` and `SocketTimeoutException` propagate.

The transport keeps everything protocol-shaped: `HELLO`, member validation, session arbitration,
per-peer queues, the serial writer, and the write watchdog. It configures the library with
`maxConnectionsRetryCount(0)` so `maxInboundConnections` stays a hard cap, and it runs the peer's
read loop on the library's connection thread so a quiescent stop joins it.

## 4. Tech Stack

- Java 21 (LTS) language level; built with JDK 21 and JDK 25 via `--release 21`. CI runs both.
- Maven 3.9+, wrapped in the repo (`mvnw.cmd` / `mvnw`).
- Runtime dependencies: **none**. The socket layer is first-party and lives in the same module;
  "none" means no third-party artifact, and it stays that way when the layer is extracted.
- Test dependencies: JUnit 5 (Jupiter), Maven Surefire.
- Logging: `java.util.logging` or a tiny internal logger; no SLF4J. Embedders call `org.openmesh.vm.runtime.NodeLogging.install(level)` to get the same deterministic format as the CLI; without it JUL's default formatter applies.

## 5. Commands

Run from the repository root (`OpenMeshVM/`):

```
Build:   .\mvnw.cmd -q -DskipTests package
Test:    .\mvnw.cmd test
Single:  .\mvnw.cmd test -Dtest=OffHeapAllocatorTest
IT only: .\mvnw.cmd test -Dtest=ProcessFailoverIT
Node:    java -cp target/classes org.openmesh.vm.cli.NodeMain --id a --port 7001 --peers b@127.0.0.1:7002
```

`NodeMain` flags: `--id`, `--port`, `--peers id@host:port,...`,
`--failure-timeout-ms <n>` (default 1500), `--call-timeout-ms <n>` (default 5000),
`--log-level INFO|DEBUG|WARN|ERROR` (default `INFO`; `DEBUG` maps to JUL `FINE`). The API defaults are 50 ms replication and 200 ms heartbeats; `NodeMain` configures 20 ms replication and 100 ms heartbeats for the demo. Each log line is
`<ISO-8601 UTC timestamp> <LEVEL> <message>` with fixed English level names, independent of the JVM
locale. Invalid options and startup configuration errors print one `ERR <message>` line plus the
usage line and exit with status 2.

The process serves until `STOP`/`QUIT` or SIGTERM/SIGINT, whichever comes first. Reaching EOF on stdin does not stop it: service managers commonly provide `/dev/null` or no stdin at all. A shutdown hook closes the node exactly once, sends `LEAVE`, and waits briefly for the outbound queue.

Node CLI (stdin, one command per line; stdout, ASCII lines):

```
CREATE <actorId> durable|volatile [capacity]
TELL <actorId> <long>
ASK <actorId>
DELETE <actorId>
STATE <actorId>
MOVE <actorId> <nodeId>
FLUSH <actorId>
WHERE <actorId>
STATUS
SLEEP <millis>
STOP | QUIT
```

Responses: `OK ...`, `ASK <value>`, `DELETE <ok|absent>`, `STATE <actorId> <value> <owner> <version>`, `WHERE <actorId> <node> <epoch>`, `FLUSH <version>`, `STATUS node=... actors=... replicas=... dead=... lag=... outbound=... outboundBytes=... dropped=<outbound frames> inboundDropped=<frames not admitted> repairs=<queued> repairAgeMs=...`, `ERR <message>`, and `READY <nodeId> <port> build=<version>` once started (the build suffix is independent of the log level and includes the CI commit stamp). Startup also logs `OpenMeshVM <version> starting as node <id> on port <port>`; the jar manifest carries `Implementation-Version` and `Implementation-Build`.

## 6. Project Structure

```
OpenMeshVM/                 (repository root)
├── README.md
├── pom.xml, mvnw, mvnw.cmd, .mvn/
├── docs/
│   ├── intent/openmesh-vm.md
│   └── specs/SPEC-openmesh-vm.md
├── tasks/plan.md, tasks/todo.md
├── issues/                 production-readiness findings
├── .github/workflows/ci.yml
└── src/
    ├── main/java/org/openmesh/vm/
    │   ├── api/        Actor, ActorContext, ActorState, ActorId, Message, RequestActor,
    │   │                Reply, AskResult, Endpoint, TellOutcome, Durability, ask exceptions
    │   ├── memory/     OffHeapAllocator, OffHeapBlock, SizeClasses
    │   ├── runtime/    OpenMeshNode (routing, replication, failure detection), ActorCell,
    │   │                Directory, Placement, NodeListener, ActorInfo, LocalEndpoint,
    │   │                PendingReply, StateSnapshot
    │   ├── transport/  Transport, TcpTransport, WireMessage, Codec
    │   ├── socket/     SocketServer, Connection, ConnectionHandler, ServerEvents, Transport seam
    │   ├── demo/       CounterActor
    │   └── cli/        NodeMain
    └── test/java/org/openmesh/vm/
        ├── memory/     allocator + state tests
        ├── runtime/    local actor, migration, failover tests
        └── it/         process-level kill test
```

## 7. Code Style

```java
public final class OffHeapAllocator implements AutoCloseable {
    private final ArrayDeque<OffHeapBlock> free = new ArrayDeque<>();

    public OffHeapBlock allocate() {
        OffHeapBlock block = free.pollFirst();
        if (block == null) {
            block = carveFromNewSlab();
        }
        return block.reset();
    }
}
```

Conventions:

- `final` classes by default; records for immutable values; sealed interfaces for message types.
- No public mutable fields. No setters in the API package.
- Explicit names over abbreviations: `replicaNode`, not `rn`.
- Fail fast at the boundary with `IllegalArgumentException` / `IllegalStateException`; never swallow `InterruptedException`.
- Comments explain *why*, not *what*. Public API gets Javadoc.
- Runnables in tests are named; no `Thread.sleep` in unit tests except for integration timing with generous margins.

## 8. Testing Strategy

- JUnit 5, `src/test/java`, Surefire. No mocking library; use real sockets and real nodes on ephemeral ports.
- Unit tests: allocator (off-heap, reuse, bounds, free), state codec (round-trip), wire codec (round-trip all message types, unknown type).
- Integration tests (in-JVM, real TCP on localhost):
  - local create/tell/query;
  - two nodes, route across nodes;
  - explicit migration preserves state byte-for-byte and continues processing;
  - flush + abrupt stop of owner → replica promotes, state equals flushed state, pending mailbox processed;
  - durable actor without replica → after owner death, actor does not exist.
- Process-level test (`ProcessFailoverIT`): spawn two JVMs from `target/classes`, create durable actor on A, tell, flush, `destroyForcibly()` A (Windows equivalent of `kill -9`), wait for B to promote, assert state and continued processing on B. Also assert migration across processes.
- Every test names the behavior it protects. No test depends on wall-clock ordering beyond explicit polling with a deadline.

### Acceptance matrix

| ID | Criterion | Test |
|---|---|---|
| A1 | State lives off-heap and round-trips exactly | `OffHeapAllocatorTest`, `ActorStateTest` |
| A2 | Local actor processes messages in order | `LocalActorTest` |
| A3 | Messages route between two nodes | `ClusterRoutingTest` |
| A4 | Migration preserves state byte-for-byte | `MigrationTest` |
| A5 | Failover promotes replica with last flushed state | `FailoverTest` |
| A6 | No replica means state is lost | `FailoverTest.actorWithoutReplicaIsGoneAfterNodeDeath` |
| A7 | Real `kill -9` of a JVM triggers promotion | `ProcessFailoverIT` |
| A8 | Node CLI drives all of the above | `ProcessFailoverIT` |
| A9 | `ask` returns exactly one reply; timeout and actor failure are distinct | `AskTest` |
| A10 | `ask` routes to a remote owner and survives a retry | `AskRemoteTest` |
| A11 | A deleted actor frees its block and can be re-created with a higher epoch | `DeleteTest` |
| A12 | Per-actor capacity is carried to the replica and the migration target | `StateCapacityTest` |
| A13 | `sendEndpoint` delivers to a local sink and drops after close | `EndpointTest` |
| A14 | Promotion, placement, and removal notifications reach a listener | `NodeListenerTest` |
| A15 | A killed owner's durable actor answers `ask` from the peer | `SessionFailoverIT` |
| A16 | Deletion tombstones expire after the configured TTL | `TombstoneGcTest` |

## 9. Boundaries

- **Always:** run `.\mvnw.cmd test` before claiming completion; update this spec before changing semantics; keep the main tree dependency-free; keep actor state off-heap.
- **Ask first:** adding any runtime dependency, changing the wire format incompatibly, adding persistence, introducing consensus.
- **Never:** store mutable actor state in Java fields, use `Arena`/`Unsafe`, commit secrets, delete or skip a failing test to get green.

## 10. Success Criteria

v0 is done when `.\mvnw.cmd test` is green and the following are demonstrated with output:

1. Two nodes exchange messages over TCP.
2. An actor moves A → B; `STATE` before and after is identical, and further messages update it on B.
3. A durable actor on A is flushed, A is killed with `destroyForcibly()`, and B serves the actor with the flushed value, then accepts new messages.
4. A durable actor with no peer is gone after its node is killed.

### v0.1 session-host acceptance

v0.1 is done when the full suite is green and:

1. A local and a remote `ask` each return exactly one reply and fail distinctly on timeout.
2. A deleted actor's block is free and the id can be re-created; the tombstone wins over an
   older placement.
3. A replica and a migration target allocate the same capacity class as the owner.
4. A process-level test kills the owner of a durable actor after `ask` + `flush`; the peer
   promotes it and answers the next `ask` with the flushed state.

## 11. Known v0 Limitations

- No quorum: partitions can produce two owners (split brain).
- Replication lag loses the newest state on failover.
- Fixed state capacity; no growth or compaction.
- One replica per actor; no replica rebalancing when nodes join. If the replica node dies, the owner switches to another live node when one exists; otherwise the actor is no longer replicated, that is logged at `WARN`, and `flush` fails instead of waiting for a dead replica.
- Best-effort dedup; duplicates are possible after failover.
- Actor behavior classes must be registered on every node before promotion.
- Move does not transfer in-flight transport messages; they are retried by the sender.
- A move that times out after the target already installed the actor can leave two copies. There is no rollback protocol in v0.
- Creating the same actor id concurrently on two nodes is not prevented; the directory converges on one owner but both cells exist.
- The member set is trusted. Frame handlers bind each message to the session that sent it and to the expected owner/epoch for acks, transfers, and pushes, but without authentication a configured member can still forge a `PLACEMENT` or `STATE_SYNC` that names itself as owner, or reserve an uncreated actor id at the fresh-epoch bound. Authentication and authorization are explicit non-goals for v0.
- `ask` timeout does not cancel: the message may still be processed, and a retry after failover can apply an event twice. Non-idempotent events must carry an application id and dedupe.
- A behavior that throws has no rollback: writes made before the throw stay in state. The runtime replies with a generic failure and keeps the actor alive.
- Create-if-absent is still not cluster-wide; two nodes can create the same id during a partition. Resume tokens and placement epochs fence the stale owner, but v0.1 cannot stop it.
- Actor capacity is fixed and rounded up to a size class; there is no growth, compaction, or state-layout migration.
- Deletion tombstones expire (default 10 minutes). A node partitioned longer can resurrect an old placement; session ids are random and never reused, so this is a leak, not a duplicate session.
- Protocol version 3 rejects mixed-version clusters; there is no rolling upgrade.
- The cluster store is opt-in (`Builder.store(StoreOptions)`); it has no watch/subscribe or
  change feed, and it is separate from actor state.

## 12. Session-host API (v0.1)

Status: proposed 2026-12-04. This section is the contract the first web-host consumer builds
on; it adds capability and does not relax §2.

### 12.1 Request/reply and errors

- `OpenMeshNode.ask(ActorId actor, byte[] payload, Duration timeout)` sends one message and
  waits for exactly one reply. `askAsync` returns a `CompletableFuture<byte[]>`; `ask` blocks
  on it with the caller's deadline. `askResult` returns
  `AskResult(payload, ownerNode, epoch)` for callers that need the answering owner.
- A behavior that accepts asks implements `RequestActor`: the runtime calls
  `onRequest(ActorContext, Message, Reply)` instead of `onMessage`. It answers exactly once
  with `Reply.send(byte[])` or `Reply.fail(code)`; a second answer throws
  `IllegalStateException`. An actor that does not implement `RequestActor` answers `failed`.
- A queued ask is not included in a mailbox snapshot. If the owner dies before it is
  processed, the ask is lost and the caller times out; a retry uses the documented
  at-least-once contract.
- Exactly one `ASK_REPLY` is produced per `ASK`. If the behavior throws, the runtime logs the
  failure and replies `ok=false` with the bounded code `failed`; stack traces and exception
  messages never cross the wire. If the actor is gone, the reply is `gone`. The actor stays
  alive (§2.1).
- The owner caches the reply for a short window keyed by `(requester, requestId)`. A
  retransmitted `ASK` returns the cached reply instead of applying the event twice. The cache
  is bounded by entry count and retained bytes and lives on the owner only; a promotion loses
  it.
- A timeout means **the outcome is unknown**: the message may still be processed, and a retry
  after failover may apply it twice. `ask` does not cancel. Events that are not idempotent
  must carry an application-level id and dedupe in the actor.
- `Durability.NONE` (default) returns as soon as the reply is produced.
  `Durability.REPLICA_ACK` additionally requires the state version that produced the reply to
  be acknowledged by the replica before the call returns. It is implemented as ask + flush
  under one shared deadline, requires a durable actor, and fails with
  `UnreplicatedException` when the actor is volatile or has no live replica.
- Failures are typed: `ActorUnavailableException` (unknown or removed), `AskTimeoutException`,
  `ActorFailedException`, and `UnreplicatedException`. Argument errors stay
  `IllegalArgumentException`; a node that is not running stays `IllegalStateException`.
- A blocking `ask` from inside a handler can deadlock two actors that ask each other. Actor
  code uses `send` and handles the answer as an ordinary message.

### 12.2 Local push endpoints

- `OpenMeshNode.openEndpoint(Endpoint sink)` registers a node-local sink.
  `Endpoint.deliver(byte[])` returns false when the sink refuses (full or closed).
- `LocalEndpoint` exposes `long id()` and `close()`. Ids are node-local, monotonically
  allocated, and never reused, so a stale id cannot deliver to a later connection.
- `ActorContext.sendEndpoint(long endpointId, byte[] payload)` returns false when the id is
  unknown or the sink refuses. Delivery is best effort and never blocks the runtime; drops
  increment `NodeHealth.endpointDropped`.
- Endpoints are not replicated. An actor that migrates or is promoted keeps a stale id in its
  state; the host closes the old socket, the client reconnects to the new owner, and the host
  sends an `attach` message with the new endpoint id.
- `sendEndpoint` calls the sink on the actor thread. The sink must hand off and return
  quickly; a blocking sink stalls that actor, not the node.

### 12.3 Per-actor state capacity

- `createActor(id, type, durable, int stateCapacity)` requests a capacity for that actor.
  `Builder.stateCapacity(int)` remains the default for the three-argument overloads.
- Capacities are rounded up to one of 1 KiB, 4 KiB, 16 KiB, 64 KiB, 256 KiB, 1 MiB, or 4 MiB;
  `ActorState.capacity()` reports the class size, which is at least the request. Requests
  below 64 bytes are rejected; the upper bound leaves the wire overhead free.
- The node keeps one allocator per class, allocated on first use; `NodeHealth.allocatedBlocks`
  and `slabCount` sum across classes.
- `PLACEMENT`, `STATE_SYNC`, and `TRANSFER` carry the class capacity, so a replica and a
  migration target allocate the same class. A mismatch is rejected rather than truncated.
- Capacity is fixed for the actor's lifetime. Growth, compaction, and state-layout migration
  remain out of scope.

### 12.4 Deletion

- `deleteActor(id, timeout)` routes to the owner, removes the cell, frees its block, drops the
  mailbox, and applies a **tombstone**: a `PLACEMENT` with `epoch + 1` and `deleted = true`.
  It is idempotent: an unknown or already-deleted id returns `false` without error.
- The tombstone is broadcast like any placement and wins by the normal rule. A node holding a
  replica drops it when the tombstone wins, and a dropped replica is never promoted.
  `createActor` treats a tombstone as absent and creates with `epoch + 1`; the new actor
  starts from zeroed state and never inherits the old bytes.
- An ask that arrives after deletion gets `gone`; asks already queued when the actor is
  deleted fail locally with `ActorUnavailableException`. An ask that was in flight on a node
  that then dies is lost with the mailbox and times out. The call returns after the owner
  removed the cell and applied the tombstone; the replica drop is best effort.
- Tombstones are kept for `Builder.directoryTombstoneTtl` (default 10 minutes) and then
  garbage-collected; while live they count toward `maxDirectoryEntries`, and a full directory
  rejects new placements by the existing rule. A node partitioned longer than the TTL can
  resurrect an old placement; session ids are random and never reused, so that is a leak, not
  a duplicate session.
- A delete that cannot reach the owner throws `IllegalStateException` after the caller's
  timeout; the delete may still have happened on the owner. A delete that races an in-flight
  move or promotion may fail or time out; the host treats a failed delete as `gone` and closes
  the socket. The actor keeps whichever owner won.
- Deletion runs no behavior hook. A host that needs cleanup asks the session to handle a
  `close` event before calling `deleteActor`.

### 12.5 Ownership notifications and fencing

- `addListener(NodeListener)` registers callbacks: `onPromotion(id, epoch)`,
  `onPlacement(id, placement)`, `onActorRemoved(id)`, `onPeerUp(nodeId)`, and
  `onPeerDown(nodeId)`. One dispatcher thread per node runs them in order; exceptions are
  caught and logged; the queue is bounded and drops are counted. Notifications are hints, not
  a source of truth: `placement(id)` remains authoritative.
- `StateSnapshot` and `AskResult` carry the owner node and epoch. A resume token
  `{sessionId, epoch, secret}` lets a host reject an attach when the node's epoch is lower
  than the token's, which fences a stale owner without consensus. It does not stop a
  partitioned owner from serving its own socket until that socket dies.
- Cluster-wide create-if-absent is **not** provided; `createActor` checks the local directory
  and cells only. The host calls `placement(id)` first and creates only when absent. A
  concurrent create on two nodes remains possible (§11).

### 12.6 Backpressure and health

- `tell` returns `TellOutcome`: `QUEUED`, `MAILBOX_FULL`, or `UNKNOWN_ACTOR`. A local tell
  reports a full mailbox and an unknown id synchronously; a cross-node tell reports `QUEUED`
  once it is queued for routing, because remote delivery is asynchronous. The return value is
  a local backpressure signal, not a delivery guarantee. An oversized frame is still
  `IllegalArgumentException`.
- `sendEndpoint` returns boolean; an `ask` failure is the backpressure signal for events.
- `NodeHealth` adds `mailboxRejected`, `endpointDropped`, `askTimeouts`, and `tombstones`.

### 12.7 Inventory and drain

- `localActors()` returns `ActorInfo(actor, type, durable, version, mailboxDepth, replicaNode,
  epoch, capacity)`; `localActor(id)` returns one. Both are point-in-time snapshots.
- Drain has no new API. The host: (1) suspends its own listener, (2) closes client sockets
  with a reconnect hint, (3) `flush`es every durable session found via `localActors()`, and
  (4) calls `node.close()`. The node's `LEAVE` lets peers promote the flushed sessions; the
  host must not call `close()` first, because the VM does not know about client sockets.

### 12.8 Cluster store

The store is opt-in per node: `Builder.store(StoreOptions)`. The node then exposes
`store()`, and `ActorContext.store()` gives behaviors the same handle. The store is a
sharded, replicated CRDT keyspace (map/list/counter/register/set) with its own frames
(23-35); it is separate from actor state and survives independently. There is no
watch/subscribe or pub/sub feed in v0.1. LiveView session state stays in the actor; shared
state can use the store when the host enables it.

### 12.9 Remote health

- `remoteHealth(String nodeId, Duration timeout)` returns `Optional<NodeHealth>` for a configured
  member. An id that names this node returns `health()` without a round trip; an id that is not a
  configured member returns `Optional.empty()`. A zero or negative timeout is
  `IllegalArgumentException`; a remote probe on a node that is not running is
  `IllegalStateException`.
- A send that cannot reach the peer returns `Optional.empty()`. A request that was sent but got
  no reply within the caller's timeout throws `HealthTimeoutException`; it is **not** reported as
  absent. There is deliberately no liveness shortcut: a connected-but-silent peer must time out.
  A failed reply (`ok = false`), a missing snapshot, or a reply whose `nodeId` is not the
  requested peer yields `Optional.empty()` and never resolves the call with another node's data.
- The node keeps at most 64 health probes in flight across direct calls and cluster fan-out. A
  65th concurrent probe fails fast with `IllegalStateException("too many pending health
  requests")`. Every outcome removes its pending entry and releases its permit.
- `clusterHealth(Duration timeout)` queries this node plus every configured peer in parallel on a
  lazy daemon pool sized to the membership (2-8 threads) under one shared deadline; each probe
  gets only the time left on that deadline. It always includes this node's
  `health()`; unreachable, failed, and silent peers are omitted rather than fatal, so an
  all-peer timeout returns just this node. The pool is shut down by `node.close()`.
- The request handler answers only when `HealthRequest.nodeId` names the receiving node;
  otherwise it replies `ok = false, error = "not this node"`. Health requests travel on the
  per-peer control queue, so a busy mailbox cannot delay the answer, and replies complete only
  the pending request registered for that peer.
- Health values from a peer are untrusted input. `HEALTH_REPLY` uses the codec's bounded node-id
  and peer-list reads (§3.1). `remoteHealth` returns empty for a missing snapshot, an envelope
  `nodeId` that differs from the requested peer, an inner `wire.nodeId` that differs, or
  `ok = false`. Schema-consistency checks (negative counts, surprising list sizes) are deferred to
  the telemetry slice.
- Acceptance: `RemoteHealthTest` proves a two-node read and cluster aggregate, the
  unknown-node empty result, the silent-peer timeout with permit release, and omission of a
  silent peer; `CodecTest` proves a raw reply with more than 1024 dead peer ids is rejected by
  the decoder.
