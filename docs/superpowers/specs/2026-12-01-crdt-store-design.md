# Design: Cluster-wide CRDT store in OpenMeshVM

Status: approved (2026-12-01)
Related: [`docs/intent/openmesh-vm.md`](../../intent/openmesh-vm.md), [`docs/specs/SPEC-openmesh-vm.md`](../../specs/SPEC-openmesh-vm.md), [`2026-11-30-distributed-actor-failover-design.md`](2026-11-30-distributed-actor-failover-design.md)

## 1. Intent

OpenMeshVM should be more than an actor runtime. It should also own a **cluster-wide
in-memory data store**: a Redis-like keyspace, minus pub/sub (which is a separate feature),
where any node accepts reads and writes for any key and concurrent writes converge instead
of overwriting each other.

The store is a **first-class capability of the same runtime**, not a separate runtime and
not a library of actors:

- Actors stay single-owner: one node owns an actor, a replica backs it up.
- Store keys are **multi-master**: every node accepts a write, and CRDTs merge concurrent
  writes. There is no single owner whose loss makes a key unwritable.
- The store exposes plain keys **and distributed collections**: `CrdtMap` implements
  `java.util.Map`, `CrdtList` implements `java.util.List`. A collection is not one key; every
  field and every list element is its own CRDT key, so a collection scales with the cluster.
- The store is a **component of `OpenMeshNode`**: the node owns it, starts and stops it with
  its own lifecycle, and feeds it the same transport, membership, executors, logging and
  health. There is no second lifecycle, no separate membership poller, and no product
  boundary between the planes.
- The two planes may depend on each other: store code uses actor infrastructure directly, and
  actor code reaches the store through `ActorContext.store()`. They keep separate replication
  rules.

Why this shape: the runtime already owns placement, transfer, membership and failure
detection. A store is the natural second capability on that foundation, and the owner chose
availability over per-key linearizability. The project keeps its constraints: JDK only,
Java 21, off-heap data, hand-encoded wire format, explicit semantics. Internal classes are
split for readability and testing, not to isolate the store from the framework.

**Success for v1:** on a cluster with more nodes than the replica factor, a key or collection
entry written on any node is readable on every other node after convergence; killing a node
loses no data while a replica survives; a restarted node re-syncs its shards and converges;
randomized concurrent operations converge to identical state on every replica; a `CrdtMap`
and a `CrdtList` behave as their `java.util` interfaces say, with the documented snapshot and
atomicity limits.

## 2. Goals

1. Any node accepts any key or collection operation; callers do not route.
2. The keyspace is divided into fixed virtual shards; each shard has a replica set of size
   `R` (default 3, capped at the live store-node count), chosen by rendezvous hashing over
   the store-enabled live nodes.
3. Every supported type converges under concurrent writes: merge is idempotent, commutative
   and associative (strong eventual consistency).
4. A node loss loses no data while at least one replica survives; writes continue on the
   survivors; deltas for a temporarily unreachable replica are buffered as bounded hints and
   replayed.
5. A restarted or rejoining node receives the shards it owns and converges before it serves
   them; a node that was declared dead is fenced so it cannot resurrect stale data.
6. Reads can be served from a local ready replica; otherwise they are routed. A caller can
   request a merged read across the replica set.
7. `CrdtMap` and `CrdtList` implement `java.util.Map` and `java.util.List` over a collection
   whose entries are individually sharded, with `size()` and iteration served from an index
   that does not require a full keyspace scan.
8. Memory and frames are bounded; the store applies backpressure instead of silent eviction,
   and merge convergence is never sacrificed to the soft budget.
9. No new runtime dependency; `main` stays JDK-only.

## 3. Non-goals for v1

- Disk persistence, AOF/RDB, snapshots on stable storage. The store lives in RAM; a full
  cluster restart loses it. This matches the runtime's current position.
- Transactions, multi-key atomicity, distributed locks, linearizable compare-and-set.
  Multi-entry collection operations (`putAll`, `addAll`, `sort`) are not atomic as a group.
- Cross-replica read-your-writes. Consistency is strong eventual consistency; a caller can
  opt into an `awaitReplication` barrier.
- Redis wire compatibility (RESP), existing Redis clients, Lua, streams, modules. Those are
  later adapters, not v1.
- Sorted sets and HyperLogLog.
- Pub/sub (explicitly separate).
- Live subscriptions or change streams from a collection handle. Iterators are snapshots;
  `refresh()` re-reads. Pub/sub is the future mechanism for push.
- Dynamic membership or online rebalancing. Membership stays static, as today; shard
  ownership is derived from the configured node set.
- Authentication, TLS, multi-tenancy. The cluster is trusted in v0.
- Rack awareness, cross-datacenter placement, read/write quorum as a consensus mechanism.

## 4. Constraints

- **Static membership:** every node starts with the full peer list. Liveness comes from the
  existing heartbeat/incarnation machinery; a node marked dead is handled per the existing
  rejoin rules (see §6.7).
- **Transport:** length-prefixed frames, per-peer bounded queues, `HELLO` handshake. New
  message types are additive; unknown types are already skipped (forward compatibility).
- **Off-heap:** values and CRDT state live in direct buffers. The key index may hold only
  fixed-size handles (hash, offsets, lengths) on the heap in v1; it never holds values
  (recorded as a v1 trade-off in §12).
- **One runtime:** the store is a internal collaborator owned by `OpenMeshNode`, not
  a separate runtime. The node starts and stops it, feeds it membership and session events,
  and shares its transport, executors, logging and health. The collaborator keeps its own
  size-class allocator because actor state blocks are fixed-size, and it may run its own
  maintenance task on a node-owned scheduler. Splitting the implementation into classes is
  for readability and testability, not a product boundary. `ActorContext.store()` exposes the
  same store to actor code.
