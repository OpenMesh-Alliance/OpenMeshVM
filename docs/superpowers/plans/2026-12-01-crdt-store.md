# Cluster-wide CRDT Store Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a cluster-wide, multi-master CRDT store to OpenMeshVM: plain keys plus `java.util.Map`/`java.util.List` collections, sharded across static nodes with `R` replicas per shard, converging under partitions and node loss.

**Architecture:** A new `org.openmesh.vm.store` package holds the store data plane. The keyspace is split into fixed virtual shards; each shard has `R` replicas chosen by rendezvous hashing over store-enabled live nodes. Writes are origin-stamped deltas replicated to the shard's replicas; reads are local, routed, or merged; hints and shard-scoped anti-entropy repair gaps. Collections are built on top of the same byte-key CRDT entries: one key per field/element, plus OR-Set index buckets.

**Tech Stack:** Java 21, Maven wrapper, JUnit 5, hand-encoded wire codec, JDK-only runtime, off-heap direct buffers.

**Spec:** [`docs/superpowers/specs/2026-12-01-crdt-store-design.md`](../specs/2026-12-01-crdt-store-design.md)

## Global Constraints

- Java 21 language level, built with `--release 21`; Maven wrapped as `.\mvnw.cmd`.
- Runtime dependencies: none. JUnit 5 is test-scoped only.
- No `Unsafe`, no `java.lang.foreign.Arena`, no third-party allocator.
- Store values and CRDT state live off-heap in direct buffers; heap objects are transient decodes.
- Wire frames are hand-encoded, length-prefixed, and must not exceed `Codec.MAX_BYTES`.
- Unknown wire message types decode to `WireMessage.Unknown` and are skipped.
- Static membership; no disk persistence; no transactions; no RESP; no silent eviction.
- All cluster tests use real TCP on ephemeral ports and `TestSupport.await` with deadlines.
- Commit after every task. Tests are run with `.\mvnw.cmd test -Dtest=<Class>` from `OpenMeshVM/`.

## Review Focus

These are the inputs and conditions the spec implies but whose tests are easy to forget; each
one is pinned by a test named in the owning task.

1. **A duplicated or retried write after a lost ack must not double-apply.** `DedupeTest` in
   Task 12 asserts an `INCR` retried three times increments exactly once.
2. **A node declared dead that resumes must not resurrect deleted data.** `StoreFenceTest` in
   Task 16 deletes a key, collects its tombstone while the node is out, resumes it, and asserts
   the key stays gone.
3. **A merge during a partition can grow an entry past its single-write cap.** `MergeOverflowTest`
   in Task 17 asserts the merge is applied into the headroom and new writes stop at the ceiling.
4. **Concurrent list inserts at the same index must not lose or duplicate elements.**
   `PositionTest` (Task 5) and `ListInterfaceTest` (Task 18) assert deterministic order and exact
   membership.
5. **A collection snapshot during concurrent writes must not invent entries or saturate the
   node.** `CollectionShardingTest` (Task 18) asserts a bounded batch snapshot of a 10k-entry map
   returns only live entries and respects the batch cap.

---

## File Structure

```
src/main/java/org/openmesh/vm/store/
  Hlc.java                    hybrid logical clock
  VersionVector.java          per-origin sequence vector
  CrdtType.java               BYTES | COUNTER | SET | MAP | LIST
  TypeEnvelope.java           (type, typeHlc) LWW register
  LwwRegister.java            LWW register value
  PnCounter.java              PN-Counter
  OrSet.java                  OR-Set with observed-remove
  StoreAllocator.java         size-class direct-buffer allocator
  OffHeapBuffer.java          one off-heap byte buffer
  StoreEntry.java             key + type + state + version vector + deadline
  Keyspace.java               shard -> key -> StoreEntry, budget, maxKeys
  StoreBackend.java           package-private storage seam
  KeyspaceBackend.java        single-node StoreBackend over Keyspace
  StoreOptions.java           public configuration
  ClusterStore.java           public API (plain keys, map/list factories)
  CrdtMap.java                java.util.Map over sharded entries
  CrdtList.java               java.util.List over positioned entries
  CollectionKeys.java         internal key encoding
  CollectionMeta.java         generation, head, tail
  CollectionIndex.java        OR-Set buckets
  LseqPosition.java           sortable fractional positions
  Ring.java                   shard -> replica set
  Hashes.java                 stable 64-bit hashing
  StoreMembership.java        enabled/live/dead/fenced peers
  ShardReadiness.java         UNBOOTSTRAPPED | SYNCING | READY
  NodeServices.java          node bridge (public, internal use)
  Store.java           lifecycle, dispatch, routing, anti-entropy
  StoreOpcode.java            opcode constants
  DeltaLog.java               per-origin sequence and dedupe
  HintStore.java              hinted handoff
  AntiEntropy.java            shard digests and repair
  StoreStats.java             public metrics snapshot
  StoreException.java, StoreUnavailableException.java, StoreFullException.java,
  TypeMismatchException.java, CollectionTooLargeException.java
  ReadMode.java               LOCAL | ONE | MERGED
  ValueCodec.java, KeyCodec.java, Codecs.java
```

Tests mirror the package under `src/test/java/org/openmesh/vm/store/`. Cluster tests use
`org.openmesh.vm.TestSupport` and a new `StoreTestSupport` helper (Task 9).

---

## Phase 1: Pure CRDT Foundations

### Task 1: Hybrid clock, version vector, type envelope

