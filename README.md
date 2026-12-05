# OpenMeshVM

[![CI](https://github.com/OpenMesh-Alliance/OpenMeshVM/actions/workflows/ci.yml/badge.svg)](https://github.com/OpenMesh-Alliance/OpenMeshVM/actions/workflows/ci.yml)

A distributed actor runtime for Java. Actors keep their state in **off-heap bytes**, can **move between nodes**, and survive the abrupt death of their node through a **replica** on another node.

For: third parties building distributed systems on the JVM who need actors that move and survive node loss, not a general-purpose application server.

> Status: **v0 / incubating**. The mechanics work and are tested, including a real `kill -9` failover between two JVMs. It is not production-ready: there is no quorum, no disk persistence, and replication is asynchronous.

- Spec: [`docs/specs/SPEC-openmesh-vm.md`](docs/specs/SPEC-openmesh-vm.md)
- Intent: [`docs/intent/openmesh-vm.md`](docs/intent/openmesh-vm.md)
- Plan: [`tasks/plan.md`](tasks/plan.md)

## Design pillars

1. **State is not an object graph.** Every actor owns a fixed off-heap block. Behavior code gets a bounds-checked `ActorState` view; nothing mutable survives in Java fields. That is what makes a move a byte copy.
2. **Own memory management.** A slab allocator carves fixed blocks out of direct `ByteBuffer`s. No `java.lang.foreign.Arena`, no `Unsafe`, no third-party allocator. Blocks are zeroed on reuse, so one actor can never observe another actor's bytes.
3. **Location transparency.** Callers use an `ActorId`; the replicated directory routes to the current owner. Placement epochs make conflicting announcements converge.
4. **Durability is opt-in.** A durable actor gets one replica on another node. Synchronization is asynchronous and coalesced; `flush` is the explicit barrier.
5. **No runtime dependencies.** The main tree uses only the JDK. JUnit is test-scoped.

## Quick start

Requirements: JDK 21 or 25; the build targets Java 21 (`--release 21`). Maven is wrapped. CI runs the full suite on both supported JDKs.

```powershell
git clone https://github.com/OpenMesh-Alliance/OpenMeshVM.git
cd OpenMeshVM
.\mvnw.cmd test
.\mvnw.cmd -DskipTests package
```

The suite covers the allocator, wire codec, TCP transport, local actors, cluster routing, replication, migration, failover, and a process-level kill test (`ProcessFailoverIT`).

On macOS and Linux use `./mvnw test` and `./mvnw -DskipTests package`; CI runs both JDKs on Ubuntu
and the documented `.\mvnw.cmd` command on Windows (JDK 21). Every test run writes a JaCoCo report to
`target/site/jacoco/`, published as a CI artifact; coverage is measured but not gated by a threshold.

## Two-node demo

> **Exposure warning.** Each demo node listens on every interface (`0.0.0.0`), and v0 has no
> authentication: any reachable host that presents a configured member id can join and forge control
> frames. Run the demo only on a trusted machine or network, and do not expose the ports.

Terminal 1:

```powershell
java -cp target\classes org.openmesh.vm.cli.NodeMain --id a --port 7001 --peers b@127.0.0.1:7002
```

Terminal 2:

```powershell
java -cp target\classes org.openmesh.vm.cli.NodeMain --id b --port 7002 --peers a@127.0.0.1:7001
```

Add `--log-level DEBUG` (or `WARN`/`ERROR`) to either command to change the JUL level; the default is `INFO`. Log lines are `<ISO-8601 UTC> <LEVEL> <message>` with English level names on every locale.

In terminal 1 (node `a`), create a durable actor and a second one that we migrate:

```
CREATE counter-1 durable
TELL counter-1 2
TELL counter-1 3
STATE counter-1          → STATE counter-1 5 a 2
FLUSH counter-1          → FLUSH 2

CREATE counter-2 durable
TELL counter-2 10
STATE counter-2          → STATE counter-2 10 a 1
FLUSH counter-2
MOVE counter-2 b
WHERE counter-2          → WHERE counter-2 b 2
```

`counter-2` now lives on `b`; `counter-1` still lives on `a` with a replica on `b`. Kill terminal 1 hard (`Stop-Process -Id <pid> -Force`, or close it abruptly). In terminal 2:

```
WHERE counter-2          → WHERE counter-2 b 2   (migration survived)
STATE counter-2          → STATE counter-2 10 b 1
WHERE counter-1          → WHERE counter-1 b 2   (promoted after the kill)
STATE counter-1          → STATE counter-1 5 b 2
TELL counter-1 4
STATE counter-1          → STATE counter-1 9 b 3
```

The node keeps serving when stdin reaches EOF, so it can run under a service manager; use `STOP`/`QUIT` or SIGTERM/SIGINT for a graceful stop (which announces `LEAVE`).

Without a second node there is no replica, and a dead node takes the state with it. That is intentional.

## Embedding

```java
NodeLogging.install("INFO"); // deterministic <ISO-8601 UTC> <LEVEL> <message> output
OpenMeshNode node = OpenMeshNode.builder("a", 7001)
        .peer("b", "127.0.0.1", 7002)
        .actorType("counter", CounterActor::new)
        .build();
node.start();

ActorId counter = node.createActor("counter-1", "counter", true);
node.tell(counter, CounterActor.delta(5));
long total = CounterActor.value(node.queryState(counter).state());
node.flush(counter);          // barrier: replica acknowledged this version
node.move(counter, "b");      // byte-identical migration
```

The complete, compiled file is [`src/test/java/org/openmesh/vm/examples/EmbeddingExample.java`](src/test/java/org/openmesh/vm/examples/EmbeddingExample.java); `mvn test-compile` builds it, so the sample cannot drift from the API unnoticed.

`tell` is asynchronous. `queryState` may observe the actor before the message was processed, so poll the state, or use `ask` for a one-reply request. `flush` sends a state+mailbox snapshot and is the durability barrier at that point. Continuous replication is state-only, so a message enqueued after the last flush can be lost if the owner dies; it is never replayed on top of a newer state.

## Session-host API (v0.1)

A session is an ordinary actor that implements `RequestActor`. Events arrive through
`onRequest` and are answered exactly once; pushes leave through a node-local endpoint.

```java
public final class SessionActor implements RequestActor {
    public void onMessage(ActorContext ctx, Message msg) { /* tells */ }

    public void onRequest(ActorContext ctx, Message event, Reply reply) {
        // mutate ctx.state() from the event, render the patch, then:
        reply.send(patch);
    }
}

ActorId session = node.createActor("session-1", "session", true, 16 * 1024);
AskResult answer = node.askResult(session, event, Duration.ofSeconds(1));
System.out.println(answer.ownerNode() + " epoch " + answer.epoch());

LocalEndpoint endpoint = node.openEndpoint(patch -> connection.send(patch));
// the actor stores endpoint.id() in its state and calls ctx.sendEndpoint(id, patch)

NodeListener listener = new NodeListener() {
    public void onPromotion(ActorId actor, long epoch) { /* close the old socket */ }
    public void onPeerDown(String nodeId) { /* reconnect clients */ }
};
node.addListener(listener);

node.deleteActor(session, Duration.ofSeconds(1));
```

- `ask` is one-reply and at-least-once: a timeout means the outcome is unknown; non-idempotent
  events need an application id and dedupe. `Durability.REPLICA_ACK` additionally waits for
  the replica before returning.
- `createActor(id, type, durable, capacity)` rounds the state to a size class between 1 KiB and
  4 MiB; the class travels to the replica and a move target.
- `deleteActor` frees the block, drops the replica, and broadcasts a tombstone. A re-create
  uses the next epoch; locally queued asks fail with `ActorUnavailableException`, new asks get
  `gone`, and an ask lost on failover times out.
- Endpoints and asks are node-local/owner-local; after a promotion the client reconnects to the
  new owner and the actor is attached to a new endpoint id.
- Drain sequence: suspend the host listener, close client sockets with a reconnect hint,
  `flush` every durable session from `localActors()`, then `node.close()`.

The CLI has the same surface: `CREATE <id> durable|volatile [capacity]`, `ASK <id>`, and
`DELETE <id>` print `ASK <value>` and `DELETE ok|absent`.

## Cluster store (v0.1)

The optional store is a separate, sharded CRDT keyspace owned by the node. It is opt-in:

```java
OpenMeshNode node = OpenMeshNode.builder("a", 7001)
        .peer("b", "127.0.0.1", 7002)
        .store(StoreOptions.builder()
                .replicaFactor(2)
                .shardCount(1024)
                .memoryBytes(64L << 20)
                .build())
        .build();
node.start();

ClusterStore store = node.store();
store.put("config/theme", new byte[] {1});
byte[] theme = store.get("config/theme");
store.incr("visits", 1);
```

Store frames are types 23-35 on the same transport. The store has no watch/subscribe or
change feed in v0.1; poll or use an actor for notifications. Actor state and store state
are independent: a store write is not covered by an actor `flush`.

## Remote health (v0.1)

`remoteHealth` reads one member's `NodeHealth`; `clusterHealth` asks every configured peer in
parallel and returns the reachable ones, always including this node. The health frames are types
40-41 on protocol 3.

```java
Optional<NodeHealth> b = node.remoteHealth("b", Duration.ofSeconds(1));
Map<String, NodeHealth> cluster = node.clusterHealth(Duration.ofSeconds(1));
cluster.forEach((id, health) -> System.out.println(id + " actors=" + health.localActors()));
```

- A peer that answers `ok=false` or replies with the wrong node id is omitted (`remoteHealth`
  returns empty), as is a request the transport refuses to queue (a full control budget or a
  closed session). A configured-but-unreachable peer usually accepts the frame into its outbound
  queue and then never answers, which throws `HealthTimeoutException`; an unanswered probe is
  never silently reported as absent.
- At most 64 health probes are in flight per node; a 65th concurrent call fails fast.
- Remote values are untrusted: the codec bounds node ids and peer lists before allocation.

Install the logging format once from the embedding entry point (`org.openmesh.vm.runtime.NodeLogging`). Without it the runtime still logs through `java.util.logging`, but the default formatter localizes level names and timestamps on non-English JVMs.

Behaviors must be stateless. The following is correct:

```java
public final class CounterActor implements Actor {
    public void onMessage(ActorContext ctx, Message msg) {
        long delta = ByteBuffer.wrap(msg.payload()).getLong();
        ActorState state = ctx.state();
        state.writeLong(0, state.readLong(0) + delta);
        state.writeLong(8, msg.id());
    }
}
```

The following is a bug, because `total` would be lost on migration:

```java
public final class BadCounter implements Actor {
    private long total; // forbidden: heap state
}
```

## Socket layer

`org.openmesh.vm.socket` is a stand-alone acceptor-pool server: the listener, admission limits,
timeouts, drain, and events are the library's, the protocol is yours. It has no dependencies and
does not log.

```java
public static void main(String[] args) throws Exception {
    try (SocketServer server = SocketServer.start(
            SocketServerConfig.builder().host("127.0.0.1").port(9100).build(),
            connection -> {
                // Runs on this connection's thread; return to close it.
                int b;
                while ((b = connection.in().read()) != -1) {
                    connection.out().write(b);
                    connection.out().flush();
                }
            })) {
        System.out.println("listening on " + server.port());
        Thread.currentThread().join(); // serve until the process is stopped
    }
}
```

`stop(grace)` drains and joins the handler threads before it returns; a retained `Connection` can be
closed from any thread. The builder binds loopback by default; pass `host("0.0.0.0")` to accept
peers from other machines. If a handler ignores the cut past the grace, the result reports
`stuckThreads > 0` with `finished == false`, the server stays `STOPPING`, and the caller must not free
resources the survivor can still touch. Close reasons come from what escapes the handler
(`EOFException` → `PEER_CLOSED`, `SocketTimeoutException` → `TIMEOUT`), and every event is
reported through `ServerEvents` instead of a logger.

## Configuration

`OpenMeshNode.builder(nodeId, port)` exposes these options; the defaults are the builder's field
initializers. Sizes are per actor unless the effect says otherwise.

| Option | Unit | Default | Effect |
|---|---|---|---|
| `peer(id, host, port)` | - | - | Statically known member this node connects to; repeatable, ids must be unique |
| `actorType(type, factory)` | - | - | Behavior factory used by `createActor` and replica promotion |
| `stateCapacity` | bytes | 1024 | Default off-heap state class; `createActor` can request another (1 KiB-4 MiB) |
| `maxMailboxSize` | messages | 10,000 | Mailbox cap per actor; further tells are rejected |
| `maxMailboxBytes` | bytes | 8 MiB | Byte cap of one actor's mailbox |
| `maxInboundQueue` | frames | 4,096 | Per-peer inbound frame queue |
| `maxInboundQueueBytes` | bytes | 64 MiB | Per-peer inbound byte budget |
| `maxPendingTells` | tells | 10,000 | Tells waiting for a route or acknowledgement |
| `maxPendingTellBytes` | bytes | 64 MiB | Bytes across pending tells |
| `maxFlushWaiters` | waiters | 10,000 | Concurrent `flush` callers |
| `maxMoves` | moves | 10,000 | In-flight migrations |
| `maxReplicas` | replicas | 10,000 | Replicas this node holds for other nodes |
| `maxDirectoryEntries` | entries | 100,000 | Placement-directory entries |
| `heartbeatInterval` | duration | 200 ms | Heartbeat send interval |
| `failureTimeout` | duration | 1500 ms | Silence after which a peer is marked dead |
| `replicationInterval` | duration | 50 ms | Dirty durable actors are replicated at this tick |
| `retryInterval` | duration | 200 ms | Retry cadence for pending tells and repairs |
| `callTimeout` | duration | 5 s | Default timeout for `flush`, `move`, and request/reply calls |
| `directorySyncInterval` | duration | 10 s | Full directory sync cadence |
| `directoryTombstoneTtl` | duration | 10 min | Retention of deletion tombstones |

## How it works

```
OpenMeshNode
├── Directory        actorId -> Placement{node, epoch, durable, type}
├── ActorCell        behavior + off-heap state + mailbox + version
├── Replicator       dirty durable actors -> STATE_SYNC with an empty mailbox (every 50 ms;
                   the CLI configures 20 ms and 100 ms heartbeats)
├── FailureDetector  heartbeats, 1.5 s timeout, replica promotion
└── TcpTransport     length-prefixed frames, HELLO handshake

Durable actor on A:
  create ──► PLACEMENT(a, epoch 1) ──► all nodes
         └─► STATE_SYNC(v0) ─────────► replica B
  tell   ──► mailbox on A ──► process ──► version++
         └─► async STATE_SYNC(vN, empty mailbox) ──► B
  kill A ──► B sees disconnect / heartbeat timeout
         └─► promote replica: restore state + mailbox, PLACEMENT(b, epoch 2)
```

The wire format is documented in the spec (§3.1). Frames are hand-encoded; the runtime has no serialization library.

## Known v0 limitations

- No quorum: a partitioned owner can keep writing while its replica promotes (split brain).
- Replication is asynchronous: state written after the last acknowledged snapshot is lost on failover. Use `flush` as a barrier when it matters.
- Fixed per-actor state capacity (a size class); no growth, compaction, state-layout migration, or disk persistence.
- Mailboxes are bounded by configurable message and byte budgets. Messages beyond the bound are rejected (`tell` reports `MAILBOX_FULL`), including during a migration freeze.
- One replica per actor; no rebalancing when nodes join. If the replica dies, the owner picks another live node or, without one, stays unreplicated (`flush` then fails and logs a warning).
- `ask` is at-least-once: a timeout means the outcome is unknown, and a retry after failover can apply an event twice. A queued ask is owner-local and is lost on failover. Non-idempotent events need an application id.
- Deletion tombstones expire after `directoryTombstoneTtl`; a node partitioned longer can resurrect an old placement. Session ids should be random and never reused.
- Protocol 3 rejects mixed-version clusters; there is no rolling upgrade.
- The cluster store is opt-in (`Builder.store(StoreOptions)`) and separate from actor state; there is no watch/subscribe or pub/sub, and `flush` does not cover store writes.
- Best-effort deduplication; duplicates are allowed after failover.
- Actor behavior types must be registered on every node before promotion.
- The CLI is a demo harness, not a control plane.

## Next steps

1. Supervision trees and failure semantics for behavior crashes.
2. Quorum-based ownership (Raft or a lease service) to remove split brain.
3. Stable storage and event-sourced durability.
4. Replica placement and rebalancing on membership changes.
5. Protocol negotiation for rolling upgrades (v0.1 rejects mixed versions).