- **No quorum:** partitions are normal. The store resolves them by CRDT merge, not by
  blocking. Actor ownership keeps its existing `(epoch, nodeId)` rule.
- **Capacity is RAM:** the dataset must fit in the cluster's direct-memory budget times `R`.
- **Java 21**, `--release 21`, Maven, JUnit 5 test scope only.

## 5. Approaches considered

### 5.1 Owner-per-key (single writer)

Each key is an actor; writes go to the owner; the replica takes over on failure. CRDT is
used only to merge the two sides after a split.

- **Pro:** per-key read-your-writes, trivial consistency, reuses migration and failover.
- **Con:** a key is unwritable when its owner is unreachable; this is exactly the split-brain
  problem the owner wants gone for store data.
- **Decision:** rejected.

### 5.2 Full replication (every node holds every key)

Every write is applied locally and broadcast to all peers.

- **Pro:** simplest honest multi-master; no routing, hints, or rebalancing.
- **Con:** the dataset cannot exceed one node's RAM.
- **Decision:** rejected because the store must scale beyond a machine.

### 5.3 Sharded replica sets (chosen)

The keyspace is split into fixed virtual shards; each shard has `R` replicas chosen by
rendezvous hashing over the store-enabled live set. Any node accepts a write and routes it to
a ready replica of the key's shard. Deltas replicate within the shard's replica set; hints
cover temporarily unreachable replicas; anti-entropy repairs what hints miss.

- **Pro:** scales with node count; `R - 1` node failures tolerated; any node accepts writes;
  shards give anti-entropy, bootstrap, and fencing a tractable unit.
- **Con:** a coordinator/routing layer, hinted handoff, read repair and anti-entropy; more
  failure modes than 5.2.
- **Decision:** chosen by the owner. Sharding only buys capacity when `nodeCount > R`; with
  `nodeCount <= R`, every live node holds every shard.

### 5.4 Collections: one key per collection vs one key per entry

- **One store key per collection** (Redis hash/list model): the whole collection is one CRDT
  under one replica set. Simple and compact, but bounded by one entry's size and one replica
  set's throughput.
- **One store key per entry** (chosen): each field/element is its own CRDT key, sharded
  independently. A collection scales with the cluster, writes spread over replica sets, and a
  hot field does not block the rest. The price is an index for `size()` and iteration, plus
  non-atomic multi-entry operations.
- **Decision:** one key per entry, chosen by the owner.

## 6. Semantics (the contract)

### 6.1 Shards, keys, placement, readiness

- **Shards.** The keyspace is divided into `shardCount` fixed virtual shards (default 1024,
  power of two, identical on every store node). `shard(key) = hash64(internalKey) mod
  shardCount`. All keys in a shard share one replica set, which makes bootstrap, digest,
  repair and fencing shard-scoped.
- **Replica set.** `replicas(shard) = top R of rendezvousHash(shardId, storeEnabledLive
  Nodes)`. The hash is stable and pure. `R` is capped at the number of store-enabled live
  nodes. Different live views may compute different sets; hints and anti-entropy reconcile
  them.
- **User keys.** An opaque byte string, 1 to 256 bytes; convenience overloads accept
  `String` (UTF-8). Keys are rendered bounded and quoted in logs.
- **Internal keys.** Namespaced so a user key can never collide with a collection entry:

  | Namespace | Meaning |
  |---|---|
  | `0x01` | plain store key |
  | `0x02` | map entry |
  | `0x03` | list element |
  | `0x04` | collection metadata |
  | `0x05` | collection index bucket |

  A plain key is `0x01 + userKey`. A collection entry embeds the collection key, generation,
  and field/position identity. Internal keys are capped at 1 KiB.
- **Entry bounds.** A value is bounded by `maxValueBytes` (default 1 MiB); an entry by
  `maxEntryBytes` (default 1 MiB); index buckets have `maxIndexEntryBytes` (default 4 MiB).
- **Type envelope.** Every entry carries `(type, typeHlc)`. The type is immutable for a live
  key; a conflicting local write is rejected with `TypeMismatch`. Under a merge, the entry
  with the higher `typeHlc` wins and the loser's state is discarded (§6.2). A delete followed
  by a recreate with a new type is an LWW type change.
- **Readiness.** Every `(node, shard)` is `UNBOOTSTRAPPED`, `SYNCING` or `READY`.
  - A node serves reads and applies forwarded writes for a shard only when `READY`.
  - On startup a replica is `UNBOOTSTRAPPED`; it becomes `SYNCING` by fetching the shard from
    a `READY` replica, then `READY`.
  - If no replica of a shard is `READY` (cold cluster), the accepting replica seeds the shard
    with the first write and becomes `READY`. Concurrent seeds with different types are
    resolved by the type envelope.
  - A node that is not in the shard's replica set does not serve it. If it still holds a
    READY shard after a view change it may apply a forwarded write for availability, but it
    answers `NotReplica` when it is not READY so the coordinator re-routes.

### 6.2 CRDT types

All types carry a per-entry **version vector** `{originKey -> seq}` and are mergeable.

| Type | Semantics | Operations |
|---|---|---|
| `BYTES` | Last-writer-wins register; winner by HLC `(physicalMillis, logical, nodeId)` | `put`, `get`, `delete` |
| `COUNTER` | PN-Counter: per-origin positive/negative counts; merge takes per-origin max | `incr`, `decr`, `get` |
| `SET` | OR-Set (add-wins); each add carries a dot `(originKey, seq)`; remove removes observed dots | `add`, `remove`, `members`, `contains` |
| `MAP` | A collection; each field is its own `BYTES` entry, plus index members | `java.util.Map` |
| `LIST` | A collection; each element is its own `BYTES` entry with a sortable position, plus index members | `java.util.List` |