**Files:**
- Create: `src/main/java/org/openmesh/vm/store/Hlc.java`
- Create: `src/main/java/org/openmesh/vm/store/VersionVector.java`
- Create: `src/main/java/org/openmesh/vm/store/CrdtType.java`
- Create: `src/main/java/org/openmesh/vm/store/TypeEnvelope.java`
- Test: `src/test/java/org/openmesh/vm/store/HlcTest.java`
- Test: `src/test/java/org/openmesh/vm/store/VersionVectorTest.java`
- Test: `src/test/java/org/openmesh/vm/store/TypeEnvelopeTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `Hlc(long physicalMillis, int logical, String nodeId)`, `Hlc.tick(Hlc, long, String)`,
  `Hlc.merge(Hlc)`, `Hlc.encode()`, `Hlc.decode(byte[])`; `VersionVector.empty()`,
  `.seq(String)`, `.contains(String, long)`, `.advance(String, long)`, `.merge(VersionVector)`,
  `.dominates(VersionVector)`, `.entries()`, `.encode()`, `VersionVector.decode(byte[])`;
  `enum CrdtType { BYTES, COUNTER, SET, MAP, LIST }` with `id()`/`of(int)`;
  `TypeEnvelope(CrdtType, Hlc)` with `merge(TypeEnvelope)`.

- [ ] **Step 1: Write `HlcTest`** with: `tick` at the same wall-clock millisecond increases `logical`; `tick` after the wall clock moves backwards still returns a greater `Hlc`; `merge` returns the maximum; encode/decode round-trips; different node ids break ties deterministically.
- [ ] **Step 2: Run it** — `.\mvnw.cmd test -Dtest=HlcTest` — expected FAIL (class missing).
- [ ] **Step 3: Implement `Hlc`** as a `record implements Comparable<Hlc>`, comparing `physicalMillis`, then `logical`, then `nodeId`; `tick` takes `max(previous.physicalMillis, now)` and increments `logical` when the physical part did not advance; encode as `long + int + UTF-8 node id` with a bounded length.
- [ ] **Step 4: Write `VersionVectorTest`** with: advance/contains; merge is per-origin max; dominates; encode/decode; an empty vector dominates nothing.
- [ ] **Step 5: Implement `VersionVector`** as an immutable map wrapper; `advance` returns a new vector; `dominates` requires every entry of the other vector to be `<=` the local one.
- [ ] **Step 6: Write `TypeEnvelopeTest`** with: higher `typeHlc` wins; equal HLC and same type is idempotent; different type with equal HLC breaks by node id through `Hlc`.
- [ ] **Step 7: Implement `TypeEnvelope`** as `record TypeEnvelope(CrdtType type, Hlc hlc)`, whose `merge` keeps the higher `hlc` and discards the loser.
- [ ] **Step 8: Run all three tests**, then commit: `git add src/main/java/org/openmesh/vm/store src/test/java/org/openmesh/vm/store && git commit -m "feat(store): add HLC, version vector, and type envelope"`.

### Task 2: LWW register, PN-Counter, OR-Set

**Files:**
- Create: `src/main/java/org/openmesh/vm/store/ByteKey.java`
- Create: `src/main/java/org/openmesh/vm/store/LwwRegister.java`
- Create: `src/main/java/org/openmesh/vm/store/PnCounter.java`
- Create: `src/main/java/org/openmesh/vm/store/OrSet.java`
- Test: `src/test/java/org/openmesh/vm/store/CrdtRegisterTest.java`
- Test: `src/test/java/org/openmesh/vm/store/CrdtCounterTest.java`
- Test: `src/test/java/org/openmesh/vm/store/CrdtSetTest.java`

**Interfaces:**
- Consumes: `Hlc`, `CrdtType` from Task 1.
- Produces: package-private `ByteKey(byte[])` with byte-array `equals`/`hashCode`/`bytes()`;
  `LwwRegister.Value(byte[] bytes, Hlc hlc, boolean tombstone)` with
  `LwwRegister.merge(Value, Value)`; `PnCounter` with `value()`, `add(String origin, long delta)`,
  `merge(PnCounter)`, `encode()`, `decode(byte[])`; `OrSet` with
  `add(byte[] member, String origin, long seq)`, `remove(byte[] member)`, `merge(OrSet)`,
  `List<byte[]> members()`, `encode()`, `decode(byte[])`.

- [ ] **Step 1: Write `ByteKeyTest`** (inside `CrdtSetTest` or its own file): equal byte arrays are equal keys with equal hash codes; mutation of the source array does not change the key; then write `CrdtRegisterTest` with higher HLC wins, a tombstone with a higher HLC wins, equal HLC is idempotent, encode/decode.
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Implement `ByteKey`** (defensive copy on construction) and `LwwRegister` with `merge` returning the higher HLC; a tombstone is a value with `tombstone = true`.
- [ ] **Step 4: Write `CrdtCounterTest`**: `add("a", 3)`, `add("a", -1)`, `add("b", 2)` → `value() == 4`; merge takes the per-origin max; merge is idempotent/commutative/associative; encode/decode.
- [ ] **Step 5: Implement `PnCounter`** as `Map<String, long[]{positive, negative}>`; `add` accumulates on the origin; `merge` takes `max` per component.
- [ ] **Step 6: Write `CrdtSetTest`**: add on A and B, remove on A only, merge → the add observed by B survives (add-wins for an unobserved remove); remove observed dots; duplicate merge idempotent; encode/decode.
- [ ] **Step 7: Implement `OrSet`** with `Map<ByteKey, Set<Dot>> adds` and `Set<Dot> removes`, where `Dot` is `(origin, seq)`; `remove(member)` records the dots currently observed for that member; `merge` unions adds and removes; `members()` returns members with at least one non-removed dot.
- [ ] **Step 8: Run the three tests**, then commit `feat(store): add CRDT register, counter, and OR-Set`.

### Task 3: Off-heap allocator, entry, keyspace

**Files:**
- Create: `src/main/java/org/openmesh/vm/store/StoreAllocator.java`
- Create: `src/main/java/org/openmesh/vm/store/OffHeapBuffer.java`
- Create: `src/main/java/org/openmesh/vm/store/StoreEntry.java`
- Create: `src/main/java/org/openmesh/vm/store/Hashes.java`
- Create: `src/main/java/org/openmesh/vm/store/Keyspace.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreAllocatorTest.java`
- Test: `src/test/java/org/openmesh/vm/store/KeyspaceTest.java`

**Interfaces:**
- Consumes: `CrdtType`, `Hlc`, `VersionVector`.
- Produces: `StoreAllocator(long budgetBytes)` with `allocate(int)`, `free(OffHeapBuffer)`,
  `usedBytes()`, `budgetBytes()`, `allocatedBuffers()`, `close()`; `OffHeapBuffer` with
  `capacity()`, `used()`, `used(int)`, `read(int, int)`, `write(int, byte[])`, `toByteArray()`,
  `replaceWith(byte[])`, `isOffHeap()`; `StoreEntry` with `key()`, `type()`, `typeHlc()`,
  `state()` (an `OffHeapBuffer`), `versions()`, `deadlineMillis()`, `deadlineHlc()`,
  `replaceState(byte[], StoreAllocator)`, `retainedBytes()`; `Hashes.hash64(byte[])`;
  `Keyspace(StoreAllocator, int maxKeys, int shardCount)` with `get(byte[])`,
  `getOrCreate(byte[], CrdtType, Hlc)`, `remove(byte[])`,
  `entries(int shard, int offset, int limit)`, `size()`, `bytes()`, `close()`.

- [ ] **Step 1: Write `StoreAllocatorTest`**: allocate/free reuses a size class and zeroes the bytes; `allocate` beyond the budget throws `IllegalStateException`; `isOffHeap()` is true; close rejects use.
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Implement `StoreAllocator`** with power-of-two size classes starting at 64 bytes, a per-class free list of direct `ByteBuffer` slices, and a master budget check before carving a new slab.
- [ ] **Step 4: Write `KeyspaceTest`**: `getOrCreate` returns the same entry for equal byte keys; `remove` frees; `entries(shard, ...)` returns only that shard; `maxKeys` rejects; `bytes()` tracks retained state; a shard scan is ordered by key bytes.
- [ ] **Step 5: Implement `Hashes`** as FNV-1a 64 with a final avalanche, and `Keyspace` as `ConcurrentHashMap<Integer, ConcurrentHashMap<ByteKey, StoreEntry>>` keyed by `Hashes.hash64(key) % shardCount`, with a `ByteKey` wrapper using `Arrays.equals/hashCode`.
- [ ] **Step 6: Run both tests**, then commit `feat(store): add off-heap allocator and keyspace`.

### Task 4: Value codecs and store options

**Files:**
- Create: `src/main/java/org/openmesh/vm/store/ValueCodec.java`
- Create: `src/main/java/org/openmesh/vm/store/KeyCodec.java`
- Create: `src/main/java/org/openmesh/vm/store/Codecs.java`
- Create: `src/main/java/org/openmesh/vm/store/StoreOptions.java`
- Test: `src/test/java/org/openmesh/vm/store/CodecsTest.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreOptionsTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `ValueCodec<V>` with `encode(V)`/`decode(byte[])`; `KeyCodec<K>` with
  `encode(K)`/`decode(byte[])`; `Codecs.bytes()`, `Codecs.utf8()`, `Codecs.longValue()`,
  `Codecs.record(Class<R>)`, `Codecs.utf8Keys()`, `Codecs.bytesKeys()`, `Codecs.longKeys()`;
  `StoreOptions.builder()` with `replicaFactor(int)`, `shardCount(int)`, `memoryBytes(long)`,
  `mergeHeadroomBytes(long)`, `maxValueBytes(int)`, `maxEntryBytes(int)`,
  `maxMergedEntryBytes(int)`, `maxIndexEntryBytes(int)`, `maxKeys(int)`,
  `maxCollectionEntries(int)`, `indexBuckets(int)`,
  `antiEntropyInterval(Duration)`, `hintTtl(Duration)`, `tombstoneGrace(Duration)`,
  `maxBatchKeys(int)`, `maxBatchBytes(long)`, `build()`, and the matching getters.

