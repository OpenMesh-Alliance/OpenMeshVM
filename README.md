# OpenMeshVM

[![CI](https://github.com/OpenMesh-Alliance/OpenMeshVM/actions/workflows/ci.yml/badge.svg)](https://github.com/OpenMesh-Alliance/OpenMeshVM/actions/workflows/ci.yml)

A distributed actor runtime for Java. Actors keep their state in **off-heap bytes**, can **move between nodes**, and survive the abrupt death of their node through a **replica** on another node. When a node dies, **all** of its actors continue on the surviving nodes, spread across them, with their last replicated state.

> Status: **v0 / incubating**. The mechanics work and are tested, including a real `kill -9` failover between JVMs and a three-node in-JVM failover proof. It is not production-ready: there is no quorum, no disk persistence, and replication is asynchronous.

- Spec: [`docs/specs/SPEC-openmesh-vm.md`](docs/specs/SPEC-openmesh-vm.md)
- Intent: [`docs/intent/openmesh-vm.md`](docs/intent/openmesh-vm.md)
- Plan: [`tasks/plan.md`](tasks/plan.md)

## Design pillars

1. **State is not an object graph.** Every actor owns a fixed off-heap block. Behavior code gets a bounds-checked `ActorState` view; nothing mutable survives in Java fields. That is what makes a move a byte copy.
2. **Own memory management.** A slab allocator carves fixed blocks out of direct `ByteBuffer`s. No `java.lang.foreign.Arena`, no `Unsafe`, no third-party allocator. Blocks are zeroed on reuse, so one actor can never observe another actor's bytes.
3. **Location transparency.** Callers use an `ActorId`; the replicated directory routes to the current owner. Placement epochs make conflicting announcements converge.
4. **Every actor is replicated.** Each actor gets one replica on another live node. Synchronization is asynchronous and coalesced; `flush` is the explicit state+mailbox barrier. When the owner dies, the replica holder promotes and the survivors install replacement replicas.
5. **No runtime dependencies.** The main tree uses only the JDK. JUnit is test-scoped.

## Quick start

Requirements: JDK 21+ (built with JDK 25, `--release 21`). Maven is wrapped.

```powershell
cd OpenMesh-Alliance\OpenMeshVM
.\mvnw.cmd test
.\mvnw.cmd -DskipTests package
```

The suite covers the allocator, wire codec, TCP transport, local actors, cluster routing, replication, migration, three-node distributed failover (`DistributedFailoverTest`), the no-surviving-copy case, and a process-level kill test (`ProcessFailoverIT`).

## Two-node demo

Terminal 1:

```powershell
java -cp target\classes org.openmesh.vm.cli.NodeMain --id a --port 7001 --peers b@127.0.0.1:7002
```

Terminal 2:

```powershell
java -cp target\classes org.openmesh.vm.cli.NodeMain --id b --port 7002 --peers a@127.0.0.1:7001
```

In terminal 1 (node `a`), create an actor and a second one that we migrate. The `durable|volatile` suffix is still accepted, but every actor is replicated now:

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

Without a second node there is no replica, and a dead node takes the state with it. That is intentional.

## Embedding

```java
OpenMeshNode node = OpenMeshNode.builder("a", 7001)
        .peer("b", "127.0.0.1", 7002)
        .actorType("counter", CounterActor::new)
        .build();
node.start();

ActorId counter = node.createActor("counter-1", "counter");
node.tell(counter, CounterActor.delta(5));
long total = CounterActor.value(node.queryState(counter).state());
node.flush(counter);          // barrier: replica acknowledged state + mailbox
node.move(counter, "b");      // byte-identical migration
```

`createActor` replicates every actor; the old three-argument overload still exists for source compatibility but no longer opts out. `flush` throws if no replica exists yet (for example on a single node or before the first heartbeat). `tell` is asynchronous. `queryState` may observe the actor before the message was processed, so poll the state or implement a request/reply protocol on top of actors. `flush` sends a state+mailbox snapshot and is the durability barrier at that point. Continuous replication does not resend a pending mailbox, so a message enqueued after the last flush can be lost if the owner dies; it is never replayed on top of a newer state.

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

## How it works

```
OpenMeshNode
├── Directory        actorId -> Placement{node, epoch, durable, type}
├── ActorCell        behavior + off-heap state + mailbox + version
├── Replicator       every dirty actor -> STATE_SYNC (empty mailbox once drained, every 50 ms)
├── FailureDetector  heartbeats, 1.5 s timeout, replica promotion + replacement
└── TcpTransport     length-prefixed frames, HELLO handshake

Every actor on A:
  create ──► PLACEMENT(a, epoch 1) ──► all nodes
         └─► STATE_SYNC(v0) ─────────► replica B or C (rendezvous)
  tell   ──► mailbox on A ──► process ──► version++
         └─► async STATE_SYNC(vN, state only) ──► replica
  kill A ──► B and C see heartbeat timeout
         └─► each holder promotes: restore state + mailbox, PLACEMENT(self, epoch 2)
             └─► new owner picks a replacement replica on the other survivor
```

The wire format is documented in the spec (§3.1). Frames are hand-encoded; the runtime has no serialization library.

## Known v0 limitations

- No quorum: a partitioned owner can keep writing while its replica promotes (split brain).
- Replication is asynchronous: state written after the last acknowledged snapshot is lost on failover. Use `flush` as a barrier when it matters.
- Fixed state capacity; no growth, compaction, or disk persistence.
- Mailboxes are bounded by configurable message and byte budgets. Messages beyond the bound are rejected (and logged), including during a migration freeze.
- One replica per actor; no rebalancing when nodes join. If the replica dies, the owner picks another live node or, without one, stays unreplicated (`flush` then throws instead of claiming durability).
- Losing an actor's owner and its only replica holder together loses the actor, even if other nodes survive.
- A node retains at most 10,000 replica snapshots and 100,000 directory entries by default. At a cap, new replicas/placements are rejected with a WARN; actors can stay unreplicated and `flush` times out. Both limits are builder options (`maxReplicas`, `maxDirectoryEntries`).
- Outgoing tells are not replicated; a tell that has not been delivered when its sender's node dies is lost. There is no outbox.
- A promoted cell that loses a directory race is not fenced; the no-quorum split-brain caveat still applies.
- Best-effort deduplication; duplicates are allowed after failover.
- Actor behavior types must be registered on every node before promotion.
- The CLI is a demo harness, not a control plane.

## Next steps

1. Supervision trees and failure semantics for behavior crashes.
2. Quorum-based ownership (Raft or a lease service) to remove split brain.
3. Stable storage and event-sourced durability.
4. Replica placement and rebalancing on membership changes.
5. A replicated outbox for outgoing tells.
6. Wire protocol version negotiation and a documented compatibility policy.