- **Origin identity.** `originKey = (nodeId, storeEpoch)` distinguishes process lives. A
  restarted node gets a new `storeEpoch`, so its sequence counter never collides with the
  previous life. The version vector is keyed by `originKey`; old epochs are dropped once the
  shard is converged and fenced.
- **Clock.** A per-node hybrid logical clock (HLC) stamps LWW decisions. It is monotonic and
  bounded; clock skew can change which write wins but never prevents convergence.
- **Type merge.** The type envelope is an LWW register on `typeHlc`. Same type: normal CRDT
  merge. Different type: the higher `typeHlc` wins and the other state is discarded. A late
  delta carrying an older `typeHlc` is ignored. This is the only way to keep convergence when
  a partition deletes and recreates a key with a new type; the data of the losing side is
  lost by design and documented.
- **Deltas.** A write produces a delta carrying its `originKey` and a monotonically increasing
  sequence. Duplicate or older deltas (`seq <= versionVector[originKey]`) are ignored.
- **Full state.** Sync, repair, and read-merge exchange a full entry state (type, typeHlc,
  state bytes, version vector, expiry). Merge is state-based and idempotent.

### 6.3 Expiry (TTL)

- Every entry has a **deadline register** `(deadlineMillis, hlc)`, merged independently of the
  value.
- `put`/`set` clear the deadline unless the caller passes a TTL. `incr`, `add`, `hset` and
  collection entry writes **preserve** an existing deadline.
- `expire` sets it; `persist` clears it with a newer HLC (this can resurrect an
  expired-but-still-in-memory entry).
- After the deadline, reads treat the entry as absent. A write after the deadline resurrects
  it with a newer HLC.
- Physical reclamation does not happen at the deadline: the entry becomes a tombstone and is
  reclaimed by the tombstone GC (§6.9). This keeps a replica that has not yet observed the
  expiry from resurrecting it.

### 6.4 Collections

`CrdtMap<K,V>` and `CrdtList<E>` are handles on a logical collection, not one store entry.

**Identity and keys**

- A collection is named by one user key, e.g. `user:42` or `jobs`. The handle validates the
  type once and caches it.
- Every map field `f` is a `BYTES` entry keyed by `(collection, generation, f)`.
- Every list element is a `BYTES` entry keyed by `(collection, generation, position, id)`,
  where `position` is a sortable fractional index (LSEQ/Logoot style) and `id` breaks ties
  deterministically between concurrent inserts at the same position.
- A **metadata entry** per collection holds the type, the **generation**, optional tail/head
  positions and a size estimate.
- A **generation** is a monotonic 64-bit value. `clear()` bumps it. Entries from older
  generations are invisible and are reclaimed by a background sweep, so `clear()` is O(1).

**Index**

- The index is a set of **buckets** (default 256, fixed in v1). Bucket `b` holds an OR-Set of
  member identities (field names, or `position + id`) for keys whose stable hash maps to `b`.
- `put`/`add` writes the entry and adds the member; `remove` tombstones the entry and removes
  the member. The two writes are not atomic as a pair; convergence repairs the difference.
  Iteration always re-checks the entry, so a stale index member cannot invent a value.
- `size()` is the number of live members across buckets. It is eventually consistent.
- The fixed bucket count bounds per-bucket size for collections up to roughly one million
  entries with the default caps. A collection that would exceed the per-bucket cap is
  rejected with `CollectionTooLarge`; adaptive splitting is a later version.

**Map semantics**

- `put(field, value)`: one entry write plus one index add. It returns the previous value only
  when the caller asks (one extra read); otherwise `null`.
- `get(field)`: one key read. `containsKey`: one read. `size`/`isEmpty`: index count.
- `remove(field)`: tombstone the entry and remove the index member.
- `keySet`, `values`, `entrySet`: a **snapshot** built from the index buckets and live
  entries; read-only views. `iterator()` is a snapshot iterator.
- `putIfAbsent`, `replace`, `compute*`, `merge`: read-modify-write on the replica that owns
  the field. Atomic per entry on that replica, **not** cluster-atomic across replicas;
  documented.
- `putAll` is a non-atomic loop; `clear` bumps the generation. `equals`, `hashCode`,
  `toString` operate on a snapshot.

**List semantics**

- `add(e)` appends after the tail position; `add(i, e)` reads a sorted position snapshot and
  inserts between neighbours. Concurrent inserts at the same gap get distinct positions and
  a deterministic order.
- `get(i)`, `set(i, e)`, `remove(i)` resolve `i` against a sorted position snapshot.
- `size`, `isEmpty`, `contains`, `indexOf`, `iterator`, `toArray`: snapshot over the index and
  live entries.
- `subList` returns a read-only snapshot; mutating through it throws
  `UnsupportedOperationException`. `sort` is rejected because a cluster-wide reorder cannot be
  atomic; callers rebuild the list.
- `addAll`, `removeAll`, `retainAll` are non-atomic as a group; `clear` bumps the generation.
- Arbitrary index access is O(n) network work for large lists (Redis `LINDEX` has the same
  shape); snapshot iteration is the efficient path.

**Interface honesty**

- The classes implement `java.util.Map` and `java.util.List`. Methods that cannot be given
  honest cluster semantics throw `UnsupportedOperationException` and are listed in the class
  Javadoc and tests; none is silently wrong.