- [ ] **Step 1: Write `CodecsTest`**: UTF-8, long, and bytes round-trip; a record with `int`, `String`, `byte[]`, an `enum`, a `UUID` and a nested record round-trips; a record with an unsupported component type (e.g. `List`) throws at codec construction; encoded size is bounded by `maxValueBytes` at the call site.
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Implement the codecs**. The record codec resolves the canonical constructor through reflection, validates component types once, writes a per-component presence byte plus the encoded component, and rejects `null` components.
- [ ] **Step 4: Write `StoreOptionsTest`**: defaults are `R=3`, `shardCount=1024`, `indexBuckets=256`, `memoryBytes=256 MiB`; `shardCount` and `indexBuckets` must be powers of two; `replicaFactor` must be positive; headroom defaults to 10% of memory; batch bounds positive.
- [ ] **Step 5: Implement `StoreOptions`** as an immutable value with a validating builder.
- [ ] **Step 6: Run both tests**, then commit `feat(store): add codecs and store options`.

### Task 5: Collection keys, positions, metadata

**Files:**
- Create: `src/main/java/org/openmesh/vm/store/CollectionKeys.java`
- Create: `src/main/java/org/openmesh/vm/store/LseqPosition.java`
- Create: `src/main/java/org/openmesh/vm/store/CollectionMeta.java`
- Test: `src/test/java/org/openmesh/vm/store/CollectionKeyTest.java`
- Test: `src/test/java/org/openmesh/vm/store/PositionTest.java`

**Interfaces:**
- Consumes: `CrdtType`, `Hlc`.
- Produces: `CollectionKeys.plain(byte[])`, `.mapEntry(byte[], long, byte[])`,
  `.listElement(byte[], long, byte[], byte[])`, `.indexBucket(byte[], long, int)`,
  `.meta(byte[])`, `.bucket(byte[], int)`, `.encodeMember(byte[], byte[])`,
  `.decodeMember(byte[])` returning `byte[][] {position, id}`; `LseqPosition.initial()`,
  `.between(byte[] left, byte[] right)`, `.compare(byte[], byte[])`;
  `CollectionMeta(CrdtType, long generation, byte[] head, byte[] tail)` with
  `encode()`/`decode(byte[])`.

- [ ] **Step 1: Write `CollectionKeyTest`**: a plain key and a map/list/index key never collide; the same collection/field pair is stable; a different generation or field changes the key; members round-trip; bucket is in `[0, buckets)`.
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Implement `CollectionKeys`** with a leading namespace byte and length-prefixed components; internal keys are capped at 1024 bytes and throw `IllegalArgumentException` beyond it.
- [ ] **Step 4: Write `PositionTest`**: `between(null, null)` is a valid middle; successive appends increase; inserts between two positions sort strictly between them; 100 concurrent inserts at the same gap produce 100 distinct positions and a deterministic order; `compare` is unsigned lexicographic.
- [ ] **Step 5: Implement `LseqPosition`** with base-256 digits and an adaptive digit choice per depth; the tie-break beyond the position is the element id, not part of the position.
- [ ] **Step 6: Write a `CollectionMeta` encode/decode assertion** in `CollectionKeyTest`: type, generation, head and tail survive.
- [ ] **Step 7: Implement `CollectionMeta`**; run both tests; commit `feat(store): add collection key and position encoding`.

---

## Phase 2: Single-Node Store and Collections

### Task 6: StoreBackend, KeyspaceBackend, ClusterStore plain keys

**Files:**
- Create: `src/main/java/org/openmesh/vm/store/StoreBackend.java` (package-private)
- Create: `src/main/java/org/openmesh/vm/store/KeyspaceBackend.java`
- Create: `src/main/java/org/openmesh/vm/store/ClusterStore.java`
- Create: `src/main/java/org/openmesh/vm/store/ReadMode.java`
- Create: `src/main/java/org/openmesh/vm/store/StoreStats.java`
- Create: `src/main/java/org/openmesh/vm/store/StoreException.java`
- Create: `src/main/java/org/openmesh/vm/store/StoreUnavailableException.java`
- Create: `src/main/java/org/openmesh/vm/store/StoreFullException.java`
- Create: `src/main/java/org/openmesh/vm/store/TypeMismatchException.java`
- Create: `src/main/java/org/openmesh/vm/store/CollectionTooLargeException.java`
- Test: `src/test/java/org/openmesh/vm/store/ClusterStoreTest.java`

**Interfaces:**
- Consumes: `Keyspace`, `StoreAllocator`, `StoreOptions`, `LwwRegister`, `PnCounter`, `OrSet`, `TypeEnvelope`, `VersionVector`, `Hlc`, `CrdtType`.
- Produces: package-private `StoreBackend` with `get`, `getAll`, `put`, `incr`, `delete`, `add`,
  `removeMember`, `members`, `expire`, `persist`, `ttl`, `awaitReplication`, `stats` (byte[]-keyed);
  package-private `ClusterStore(StoreBackend, StoreOptions)` with the String-keyed API from the
  spec; public `StoreStats` record; the five exception types.

- [ ] **Step 1: Write `ClusterStoreTest`** against a single node: put/get/delete; put on an existing `COUNTER` key throws `TypeMismatchException`; `incr` creates a counter and sums; `add`/`remove` on a set; `members` is a list of byte arrays; `expire`/`ttl`/`persist`; an expired key reads as absent but still exists for GC; an oversized key/value throws; stats counts keys and bytes.
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Implement `StoreBackend` and `KeyspaceBackend`**. Each operation takes the entry under a per-key lock (striped by key hash), checks the type envelope, applies the CRDT, and re-encodes into the entry's `OffHeapBuffer`. `put` wins by HLC; `incr` mutates the `PnCounter`; `add`/`removeMember` mutate the `OrSet`; `delete` writes an LWW tombstone; expiry is a deadline register.
- [ ] **Step 4: Implement `ClusterStore`** as the String-keyed facade over `StoreBackend`; validate keys (1..256 bytes) and values (`maxValueBytes`); `awaitReplication` with `replicas <= 1` returns immediately and with more replicas than the backend can reach throws `StoreUnavailableException`.
- [ ] **Step 5: Run `ClusterStoreTest`**, then commit `feat(store): add single-node keyspace backend and ClusterStore`.

### Task 7: `CrdtMap` on a single node

**Files:**
- Create: `src/main/java/org/openmesh/vm/store/CollectionIndex.java`
- Create: `src/main/java/org/openmesh/vm/store/CrdtMap.java`
- Test: `src/test/java/org/openmesh/vm/store/CrdtMapTest.java`

**Interfaces:**
- Consumes: `StoreBackend`, `StoreOptions`, `CollectionKeys`, `CollectionMeta`, `KeyCodec`, `ValueCodec`.
- Produces: package-private `CollectionIndex(StoreBackend, StoreOptions, byte[] collection, long generation)`
  with `add(byte[])`, `remove(byte[])`, `members()`, `size()`; public
  `CrdtMap<K,V> extends AbstractMap<K,V>` with the `java.util.Map` methods; package-private
  `ClusterStore.map(...)` factories.

- [ ] **Step 1: Write `CollectionIndexTest`** (inside `CrdtMapTest` or its own file): add/remove members; size; members across buckets; duplicate add is idempotent; remove of an unobserved member is a no-op for the set but a tombstone for iteration.
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Implement `CollectionIndex`** over `StoreBackend.add/removeMember/members` at `CollectionKeys.indexBucket(...)` keys; `size()` sums the bucket set sizes.
- [ ] **Step 4: Write `CrdtMapTest`**: `put/get/remove/containsKey/size/isEmpty`; `entrySet` is a snapshot and does not change after a later write; `keySet`/`values` follow the snapshot; `putIfAbsent`, `replace`, `compute`, `merge`; `clear` bumps the generation and leaves the old entries invisible; a null key/value throws; a type conflict throws.
- [ ] **Step 5: Implement `CrdtMap`** using `CollectionKeys.mapEntry` for fields and `CollectionMeta` for the generation. `put` writes the entry then the index; `remove` tombstones the entry then removes the index member; `entrySet` materializes a `LinkedHashMap` snapshot from the index and live entries.
- [ ] **Step 6: Add `ClusterStore.map(collection, codec)` and `map(collection, keys, codec)`** delegating to the new class; run the tests; commit `feat(store): add CRDT-backed Map`.

### Task 8: `CrdtList` on a single node

**Files:**
- Create: `src/main/java/org/openmesh/vm/store/CrdtList.java`
- Test: `src/test/java/org/openmesh/vm/store/CrdtListTest.java`

**Interfaces:**
- Consumes: `StoreBackend`, `StoreOptions`, `CollectionKeys`, `CollectionMeta`, `LseqPosition`, `CollectionIndex`, `ValueCodec`.
- Produces: public `CrdtList<E> extends AbstractList<E> implements List<E>`; package-private
  `ClusterStore.list(collection, codec)` factory.

- [ ] **Step 1: Write `CrdtListTest`**: `add` appends; `add(0, e)` prepends; `get/set` by index; `remove(0)` shifts; `size`; `iterator` walks order and supports `remove`; `contains/indexOf/toArray`; `subList` is a read-only snapshot; `sort` throws `UnsupportedOperationException`; `clear` bumps the generation.
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Implement `CrdtList`**: element key is `(collection, generation, position, id)`; the index member encodes `(position, id)`; `add(e)` reads the meta tail, generates a position after it, writes the element, updates the tail, and adds the index member; `add(i, e)` sorts the index snapshot and generates between the neighbours; `get(i)` resolves the i-th member and reads the element; `iterator()` materializes one sorted snapshot.
- [ ] **Step 4: Add `ClusterStore.list(collection, codec)`**, run the test, then commit `feat(store): add CRDT-backed List`.

---

## Phase 3: Cluster Ring, Protocol, and Wiring

### Task 9: Ring, membership, readiness

**Files:**
- Create: `src/main/java/org/openmesh/vm/store/Ring.java`
- Create: `src/main/java/org/openmesh/vm/store/StoreMembership.java`
- Create: `src/main/java/org/openmesh/vm/store/ShardReadiness.java`
- Test: `src/test/java/org/openmesh/vm/store/RingTest.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreMembershipTest.java`
- Test: `src/test/java/org/openmesh/vm/store/ShardReadinessTest.java`