- `null` keys, fields and values are rejected. `get` returns `null` for an absent key and
  throws `Unavailable` when no replica can answer.
- Values use a `ValueCodec<V>`: built-ins for `byte[]`, `String`, `Long`, and Java records via
  `Codecs.record(Class<R>)`; custom codecs are supported. The record codec is
  reflection-based over the record components and supports primitives, `String`, `byte[]`,
  `enum`, `UUID` and nested records. The encoded bytes are opaque to the store, so a record
  schema change is an application-level value migration, not a store migration. A codec must
  be registered on every node that can read the collection.
- A handle is stateless between calls; two handles converge through the store. Snapshot views
  materialize on demand.

### 6.5 Write path and deduplication

- The **accepting node** (the first hop) stamps the operation with `opId = (nodeId,
  storeEpoch, seq)` from a monotonic per-process counter. It never reassigns the origin when
  forwarding; all retries carry the same `opId`.
- The target applies the delta under the key lock, records `seq` in the entry's version
  vector, and acknowledges. A duplicate `opId` (retry) is a no-op.
- If the accepting node is not a replica, it forwards to the first `READY` replica in hash
  order; that replica applies and becomes the delta's target. The caller is acknowledged when
  one replica has applied.
- The delta is replicated to the remaining live replicas in per-origin order, retrying until
  acknowledged or the replica is declared dead.
- For a dead replica, a bounded hint `(target, shard, delta, expiresAt)` is stored and
  replayed after the peer returns (unless the peer is fenced; then it is discarded).
- `awaitReplication(key, n, timeout)` returns when `n` replicas (including the applying one)
  acknowledge the delta. It does not imply disk durability.
- Acknowledged means "in the RAM of at least one node". If that node dies before another
  replica receives the delta, the write is lost; the barrier is the only stronger promise.
- Client-level retries without an idempotency key can double-apply (notably `incr`); the
  retry is idempotent per `opId`, not per caller intent. An idempotency key is future work.

### 6.6 Read path

- If the node holds the key in a `READY` shard, return the local state (`LOCAL`, default).
- Otherwise forward to the first `READY` replica (`ONE`).
- `MERGED` queries all reachable `READY` replicas and merges their full states; this is
  always safe for a CRDT and performs read repair.
- Collection snapshots use **batch reads**: the handle routes each index bucket and entry to
  its first `READY` replica and collects the results, bounded by key count and bytes.
- If no replica is reachable for a required key, fail with `Unavailable`. "Not found" is only
  reported when a replica actually answered.
- Reads on one replica are monotonic: merges only add information, and LWW keeps the maximum
  timestamp. Reads across replicas are not ordered.

### 6.7 Failure, restart, membership, fencing

- **Node death:** the live set shrinks; shard replica sets recompute with `R` capped at the
  live count. Surviving replicas keep serving. Hints for the dead node are kept until
  `hintTtlMs` (default 10 minutes), then dropped; anti-entropy is the fallback.
- **Restart (new process):** a new `storeEpoch` is advertised in `STORE_HELLO`. Peers detect
  it, discard the node's previous epoch, and the node starts empty. For every shard it owns it
  syncs from a `READY` replica before serving; no tombstone from the previous life can be
  resurrected because the old epoch is no longer in any version vector (old-epoch vectors are
  dropped once the shard is fenced and converged).
- **Resume after being declared dead (same process, same epoch):** peers that declared the
  node dead mark it **fenced**. On reconnect they send a `STORE_RANGE_SYNC` with reason
  `FENCE`; the returning node discards its data for the shards it owns and resyncs from live
  replicas before serving. Hints queued for it are discarded. This is the anti-resurrection
  guarantee: a node that was out long enough for tombstones to be collected can never push
  the old values back.
- **Short disconnect (never declared dead):** no fence. Hints replay and delta catch-up
  resumes; no full resync.
- **Tombstone GC:** per shard, tombstones and OR-Set dots are collected only when every
  current replica acknowledges a version vector that dominates them and the tombstone is
  older than `tombstoneGraceMs`. A fenced node is not a current replica, so fencing makes this
  safe.
- **Live-set change:** a node newly entering a shard's replica set is `SYNCING`, fetches the
  shard from a `READY` replica, then becomes `READY`. A node leaving the set stops serving
  after a grace and stays as a bootstrap donor until the new set is `READY`, then frees the
  shard. If no `READY` replica remains, the first write seeds the shard (§6.1).
- **Partition:** both sides keep accepting writes. When the partition heals, deltas merge.
  Counters and add-wins sets merge exactly; LWW registers and the type envelope resolve by
  HLC. This is the intended AP behaviour and replaces the actor plane's split-brain caveat
  *for store data*.
- **Static membership:** adding or removing a node requires restarting all nodes with the new
  peer list, as today. On restart each node recomputes shard ownership and resyncs. No online
  rebalance in v1.
- **Whole cluster restart:** the store is empty. Documented as a non-goal.

### 6.8 Capacity, budget, and merge overflow

- Per-node `storeMemoryBytes` (default 256 MiB) is the **soft budget**; `mergeHeadroomBytes`
  (default 10%) is the additional room merges may use; the hard ceiling is their sum.
- Local writes that would exceed the soft budget are rejected with `StoreFull`. Expired and
  old-generation entries may be reclaimed first.
- Incoming deltas and merges are **never dropped** for budget reasons: convergence has
  priority. They may push usage into the headroom. At the hard ceiling the node stops
  accepting new local writes (`StoreFull`) and pauses bulk anti-entropy repair until space
  frees; it still applies small deltas.
- If a single entry would exceed `maxEntryBytes` after a merge, it may grow to
  `maxMergedEntryBytes` (default 2× `maxEntryBytes`); beyond that the shard is marked
  `DEGRADED`, the node logs `EntryTooLarge`, and it stops accepting writes for that entry while
  keeping the converged state. The alternative (dropping the merge) would break convergence.
- Outbound deltas and hints use the existing bounded per-peer queues. Dropped deltas are
  repaired by anti-entropy; drops are accounted and logged at a bounded rate.
- Hints are bounded by count and bytes; the oldest are dropped first.

### 6.9 Anti-entropy

- Each pair of store nodes exchanges a compact digest for the shards where both are replicas:
  a root hash plus a per-shard state hash (default 1024 × 8 bytes, chunked). The exchange is
  idle-silent when the root hashes match and runs at most once per `antiEntropyIntervalMs`
  (default 10 s, jittered).
- A mismatching shard is compared at key granularity (chunked digests with a cursor); a
  mismatching key triggers a full-state exchange and merge.
- Per-origin sequence gaps trigger a pull of the missing delta range or a full state for the
  affected keys.
- Digest chunks and repairs are paced against the outbound queue, like the directory
  bootstrap, so anti-entropy cannot starve live traffic.
- Old-generation collection entries are reclaimed by a bounded background sweep once the new
  generation is acknowledged by every replica; the sweep is paced and interruptible.

### 6.10 Store participation

- The store is a cluster-wide mode: every node that should hold data enables it with the same
  `replicaFactor` and `shardCount`. Placement runs over **store-enabled live nodes only**.
- After the normal `HELLO`, store peers exchange `STORE_HELLO(storeEpoch, replicaFactor,
  shardCount, codecs)`. A peer without the store is not a replica candidate. A `replicaFactor`
  or `shardCount` mismatch is a configuration error: the node logs `ERROR`, excludes the peer
  from placement, and refuses store traffic to it. The design does not attempt to reconcile
  mismatched topologies.
- A node without the store has no `store()` API; the actor plane works unchanged.
- Every cluster test enables the store on all nodes and asserts the handshake.

### 6.11 Errors and observability

- Errors: `Unavailable` (no ready replica reachable), `StoreFull` (budget), `NotReplica`,
  `CollectionTooLarge`, `EntryTooLarge`, `TypeMismatch`, `KeyTooLarge`, `ValueTooLarge`,
  `Timeout`, and documented `UnsupportedOperationException` cases.
- Metrics are part of the node's own health snapshot: `NodeHealth` carries a nullable
  `StoreStats`, `STATUS` prints a store summary, and the `STORE` command prints the detail:
  `storeKeys`, `storeBytes`, `storeShards`, `storeReadyShards`, `storeSyncShards`,
  `storeReplicas`, `storeDeltasOut`, `storeDeltasDropped`, `storeHints`, `storeHintBytes`,
  `storeRepairs`, `storeRepairAgeMs`, `storeDigestBytes`, `storeCollections`,
  `storeIndexBytes`, `storeSweeps`.
- Log lines follow the existing `<ISO-8601 UTC> <LEVEL> <message>` format; keys are quoted
  and truncated; no user bytes are logged raw.

## 7. Architecture

`OpenMeshNode` is one runtime with one lifecycle. It owns both planes and a single
transport, membership view, executor set, logging setup and health snapshot.

```
OpenMeshNode (one lifecycle, one membership, one transport)
├── actor plane
│   ├── Directory        actorId -> Placement{node, epoch}
│   ├── ActorCell        behavior + off-heap state + mailbox + version
│   ├── Replicator       dirty durable actors -> STATE_SYNC
│   └── FailureDetector  heartbeats, promotion
├── Store (internal collaborator, owned by the node)
│   ├── StoreHandshake   STORE_HELLO, storeEpoch, R, shardCount
│   ├── StoreMembership  live set, enabled nodes, fenced set (fed by the node)
│   ├── Ring             shard -> replica set
│   ├── Shards           per-node readiness, generation
│   ├── Keyspace         shard -> key -> CrdtEntry (off-heap state)
│   ├── Crdt             bytes, counter, or-set, type envelope, HLC, version vector
│   ├── Collection       CrdtMap, CrdtList, index buckets, generations
│   ├── DeltaLog         per-origin sequence, per-peer cursors, hints
│   ├── AntiEntropy      shard digests, full-state repair, pacing
│   └── StoreAllocator   direct buffers, size classes, bounded budget
└── TcpTransport         shared by both planes
```

The public store types live in `org.openmesh.vm.store`; the collaborator and its internals
are implementation classes. `OpenMeshNode` calls `store.onPeerConnected`,
`store.onPeerDisconnected`, `store.onHeartbeat`, `store.onLeave` and
`store.onMessage` from its existing handlers, so the store never polls membership on its own.
It sends through the node's `send` path and receives on the node's inbound queues. The node's
`health()` includes the store snapshot, and `STATUS` prints a store summary.

## 8. API and CLI

### 8.1 Java API

```java
OpenMeshNode node = OpenMeshNode.builder("a", 7001)
        .peer("b", "127.0.0.1", 7002)
        .store(StoreOptions.builder()
                .replicaFactor(3)
                .shardCount(1024)
                .memoryBytes(256L << 20)
                .maxValueBytes(1 << 20)
                .build())
        .build();

ClusterStore store = node.store();

// plain keys
store.put("user:42:name", "Ada");
store.incr("page:home:views", 1);

// distributed collections: java.util interfaces
CrdtMap<String, String> user = store.map("user:42", Codecs.utf8());
user.put("name", "Ada");          // entry key user:42 + field "name"
user.put("city", "Berlin");
user.get("name");                 // one key read
user.size();                      // index buckets
user.entrySet();                  // snapshot
user.compute("visits", (k, v) -> v == null ? "1" : String.valueOf(Long.parseLong(v) + 1));

CrdtList<String> jobs = store.list("jobs", Codecs.utf8());
jobs.add("build");
jobs.add(0, "lint");
jobs.get(1);
jobs.remove(0);
jobs.stream().toList();           // one sorted snapshot

record User(String name, int age) {}
CrdtMap<String, User> users = store.map("users", Codecs.record(User.class));
users.put("ada", new User("Ada", 36));
User ada = users.get("ada");
```