**Interfaces:**
- Consumes: `StoreOptions`, `Hashes`.
- Produces: `Hashes.hash64(byte[])`; `Ring(int shardCount, int replicaFactor)` with
  `shard(byte[])`, `replicas(int, Set<String> live)`, `isReplica(int, String, Set<String>)`;
  `StoreMembership(String selfId, Set<String> configuredPeers, int shardCount, int replicaFactor)`
  with `onHello(String, long, int, int)`, `onTimeout(String)`, `tick(Set<String> alive,
  Set<String> dead)`, `storeEnabledNodes()`, `liveStoreNodes()`, `fenced(String)`,
  `takeFenced()`, `takeRestarted()`, `storeEpoch()`; `ShardReadiness(int shardCount)` with
  `state(int)`, `markSyncing(int)`, `markReady(int)`, `reset(int)`, `isReady(int)`.

- [ ] **Step 1: Write `RingTest`**: the same key always maps to the same shard; a shard's replica set is deterministic; `R` caps at the live count; a node's share over 10k keys is within ±10% of `R / nodes`; removing a live node changes only that node's replicas.
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Implement `Hashes`** as FNV-1a 64 with a final avalanche; implement `Ring` with rendezvous over `"shard:" + shard + ":" + node` and `R` capped by `live.size()`.
- [ ] **Step 4: Write `StoreMembershipTest`**: a peer is disabled until `STORE_HELLO`; mismatched `R`/`shardCount` excludes it; a dead same-epoch peer is fenced on re-hello; a new epoch is a restart; `takeFenced` drains.
- [ ] **Step 5: Implement `StoreMembership`**: track configured peers, advertised topology, last epoch, alive/dead, fenced/restarted sets; `liveStoreNodes` is the intersection of enabled and alive.
- [ ] **Step 6: Write `ShardReadinessTest`** for the three states and reset; implement `ShardReadiness`.
- [ ] **Step 7: Run all three tests**, then commit `feat(store): add shard ring, membership, readiness`.

### Task 10: Store wire frames and codec

**Files:**
- Modify: `src/main/java/org/openmesh/vm/transport/WireMessage.java`
- Modify: `src/main/java/org/openmesh/vm/transport/Codec.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreCodecTest.java`

**Interfaces:**
- Consumes: `Codec` conventions, `WireMessage`.
- Produces: `WireMessage.StoreHello`, `StoreOpId`, `StoreOp`, `StoreOpAck`, `StoreRead`,
  `StoreReadReply`, `StoreReadBatch`, `StoreReadBatchReply`, `StoreShardDigest`,
  `StoreKeyDigest`, `StoreKeyDigestEntry`, `StoreState`, `StoreStateAck`, `StoreRangeSync`,
  `StoreRangeSyncAck`; type bytes 19-31; `StoreOpcode` constants in the store package
  (`PUT=1`, `DELETE=2`, `INCR=3`, `SET_ADD=4`, `SET_REMOVE=5`, `EXPIRE=6`, `PERSIST=7`).

- [ ] **Step 1: Write `StoreCodecTest`** that round-trips every new record, including empty and maximal byte arrays; asserts an unknown type still decodes to `Unknown`; asserts a truncated frame throws `ProtocolException`; asserts a trailing byte throws.
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Add the records** to `WireMessage` with HLC and version vectors carried as `byte[]` (the transport must not depend on the store package).
- [ ] **Step 4: Add encode/decode cases** to `Codec`; validate lengths before allocation; update the type-count comment.
- [ ] **Step 5: Run the test**, then commit `feat(store): add store wire frames`.

### Task 11: Store, OpenMeshNode wiring, handshake

**Files:**
- Create: `src/main/java/org/openmesh/vm/store/NodeServices.java`
- Create: `src/main/java/org/openmesh/vm/store/Store.java`
- Modify: `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java` (fields, constructor, builder, start/close, `store()`, `onMessage`, `onPeerConnected`, `onPeerDisconnected`, `onHeartbeat`, `onLeave`, `health()`)
- Modify: `src/main/java/org/openmesh/vm/api/ActorContext.java` (store field and accessor)
- Modify: `src/main/java/org/openmesh/vm/runtime/NodeHealth.java` (nullable store stats)
- Test: `src/test/java/org/openmesh/vm/store/StoreWiringTest.java`
- Test: `src/test/java/org/openmesh/vm/store/ActorContextStoreTest.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreHandshakeTest.java`

**Interfaces:**
- Consumes: `StoreOptions`, `KeyspaceBackend`, `ClusterStore`, `StoreMembership`, `Ring`, `ShardReadiness`, `StoreCodec`.
- Produces: public internal `NodeServices` (`selfId`, `configuredPeers`, `alivePeers`,
  `deadPeers`, `send`, `maintenanceScheduler`); public internal `Store implements StoreBackend`
  with `Store(StoreOptions, NodeServices)`, `start()`, `close()` (called only by the node),
  `store()`, `onPeerConnected(String)`, `onPeerDisconnected(String)`,
  `onHeartbeat(String)`, `onLeave(String)`, `onMessage(String, WireMessage)`, `stats()`;
  package-private `ClusterStore(StoreBackend, StoreOptions)`; `OpenMeshNode.Builder.store(StoreOptions)`,
  `OpenMeshNode.store()`; `ActorContext.store()`; `NodeHealth.store()`.

- [ ] **Step 1: Write `StoreWiringTest`**: a node built without `.store(...)` throws `IllegalStateException` from `store()`; a node with `.store(...)` starts and closes without leaks; the store is closed before the transport; `health().store()` is null when disabled and non-null when enabled.
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Implement `Store`** with a `KeyspaceBackend`, `StoreMembership`, `Ring`, `ShardReadiness`, and the node-supplied maintenance scheduler. The node feeds membership through `onPeerConnected`/`onPeerDisconnected`/`onHeartbeat`/`onLeave`; the store does not poll. For now every `StoreBackend` operation delegates to the local keyspace.
- [ ] **Step 4: Wire `OpenMeshNode`**: add `StoreOptions` to the builder, a nullable `Store`, a direct `NodeServices` implementation over `peerIds`/`alive`/`dead`/`send`/`storeTimer`, the `store()` accessor, start/close calls, a store-frame branch in `onMessage` (writes on the data queue, reads on the control queue), the heartbeat/leave/disconnect callbacks, and the store snapshot in `health()`. Keep the existing `ActorContext` constructor and add an overload with `ClusterStore`; pass the store into every context, and make `ActorContext.store()` throw when it is null.
- [ ] **Step 5: Write `ActorContextStoreTest`**: a behavior writes through `ctx.store().incr(...)` and the value is visible through `node.store().getCounter(...)`; a node without the store throws from `ctx.store()`.
- [ ] **Step 6: Write `StoreHandshakeTest`**: two nodes with the store exchange `STORE_HELLO` and both become enabled; a node without the store is excluded; a mismatched `replicaFactor` or `shardCount` is excluded and logged at `ERROR`; the ring on each node agrees for the same live set.
- [ ] **Step 7: Implement the handshake** (send on connect, reply on receipt, validate, timeout after 2 s) and run all three tests; commit `feat(store): make the store a component of OpenMeshNode`.