- `CrdtMap<K,V> implements java.util.Map<K,V>` and `CrdtList<E> implements java.util.List<E>`
  (concrete classes, documented subset; see §6.4).
- Overloads exist for `byte[]`, `String` and `Long`; records and custom values use a
  `ValueCodec<V>` (`Codecs.record(...)` for records).
- Calls are synchronous with the node's call timeout; an async variant can be added later.
- `ReadMode`: `LOCAL`, `ONE`, `MERGED`.
- The store is opt-in. `node.store()` throws `IllegalStateException` when not configured.

Actor code uses the same store through its context:

```java
public final class CounterActor implements Actor {
    public void onMessage(ActorContext ctx, Message msg) {
        ctx.store().incr("page:home:views", 1);
    }
}
```

`ActorContext.store()` returns the node's `ClusterStore`; it throws `IllegalStateException`
when the store is not enabled. A behavior may also hold a final `ClusterStore` reference; the
context method is the recommended surface for third-party code.

### 8.2 CLI (demo harness)

```
PUT <key> <value>        GET <key>          DEL <key>
INCR <key> <delta>
MPUT <coll> <f> <v>      MGET <coll> <f>    MDEL <coll> <f>   MSIZE <coll>
LPUSH <coll> <v>         LGET <coll> <i>    LSET <coll> <i> <v>
LREM <coll> <i>          LSIZE <coll>       LRANGE <coll> <from> <to>
EXPIRE <key> <seconds>   TTL <key>
STORE                    (memory, keys, shards, collections, hints, repairs, sweeps)
```

Output stays ASCII and bounded, like the actor commands.

### 8.3 Wire protocol

Additive frame types (type bytes 23-35, after the actor plane and the session-host frames):

| Type | Fields | Direction |
|---|---|---|
| `STORE_HELLO` | nodeId, storeEpoch, replicaFactor, shardCount, codecIds | connect |
| `STORE_OP` | opId{node, epoch, seq}, key, opcode, delta | coordinator -> replica |
| `STORE_OP_ACK` | key, opId, ok, error | replica -> coordinator |
| `STORE_READ` | key, requestId, mode | requester -> replica |
| `STORE_READ_REPLY` | requestId, found, type, typeHlc, state, versionVector, deadline | replica -> requester |
| `STORE_READ_BATCH` | requestId, mode, keys, maxBytes | requester -> replica |
| `STORE_READ_BATCH_REPLY` | requestId, entries, truncated | replica -> requester |
| `STORE_SHARD_DIGEST` | syncId, rootHash, shardHashes | replica -> replica |
| `STORE_KEY_DIGEST` | syncId, shard, cursor, entries | replica -> replica |
| `STORE_STATE` | syncId, key, type, typeHlc, state, versionVector, deadline | replica -> replica |
| `STORE_STATE_ACK` | syncId, key, versionVector | replica -> replica |
| `STORE_RANGE_SYNC` | syncId, reason, shardFrom, shardCount, phase, entries | donor -> returning node |
| `STORE_RANGE_SYNC_ACK` | syncId, shardFrom, shardCount, phase | returning node -> donor |

- All strings and arrays are length-prefixed with the existing `Codec` conventions and
  validated against bounds before allocation.
- Sender identity comes from the session, never from payload fields.
- Unknown store frame types are skipped like unknown actor types.
- Batch and digest frames are bounded by key count and bytes; the sender splits, and a reply
  that would exceed the bound is truncated with the flag set.
- `STORE_HELLO` is exchanged once per session after the normal `HELLO`; without it a peer is
  not store-eligible.

## 9. Threading and flow control

- Store ops arrive on the peer's inbound **data** queue and are applied on a per-peer serial
  executor, preserving per-origin order and not blocking heartbeats. Reads use the
  **control** path so a read cannot be starved by a delta backlog.
- A separate virtual-thread executor runs store callbacks and client waits; a separate
  scheduled executor runs anti-entropy, hint replay, expiry sweeping, and old-generation
  reclamation. Neither shares the actor scheduler or the replication tick.
- Key locks are per-key (striped or per-entry); there is no global store lock. Shard readiness
  changes take a per-shard lock, not the global one.
- Collection snapshots fan out batch reads across peers and merge them on the calling thread;
  the fan-out is bounded by a concurrency limit so one huge `entrySet()` cannot saturate the
  node.
- Anti-entropy and range sync are paced against outbound queue pressure.

## 10. Testing and acceptance

All cluster tests use real TCP and ephemeral ports. Timing assertions poll with deadlines;
state assertions converge with a deadline rather than a fixed sleep.

### 10.1 Unit

- `CrdtRegisterTest`, `CrdtCounterTest`, `CrdtSetTest`: merge is idempotent, commutative,
  associative; encode/decode round-trips; bounds reject oversize input.
- `TypeEnvelopeTest`: same-type merge, LWW type change, late old-type delta ignored.
- `HlcTest`: monotonicity, tie-break, skew handling.
- `RingTest`: deterministic shard replica sets; `R` cap; shard spread.
- `StoreAllocatorTest`: size classes, reuse zeroes memory, budget enforcement, close.
- `CollectionKeyTest`: namespace separation, generation, field/position encoding, bounds.
- `PositionTest`: LSEQ ordering, concurrent inserts at the same gap, tombstone skipping.
- `TtlTest`: put clears/keeps deadline per rule, expire/persist, post-expiry write.
- `RecordCodecTest`: round-trip primitives, `String`, `byte[]`, `enum`, `UUID` and nested
  records; unsupported component types are rejected; encoded size respects the value bound.

### 10.2 Convergence

- `ConvergencePropertyTest`: for each type, apply randomized operations from several
  simulated replicas with random reorder, duplication, and drop; then exchange full state;
  assert all replicas are identical. Seeded for reproducibility.
- `CollectionConvergenceTest`: concurrent `put`/`remove` on the same field, concurrent
  `add(i)` at the same gap, `clear` racing with writes; assert deterministic convergence.
- `DeltaGapTest`: lost delta is detected by sequence gap and repaired.
- `TombstoneGcTest`: delete converges after GC; a fenced rejoining node cannot resurrect it.
- `DedupeTest`: a retried `STORE_OP` with the same `opId` applies once; a counter increments
  exactly once across retries.
- `MergeOverflowTest`: merges are applied into the headroom; the hard ceiling rejects new
  writes without dropping merges.

### 10.3 Cluster (real nodes)

- `StoreShardingTest`: 5 nodes, `R = 3`; write on A, read on E; assert the shard owner set and
  that the merged read matches.
- `StoreFailoverTest`: 5 nodes, `R = 3`; write, kill one replica holder, write again, read on
  another node; assert both writes survive.
- `StoreRestartTest`: restart a node; assert it resyncs its shards and serves the current
  values.
- `StoreFenceTest`: declare a node dead, collect a tombstone while it is out, let it resume
  without restarting; assert it discards its shards, resyncs, and does not resurrect the
  deleted key.
- `StoreHintTest`: make a replica unreachable, write, restore it (short disconnect, no
  fence), assert the hint replay converges.
- `StoreAntiEntropyTest`: drop deltas on one peer, wait for digest repair, assert
  convergence.
- `StorePartitionTest`: simulate a partition by dropping frames between groups, write on both
  sides, heal, assert CRDT convergence (counter sum, set union, LWW winner, type envelope).
- `StoreBudgetTest`: fill the soft budget; writes fail with `StoreFull`; merges still apply;
  expired keys are reclaimed.
- `StoreTypeTest`: type mismatch, oversized key/value, unknown key, unavailable replica.
- `StoreHandshakeTest`: a peer without the store or with a different `R`/`shardCount` is
  excluded and logged; the store still works with the remaining eligible peers.
- `StoreReadinessTest`: a cold shard seeds on first write; a new replica syncs before serving.
- `ActorContextStoreTest`: a behavior writes through `ctx.store()` and reads the same key
  through `node.store()`; a node without the store throws from `ctx.store()`.
- `StatusStoreSummaryTest`: `health()` and `STATUS` include the store summary when enabled and
  report the store as off when disabled.
- `MapInterfaceTest`: every supported `java.util.Map` method against a 3-node cluster;
  snapshot iteration; non-atomic `compute` documented; unsupported methods throw.
- `ListInterfaceTest`: ordered adds, index inserts, concurrent inserts, `subList`/`sort`
  rejection, iteration order.
- `CollectionShardingTest`: a 10k-entry map spans many shards; `size()` and `entrySet()` match
  after convergence.
- `CollectionClearTest`: `clear()` bumps the generation, old entries disappear, the sweep
  reclaims them, concurrent writes are fenced.
- `CollectionTooLargeTest`: a collection that exceeds the index bucket cap is rejected.
- `ProcessStoreIT`: three JVMs with `R = 2`; write a map and a list, `destroyForcibly()` one,
  read on the survivor, restart, converge.

### 10.4 Acceptance matrix (new)

| ID | Criterion | Test |
|---|---|---|
| S1 | Any node accepts a write for any key and the value converges on every node | `StoreShardingTest` |
| S2 | Shards have `R` replicas and `R` caps at the live count | `RingTest` |
| S3 | Concurrent writes merge per type (counter sum, set union, LWW winner) | `ConvergencePropertyTest`, `StorePartitionTest` |
| S4 | Killing one replica holder loses no acknowledged data | `StoreFailoverTest` |
| S5 | A restarted node resyncs its shards and serves current values | `StoreRestartTest` |
| S6 | A fenced node cannot resurrect deleted data | `StoreFenceTest` |
| S7 | Hints replay and anti-entropy repairs dropped deltas | `StoreHintTest`, `StoreAntiEntropyTest` |
| S8 | A partition heals without manual repair and converges | `StorePartitionTest` |
| S9 | The soft budget is enforced; merges are never dropped | `StoreBudgetTest`, `MergeOverflowTest` |
| S10 | Oversized input, type conflicts and topology mismatches are rejected | `StoreTypeTest`, `StoreHandshakeTest` |
| S11 | Three real JVMs survive a forced kill and converge after restart | `ProcessStoreIT` |
| S12 | A `CrdtMap` implements `java.util.Map` over sharded entries with snapshot semantics | `MapInterfaceTest` |
| S13 | A `CrdtList` implements `java.util.List` with deterministic ordering under concurrent inserts | `ListInterfaceTest` |
| S14 | Collection size and iteration match after convergence | `CollectionShardingTest` |
| S15 | `clear()` is O(1), fences old generations, and is reclaimed | `CollectionClearTest` |
| S16 | Unsupported collection operations fail loudly, never silently | `MapInterfaceTest`, `ListInterfaceTest` |
| S17 | Records round-trip through the built-in codec inside plain keys and collections | `RecordCodecTest` |
| S18 | Actors reach the store through `ActorContext.store()` | `ActorContextStoreTest` |
| S19 | Node health and `STATUS` include the store summary | `StatusStoreSummaryTest` |