### Task 12: Write path, origin stamping, dedupe

**Files:**
- Create: `src/main/java/org/openmesh/vm/store/DeltaLog.java`
- Modify: `src/main/java/org/openmesh/vm/store/Store.java`
- Modify: `src/main/java/org/openmesh/vm/store/ClusterStore.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreWritePathTest.java`
- Test: `src/test/java/org/openmesh/vm/store/DedupeTest.java`

**Interfaces:**
- Consumes: `WireMessage.StoreOp/StoreOpAck`, `Ring`, `StoreMembership`, `VersionVector`.
- Produces: origin-stamped writes, `awaitReplication` on a cluster, and a bounded dedupe
  window; `DeltaLog.apply(WireMessage.StoreOpId opId)` returning whether the op is new, with
  the per-entry `VersionVector` as the authoritative sequence check.

- [ ] **Step 1: Write `StoreWritePathTest`**: 3 nodes, `R=2`; write on A, read on B and C after convergence; a write on a non-replica forwards and is acknowledged; the shard's replica set contains the value; an unavailable key throws `StoreUnavailableException` when all its replicas are dead.
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Implement origin stamping**: the accepting node assigns `StoreOpId(self, storeEpoch, nextSeq)`; a replica applies a delta once by checking `VersionVector.contains`, records the sequence, and acks. Retries carry the same id and are no-ops.
- [ ] **Step 4: Write `DedupeTest`**: an `INCR` retried three times with the same `opId` increments once; a retried `SADD` adds once; a retried `PUT` is idempotent; a new op id applies again. Keep the dedupe window bounded (default 65,536 op ids per origin epoch).
- [ ] **Step 5: Implement `DeltaLog`** with a per-origin bounded `LinkedHashMap` of applied sequences and a `VersionVector` per entry; wire it into `KeyspaceBackend.apply`.
- [ ] **Step 6: Run both tests**, then commit `feat(store): add multi-master write path and dedupe`.

### Task 13: Read path, batch reads, merged reads

**Files:**
- Modify: `src/main/java/org/openmesh/vm/store/Store.java`
- Modify: `src/main/java/org/openmesh/vm/store/ClusterStore.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreReadPathTest.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreBatchTest.java`

**Interfaces:**
- Consumes: `WireMessage.StoreRead/StoreReadReply/StoreReadBatch/StoreReadBatchReply`.
- Produces: `LOCAL`, `ONE`, `MERGED` reads; batched reads with `maxBatchKeys`/`maxBatchBytes`;
  read repair on a merged read.

- [ ] **Step 1: Write `StoreReadPathTest`**: `LOCAL` on a replica returns the local value; `ONE` on a non-replica routes; `MERGED` returns the newest LWW value and a merged OR-Set; a merged read repairs a lagging replica (assert the lagging replica converges without anti-entropy).
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Implement the read path** and full-state merge for `MERGED`; on a mismatch, send a `STORE_STATE` repair to the lagging replica.
- [ ] **Step 4: Write `StoreBatchTest`**: a 300-key batch is split at `maxBatchKeys`; a reply that would exceed `maxBatchBytes` is truncated and the flag is set; every returned entry belongs to the requested key set.
- [ ] **Step 5: Implement batch reads** with the documented cap and run both tests; commit `feat(store): add routed and merged reads`.

### Task 14: Hints and shard bootstrap

**Files:**
- Create: `src/main/java/org/openmesh/vm/store/HintStore.java`
- Modify: `src/main/java/org/openmesh/vm/store/Store.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreHintTest.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreReadinessTest.java`

**Interfaces:**
- Consumes: `WireMessage.StoreRangeSync/StoreRangeSyncAck`, `ShardReadiness`, `HintStore`.
- Produces: `HintStore.add(String target, int shard, WireMessage.StoreOp op)`, `drain(String)`,
  `expire()`, `size()`; `ShardReadiness` transitions driven by bootstrap.

- [ ] **Step 1: Write `StoreHintTest`**: a replica is unreachable; a write succeeds on the other replica; the hint is retained; on reconnect (short disconnect, no fence) the hint replays and the replica converges; hints are dropped after `hintTtl`; the hint store is bounded.
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Implement `HintStore`** as a per-target bounded queue with timestamps and a scheduled expiry; replay on `onPeerConnected` unless the peer is fenced.
- [ ] **Step 4: Write `StoreReadinessTest`**: a cold shard seeds on the first write and becomes `READY`; a node newly entering a replica set is `SYNCING` and does not serve `LOCAL` reads until it fetches the shard; a node leaving the set stops serving after the grace and stays a donor until the new set is ready.
- [ ] **Step 5: Implement shard bootstrap** with `STORE_RANGE_SYNC` phases (`BEGIN`, `ENTRIES`, `END`) and `STORE_RANGE_SYNC_ACK`; run both tests; commit `feat(store): add hinted handoff and shard bootstrap`.

### Task 15: Anti-entropy

**Files:**
- Create: `src/main/java/org/openmesh/vm/store/AntiEntropy.java`
- Modify: `src/main/java/org/openmesh/vm/store/Store.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreAntiEntropyTest.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreDigestTest.java`

**Interfaces:**
- Consumes: `WireMessage.StoreShardDigest/StoreKeyDigest/StoreState/StoreStateAck`.
- Produces: a periodic per-shard digest with a root hash, key-level digests with a cursor, and
  full-state repair; idle silence when roots match.

- [ ] **Step 1: Write `StoreDigestTest`**: the root hash of equal shards matches; one differing key changes the shard hash; the key digest is chunked and resumable; a digest exchange with equal roots sends no repair.
- [ ] **Step 2: Run it** — expected FAIL.
- [ ] **Step 3: Implement `AntiEntropy`** with `antiEntropyInterval` jitter, a per-pair `syncId`, a root hash over the shared shards, per-shard hashes, key digests with a cursor, and paced repair.
- [ ] **Step 4: Write `StoreAntiEntropyTest`**: drop deltas for one peer (test hook), let the digest run, assert convergence; a deleted key is repaired as a tombstone, not resurrected.
- [ ] **Step 5: Run both tests**, then commit `feat(store): add shard anti-entropy and repair`.

### Task 16: Failure, fence, restart, tombstone GC

**Files:**
- Modify: `src/main/java/org/openmesh/vm/store/Store.java`
- Modify: `src/main/java/org/openmesh/vm/store/StoreMembership.java`
- Modify: `src/main/java/org/openmesh/vm/store/Keyspace.java` (GC sweep)
- Test: `src/test/java/org/openmesh/vm/store/StoreFailoverTest.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreFenceTest.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreRestartTest.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreTombstoneGcTest.java`

**Interfaces:**
- Consumes: membership fenced/restarted sets, `STORE_RANGE_SYNC(reason=FENCE)`.
- Produces: dead-node exclusion, fence-on-resume, restart resync, and tombstone GC gated on
  all current replicas acknowledging.

- [ ] **Step 1: Write `StoreFailoverTest`**: 5 nodes, `R=3`; write, kill one replica holder, write again, read on another node; both writes survive; `R` recomputes to the live count.
- [ ] **Step 2: Write `StoreRestartTest`**: restart a node; it resyncs its shards from a ready replica and serves current values; old-epoch vectors are not resurrected.
- [ ] **Step 3: Write `StoreFenceTest`**: delete a key, wait until its tombstone is collected while a node is out, resume the node without restarting; it is fenced, discards its shards, resyncs, and the deleted key stays gone.
- [ ] **Step 4: Write `StoreTombstoneGcTest`**: a tombstone is not collected until every current replica acknowledges; after GC, anti-entropy does not resurrect it; an un-fenced short disconnect does not force a resync.
- [ ] **Step 5: Implement the failure/fence/restart/GC paths** and run all four tests; commit `feat(store): add failover, fencing, restart resync, and tombstone GC`.

### Task 17: Budget, merge overflow, degraded entries

**Files:**
- Modify: `src/main/java/org/openmesh/vm/store/StoreAllocator.java`
- Modify: `src/main/java/org/openmesh/vm/store/Keyspace.java`
- Modify: `src/main/java/org/openmesh/vm/store/KeyspaceBackend.java`
- Modify: `src/main/java/org/openmesh/vm/store/Store.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreBudgetTest.java`
- Test: `src/test/java/org/openmesh/vm/store/MergeOverflowTest.java`

**Interfaces:**
- Consumes: `StoreOptions.memoryBytes/mergeHeadroomBytes/maxEntryBytes/maxMergedEntryBytes`.
- Produces: soft-budget rejection, merge headroom, hard-ceiling backpressure, and
  `DEGRADED` shard entries.

- [ ] **Step 1: Write `StoreBudgetTest`**: a local write over the soft budget throws `StoreFullException`; expired keys are reclaimed first; stats report the rejection; the hard ceiling stops new writes but the node still answers reads.
- [ ] **Step 2: Write `MergeOverflowTest`**: two OR-Sets grow into the headroom during a partition; the merge is applied, not dropped; a single entry beyond `maxMergedEntryBytes` marks the shard `DEGRADED` and rejects further writes to that entry while keeping the converged state.
- [ ] **Step 3: Implement the budget/headroom/degraded rules** in the allocator and backend; run both tests; commit `feat(store): add soft budget, merge headroom, degraded entries`.

---

## Phase 4: Distributed Collections and Surface

### Task 18: Distributed Map and List

**Files:**
- Modify: `src/main/java/org/openmesh/vm/store/CrdtMap.java`
- Modify: `src/main/java/org/openmesh/vm/store/CrdtList.java`
- Modify: `src/main/java/org/openmesh/vm/store/CollectionIndex.java`
- Modify: `src/main/java/org/openmesh/vm/store/ClusterStore.java`
- Test: `src/test/java/org/openmesh/vm/store/MapInterfaceTest.java`
- Test: `src/test/java/org/openmesh/vm/store/ListInterfaceTest.java`
- Test: `src/test/java/org/openmesh/vm/store/CollectionShardingTest.java`
- Test: `src/test/java/org/openmesh/vm/store/CollectionConvergenceTest.java`

**Interfaces:**
- Consumes: the cluster `StoreBackend` and the batch read path.
- Produces: `ClusterStore.map(...)`/`list(...)` factories and distributed collection behavior.

- [ ] **Step 1: Write `MapInterfaceTest`** on 3 nodes: `put/get/remove/containsKey/size/isEmpty`; `entrySet` snapshot; `putIfAbsent`, `replace`, `compute`, `merge`; `clear`; null and type-conflict errors; unsupported methods throw.
- [ ] **Step 2: Write `ListInterfaceTest`** on 3 nodes: ordered adds, index inserts, `set`, `remove`, `iterator`, `subList` read-only, `sort` throws, concurrent inserts at the same gap produce a deterministic order with every element present exactly once (the Review Focus case).
- [ ] **Step 3: Write `CollectionShardingTest`**: a 10k-entry map spans multiple shards; `size()` and `entrySet()` match after convergence; a snapshot read respects `maxBatchKeys` and returns only live entries (the Review Focus case).
- [ ] **Step 4: Write `CollectionConvergenceTest`**: concurrent `put`/`remove` on the same field, concurrent `add(0, e)`, and `clear` racing with writes; assert generation visibility and convergence.
- [ ] **Step 5: Implement the distributed paths**; run all four tests; commit `feat(store): add distributed Map and List collections`.

### Task 19: Generation sweep, interface completeness, collection cap

**Files:**
- Modify: `src/main/java/org/openmesh/vm/store/CrdtMap.java`
- Modify: `src/main/java/org/openmesh/vm/store/CrdtList.java`
- Modify: `src/main/java/org/openmesh/vm/store/CollectionIndex.java`
- Modify: `src/main/java/org/openmesh/vm/store/Store.java`
- Test: `src/test/java/org/openmesh/vm/store/CollectionClearTest.java`
- Test: `src/test/java/org/openmesh/vm/store/CollectionInterfaceTest.java`
- Test: `src/test/java/org/openmesh/vm/store/CollectionTooLargeTest.java`