## 11. Documentation changes

- `docs/specs/SPEC-openmesh-vm.md`: new §2.8 (store semantics, shards, collections), new frame
  types in §3.1, store commands in §5, `org.openmesh.vm.store` in §6, store rows in §11 and
  the acceptance matrix.
- `docs/intent/openmesh-vm.md`: the outcome becomes "an actor runtime **and** a cluster-wide
  CRDT store with distributed `Map`/`List` collections"; record the date and the
  multi-master / one-key-per-entry / sharded decisions.
- `README.md`: new design pillar ("the runtime owns a data plane as well as an actor plane"),
  store quick start, limitations (no disk, eventual consistency, no transactions, snapshot
  iterators, O(n) list index access, soft memory budget).
- `tasks/plan.md` / `tasks/todo.md`: add the store plan only after this design is approved.

## 12. Risks and accepted limitations

| Risk | Impact | Decision |
|---|---|---|
| No disk | Whole-cluster restart loses the store | Explicit non-goal; matches runtime |
| LWW clock skew | A write with a skewed later clock wins | HLC bounds it; convergence is unaffected |
| Type change under partition | The losing type's data is discarded | LWW type envelope; documented |
| No transactions | Multi-entry operations are not atomic | Non-goal; documented per method |
| Two writes per collection mutation | Double the delta traffic | Accepted; batching and pipelining mitigate |
| Index buckets are CRDT sets | A hot collection concentrates writes on a few buckets | Fixed bucket count; `CollectionTooLarge` beyond the cap |
| Iteration is a scatter-gather | `entrySet()` on a huge map is expensive | Snapshot + batched reads + concurrency cap |
| List index access is O(n) | `get(500k)` is slow | Snapshot iteration is the efficient path; Redis has the same shape |
| Snapshot iterators | Mutating through a view is limited | Documented; live views are future pub/sub work |
| `compute`/`merge` are not cluster-atomic | Lost update under concurrency | Documented; per-entry atomic on one replica |
| Soft budget overshoot | Merges can exceed the soft budget into the headroom | Hard ceiling stops new writes; merges are never dropped |
| One entry can exceed its cap after merge | DEGRADED shard entry | Accepted up to `maxMergedEntryBytes`; then writes stop for that entry |
| Fencing a resumed node forces a full resync | Cost after a long pause | Required for anti-resurrection; short disconnects skip it |
| Tombstone/dot growth | Memory growth for delete-heavy workloads | GC after full replica ack + grace; fencing makes it safe |
| Shard hot spot | One shard's replica set saturates | Shard count is fixed; document; future split |
| Hint loss | A dead replica misses deltas | Anti-entropy repairs; hints are an optimization |
| Heap key index (v1) | GC pressure at very large key counts | Index holds only fixed handles; values stay off-heap |
| No auth | Any member can write any key | Cluster is trusted v0; same as actor plane |
| Store disabled by default | Users must opt in | Avoids changing existing nodes and memory footprint |

## 13. Builder's discretion

The builder may decide without another design round:

- Exact internal key layouts, size classes, allocator implementation, and whether the key
  index is a heap map or an off-heap table (values stay off-heap either way).
- The 64-bit hash functions for shard selection and rendezvous/bucket selection, as long as
  they are stable, fast and documented.
- The LSEQ position alphabet and generation encoding, HLC encoding, digest hash, chunk sizes,
  queue and hint bounds, dedupe window, and timer jitter.
- Default `STATUS` field names and log wording within the existing format.
- API naming (`CrdtMap`, `CrdtList`, `ClusterStore`) and the exact `ValueCodec` surface.
- The exact list of unsupported `java.util` methods, provided each one is documented and
  tested and none is silently wrong.
- Whether the index bucket count is fixed at 256 or adaptive, as long as the documented
  collection size cap is enforced.
- The exact test helper used to simulate partitions and restarts.

The builder must not change without a new design round:

- Fixed virtual shards with `R` replicas (approach 5.3), multi-master acceptance, and the
  CRDT merge semantics.
- One key per collection entry (approach 5.4) and the distributed `Map`/`List` interface.
- The fencing rule for a node declared dead, and the anti-resurrection guarantee.
- No disk persistence; no silent eviction; no transactions; no RESP in v1.
- Static membership and the restart/rejoin shard-resync rule.
- Store data off-heap, JDK-only, and the store being a component of `OpenMeshNode` with one
  lifecycle. Internal classes may be split, but the store is not a separate runtime.
- The wire compatibility rule for unknown message types.

## 14. Owner decisions (resolved 2026-12-01)

| Decision | Choice |
|---|---|
| Persistence | **RAM only.** A full-cluster restart loses the store; disk is not part of v1. |
| Client surface | **Java API plus the internal binary protocol.** No RESP adapter and no Redis client compatibility in v1. |
| Scale | **Confirmed:** a few hundred MiB per node, one million keys per node, collections up to roughly one million entries. |
| Collection values | **`byte[]`, `String`, `Long`, Java records and custom `ValueCodec<V>`.** The record codec is part of v1. |
| Store ownership | **Part of `OpenMeshNode`.** A internal collaborator owned by the node, one lifecycle, shared transport/membership/executors/health. `ActorContext.store()` is public API. |