**Interfaces:**
- Consumes: `CollectionMeta`, `CollectionIndex`, `StoreOptions.maxCollectionEntries/indexBuckets`.
- Produces: O(1) `clear`, a bounded generation sweep, documented `UnsupportedOperationException`
  methods, and `CollectionTooLargeException`.

- [ ] **Step 1: Write `CollectionClearTest`**: `clear` bumps the generation; old entries are invisible immediately; the sweep reclaims them; a concurrent write from the old generation is fenced; the collection is reusable after clear.
- [ ] **Step 2: Write `CollectionInterfaceTest`**: every supported `Map`/`List` method behaves; every unsupported method throws a documented `UnsupportedOperationException`; `equals`/`hashCode`/`toString` work on snapshots.
- [ ] **Step 3: Write `CollectionTooLargeTest`**: a collection exceeding the index bucket cap is rejected with `CollectionTooLargeException`; the existing entries remain readable.
- [ ] **Step 4: Implement the sweep, interface list, and cap**; run all three tests; commit `feat(store): add collection clear, sweep, and interface guards`.

### Task 20: CLI commands and stats

**Files:**
- Modify: `src/main/java/org/openmesh/vm/cli/NodeMain.java`
- Modify: `src/main/java/org/openmesh/vm/store/StoreStats.java`
- Test: `src/test/java/org/openmesh/vm/store/StoreCliTest.java`
- Test: `src/test/java/org/openmesh/vm/store/StatusStoreSummaryTest.java`

**Interfaces:**
- Consumes: `ClusterStore`, `StoreStats`, `NodeHealth.store()`.
- Produces: `PUT/GET/DEL/INCR`, `MPUT/MGET/MDEL/MSIZE`, `LPUSH/LGET/LSET/LREM/LSIZE/LRANGE`,
  `EXPIRE/TTL`, `STORE` detail, a store summary in `STATUS`, and the flags `--store`,
  `--store-replicas`, `--store-shards`, `--store-memory-mb`.

- [ ] **Step 1: Write `StoreCliTest`** feeding commands through the existing CLI test harness: each command prints the documented ASCII line; a bad key/value prints `ERR`; `STORE` prints keys, bytes, shards, ready shards, collections, hints, repairs, sweeps.
- [ ] **Step 2: Write `StatusStoreSummaryTest`**: with the store enabled, `health().store()` is non-null and `STATUS` contains `storeKeys`, `storeBytes`, `storeShards` and `storeReadyShards`; with the store disabled, `health().store()` is null and `STATUS` prints `store=off`; the existing actor fields are unchanged.
- [ ] **Step 3: Run both tests** — expected FAIL.
- [ ] **Step 4: Implement the commands and the `STATUS` integration** with bounds validation and no raw user bytes in logs; update the existing tests that assert the exact `STATUS` string; run both tests; commit `feat(cli): add store commands and status summary`.

### Task 21: Process-level store proof

**Files:**
- Create: `src/test/java/org/openmesh/vm/it/ProcessStoreIT.java`
- Test: `src/test/java/org/openmesh/vm/it/ProcessStoreIT.java`

**Interfaces:**
- Consumes: `NodeMain`, the store CLI, `destroyForcibly`.
- Produces: a three-JVM proof.

- [ ] **Step 1: Write `ProcessStoreIT`**: start three JVMs with the store, `R=2`; create a map and a list on node A; write entries; verify reads on B/C; `destroyForcibly()` A; verify the surviving replicas serve both; restart A; verify it resyncs and converges.
- [ ] **Step 2: Run it** — `.\mvnw.cmd test -Dtest=ProcessStoreIT` — expected FAIL until the implementation is complete.
- [ ] **Step 3: Fix only the integration gaps** (startup flags, `READY` output, store CLI); rerun until green; commit `test(store): add process-level store failover proof`.

### Task 22: Spec, intent, README, and final verification

**Files:**
- Modify: `docs/specs/SPEC-openmesh-vm.md`
- Modify: `docs/intent/openmesh-vm.md`
- Modify: `README.md`
- Modify: `tasks/plan.md`
- Modify: `tasks/todo.md`

**Interfaces:**
- Consumes: the finished implementation.
- Produces: documentation that matches the code.

- [ ] **Step 1: Update the spec** with the store semantics, shard model, frame types 19-31, CLI commands, structure, limitations, and acceptance matrix S1-S19, including `ActorContext.store()` and the store summary in `STATUS`.
- [ ] **Step 2: Update the intent** to record the store and the multi-master/sharded/one-key-per-entry decisions with the date.
- [ ] **Step 3: Update the README** with the third design pillar, quick start, the demo, and the limitations (RAM-only, eventual consistency, snapshot iterators, O(n) list index access, soft budget).
- [ ] **Step 4: Update `tasks/plan.md` and `tasks/todo.md`** to reflect the store phases.
- [ ] **Step 5: Run the full suite three times** — `.\mvnw.cmd test` — and `.\mvnw.cmd -q -DskipTests package`; record the counts and jar size in `tasks/plan.md`.
- [ ] **Step 6: Commit** `docs(store): document the cluster-wide CRDT store`.

---

## Self-Review

- **Spec coverage:** §1 one-runtime component → Task 11; §6.1 shards/readiness → Tasks 9/11/14; §6.2 types/type envelope → Tasks 1/2/6; §6.3 TTL → Task 6; §6.4 collections → Tasks 5/7/8/18/19; §6.5 writes/dedupe → Task 12; §6.6 reads → Task 13; §6.7 failure/fence → Task 16; §6.8 budget → Task 17; §6.9 anti-entropy → Task 15; §6.10 participation → Task 11; §8 API/CLI/wire → Tasks 6/10/20; §10 tests/acceptance → throughout and Task 22.
- **Type consistency:** `StoreBackend` methods are byte[]-keyed; `ClusterStore` is String-keyed; `CrdtMap`/`CrdtList` use `StoreBackend` directly; `Hlc`/`VersionVector` cross the wire as `byte[]`; collections use `CollectionKeys` and `LseqPosition` consistently.
- **Review Focus:** each item has a named test in its owning task (DedupeTest Task 12, StoreFenceTest Task 16, MergeOverflowTest Task 17, PositionTest Task 5 / ListInterfaceTest Task 18, CollectionShardingTest Task 18).
- **Proportion:** the plan names files, signatures, and tests; bodies are left to the builder except for the algorithms the signatures do not determine (HLC, LSEQ, shard ring).

## Execution Handoff

Plan complete and saved to `docs/superpowers/plans/2026-12-01-crdt-store.md`.
