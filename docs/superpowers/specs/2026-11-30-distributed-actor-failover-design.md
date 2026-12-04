# Design: Cluster-wide actor failover with state

Status: implemented on `feature/distributed-failover` (2026-12-01); 129 tests green
Related: [`docs/intent/openmesh-vm.md`](../../intent/openmesh-vm.md), [`docs/specs/SPEC-openmesh-vm.md`](../../specs/SPEC-openmesh-vm.md)

## 1. Intent

When a node dies, **every actor that lived on it must continue on a surviving node with its
state**, and the actors must be spread over the survivors. There is no shared store and no
external service. The cluster itself holds the state.

The motivating behaviour is Horde's `DynamicSupervisor` — children are distributed over the
cluster and survive node loss — with one deliberate difference: Horde restarts children from
their initial arguments, while this feature keeps the actor's last replicated state and mailbox.

The first user is the author. The target is a platform third parties build on, so the survival
contract must be explicit and testable, not accidental.

### Decision log from the design conversation

- **Scope:** all actors, not an opt-in "durable" subset.
- **State:** continuous replication is state-only and asynchronous. `flush` is the explicit
  barrier: it ships state **and** the pending mailbox and completes when the replica has stored
  and acknowledged that snapshot. Writes and messages after the last flush may be lost.
- **Flush without a replica:** throws `IllegalStateException`; it must never claim durability
  when no copy exists.
- **Copies:** one replica per actor (`k = 1`). An actor survives exactly one node failure.
- **No central store:** state is replicated between nodes; there is no shared disk, database, or
  object store.
- **Loss is allowed:** if the owner and its replica holder both die, the actor is gone, even if
  another node survives. If no node holding a copy survives, the state is gone.
- **Takeover:** the coordinator-free takeover target is chosen over the survivors; with `k = 1`
  and static membership this is the replica holder (see §5.4).

## 2. Goals

1. An actor created on any node has a replica on another live node before the next replication
   tick at the latest.
2. When a node is declared dead, all replicas it owned are promoted on the nodes that hold them;
   every actor from the dead node continues with its last replicated state and pending mailbox.
3. Promoted actors, and actors whose replica died, immediately get a new replica on a surviving
   node, so the cluster returns to `k = 1` after a failure.
4. The resulting placement is spread over the survivors (roughly evenly by actor count), without
   a coordinator, shared store, or new runtime dependency.
5. The contract is observable and tested: in a 3-node cluster, kill one node and observe all of
   its actors, exactly once, on the survivors, with the last flushed state.

## 3. Non-goals

- Automatic load-based rebalancing after failover. `move` remains the manual tool. Rendezvous
  hashing gives an approximately even split by actor count.
- More than one replica per actor, rack awareness, or configurable replication factor.
- Surviving the simultaneous loss of an actor's owner *and* replica holder.
- Shared/central storage (disk, database, object store) and disk persistence.
- Quorum, leases, or fencing. Network partitions can still produce two owners (see §7).
- Transferring state to a node that is not the replica holder during failover. The `TRANSFER`
  protocol exists and can be used by a future placement policy, but v1 promotes the holder.
- Off-heap storage for replica snapshots. Replicas remain `byte[]` on the heap, as today.
- Hot code reload or actor migration between incompatible versions.
- A replicated outbox. An actor's outgoing tells that have not been delivered when its node dies
  are lost, even if its state survives. This is documented next to the loss window.

## 4. Constraints

- Java 21, Maven, no runtime dependencies. The wire format stays hand-encoded.
- Actor state remains off-heap and opaque; replica snapshots are exact copies of the used region.
- Static membership: every node is started with the full peer list. A peer declared dead is
  re-admitted on first contact, on an equal incarnation (resume/partition), or on a newer
  incarnation (restart). A peer that sent `LEAVE` needs a strictly newer incarnation; see
  `LeaveRejoinTest` and `RejoinNeverContactedTest`.
- Failure detection is local heartbeat timeout (default 1500 ms, 200 ms interval). Detection
  times can differ per node; the directory converges by `(epoch, nodeId)`.
- Every node must register every actor behavior type before `start()`. An actor can only be
  promoted on a node whose `actorTypes` contains its type. This is an existing v0 limitation and
  remains an operational requirement (see §7).
- Replication is asynchronous and coalesced (default 50 ms tick). `flush` is the only
  acknowledged-state barrier.

## 5. Approaches considered

### 5.1 All nodes hold a copy of every actor (`k = n - 1`)

Every update is broadcast to all peers. Any survivor can promote any actor immediately; no
transfer is ever needed.

- **Pro:** the strongest availability for a fixed cluster and the simplest takeover.
- **Con:** `(n - 1)` times the sync traffic and `n` times the state memory. It also contradicts
  the chosen "no" to the two-simultaneous-failures scenario: the user only requires one failure,
  so the extra cost buys a guarantee that was explicitly not requested.

### 5.2 One replica, holder promotes (`k = 1`) — chosen

Each actor has exactly one replica on another live node, chosen by rendezvous hashing. On owner
death, the replica holder promotes. After promotion it chooses a new replica among the survivors.
The replica placement hash over the surviving set is the same function a failover target policy
would use, so the holder *is* the deterministic target. No transfer is needed.

- **Pro:** minimal change to the existing runtime, no new wire messages, no coordinator, no new
  storage; the existing replica/promotion path already does the hard part.
- **Pro:** the resulting distribution is already spread: actors from the dead node had replicas
  on different survivors, so both survivors take over a share.
- **Con:** only one failure is tolerated; the loss window is the last replication interval.
- **Con:** balance is by actor count, not by state size or CPU.

### 5.3 Central state store

Put actor state in shared storage (disk, database, object store) so any survivor can read it.

- **Pro:** any survivor can take over, and state can outlive the whole cluster.
- **Con:** a new external dependency, latency on every checkpoint, a new single point of failure,
  and a consensus problem of its own. It violates the project's "no runtime dependencies" and
  "own the important parts" principles and is a different project. Rejected.

### 5.4 Takeover target and transfer

The chosen model is 5.2 with one clarification. The target of a failover is defined as the
rendezvous winner over the set of surviving nodes (including the replica holder). Because the
replica was placed by the same function over that same set, the winner is the holder in the
static-membership case. If a future placement policy (load-aware, membership change) picks a
different target, the existing `TRANSFER` / `TRANSFER_ACK` protocol can move state and mailbox
to it. That path is **not** part of v1 and is not exercised by the acceptance tests.

This satisfies "any survivor can take over" in the sense that the set of possible owners is all
survivors and the actors are partitioned among them. It does **not** promise that an arbitrary
chosen survivor can take over an arbitrary actor without a copy; that would require 5.1 or 5.3.

## 6. Semantics (the contract)

### 6.1 Replication

- Every actor is replicated. The `durable` / `volatile` distinction is gone in behaviour:
  `createActor(id, type, durable)` is retained for source compatibility, but both values create a
  replicated actor. The new `createActor(id, type)` overload is the primary API. Internally the
  durability bit is always true; wire fields that carry it remain and always say true.
- At creation, a replica node is chosen by rendezvous over the currently alive peers (excluding
  self). "Alive" means a heartbeat has been received; configured-but-uncontacted peers are not
  selected. If no peer is alive, the actor has no replica and is not protected until one appears;
  the first contact assigns missing replicas.
- Continuous replication is asynchronous and does not resend a pending mailbox. A tick is
  skipped while the mailbox is non-empty; once it drains, the owner sends
  `(version, state, empty mailbox, owner, epoch, type)` and the replica stores it if the version
  is not older.
- `flush(actorId)` forces a **full** snapshot: state plus the pending mailbox, correlated by a
  snapshot id. It completes only when the replica has stored that snapshot and acknowledged the
  id. It is the only "this state is now on two nodes" barrier.
- Replication is coalesced: dirty actors are synced once per tick, not per message.

### 6.2 Failure and takeover

When a node is declared dead:

1. Every replica held for an actor owned by the dead node is promoted on its holder:
   restore state and mailbox, set `owner = self`,
   `epoch = max(directory epoch, replica epoch) + 1`, broadcast `PLACEMENT`.
2. The promoted cell immediately chooses a new replica among the surviving peers and syncs.
3. Every local actor whose replica was the dead node chooses a new replica and syncs
   (`handleReplicaDeath`).
4. Directory entries that still point at the dead node and have no local replica are kept for a
   failover grace period (`failureTimeout`) so new tells become pending instead of being dropped
   as "unknown actor". If no new owner appears, they are removed after the grace.
5. Placement broadcasts converge the directory on all survivors. Senders retry unresolved tells
   and route to the new owner.

Promotion is idempotent per actor: the replica is removed after promotion, and a placement with
the higher epoch wins if two nodes ever race. A promoted cell that loses the directory race is a
known split-brain edge; fencing is out of scope (see §7).

### 6.3 Survival condition

An actor survives a failure set **iff at least one node holding a copy (owner cell or replica)
is in the surviving set**.

Consequences:

- With `k = 1`, an actor survives the death of its owner or the death of its replica holder, but
  not both.
- If an actor's owner and replica holder both die, the actor is gone even if other nodes survive.
  No survivor can invent the state.
- If no node survives, the state is gone.
- With two nodes, the survivor takes over everything and has no replica; the next failure loses
  the state. Meaningful distribution requires at least three nodes.
- An actor whose replica has not yet been acknowledged can lose the writes after the last
  acknowledged snapshot. This is the accepted loss window.

### 6.4 Distribution

- Replicas are placed by rendezvous hashing over the alive peers. Promotion follows the same
  hash over the survivors. For a 3-node cluster with `N` actors on the dead node, each survivor
  takes roughly `N / 2`; no coordinator computes this.
- No rebalancing pass runs. `move` remains available for an operator or a future feature.
- The distribution is by actor count, not by state bytes. A follow-up can add load-aware
  placement; it is out of scope here.

### 6.5 Delivery during takeover

- A `flush` snapshot includes the pending mailbox. Promoted actors process it in order.
- Senders keep retrying unacknowledged `TELL`s and re-resolve the owner each time. The grace
  period keeps the placement visible so tells that arrive in the gap become pending; messages
  that arrive during the failure window are delivered to the new owner (at-least-once;
  duplicates allowed).
- `flush` on an actor whose replica died but has no replacement fails immediately with
  `IllegalStateException` instead of hanging or claiming success.
- Outgoing tells that have not been delivered when the sender's node dies are not replicated and
  are lost; there is no outbox in v1.

## 7. Risks and accepted limitations

| Risk | Impact | Mitigation / decision |
|---|---|---|
| Split brain: a partitioned owner keeps running while survivors promote | Two owners; losing side's writes are overwritten by the higher epoch | Accepted for v1; already documented. Quorum/leases are a separate project. |
| Replication lag | Last writes are lost on failover | Accepted (guarantee A). `flush` for critical points. Tests use `flush` before killing. |
| `k = 1` | Owner + replica loss is fatal | Explicit user decision. Documented in README and spec. |
| Type not registered on a survivor | Promotion fails; actor is lost | Operational requirement: register every type on every node before `start()`. Existing v0 limitation. A future protocol can advertise types and filter replica candidates. |
| `maxReplicas` limit (default 10,000) | A node holding replicas for a large cluster rejects new ones | Derive/document a limit appropriate for "every actor replicated"; test with a realistic count. |
| Replicator tick is single-threaded | Bursts of dirty actors can delay replication | Existing coalescing; measure with a many-actor test. If needed, bound the number of syncs per tick (round-robin) without changing the contract. |
| Replica snapshots are on the heap | Memory pressure and a deviation from the off-heap pillar | Existing behaviour; out of scope. Note as follow-up. |
| `TRANSFER` during a future rebalance | Two copies / split ownership if it fails mid-way | Existing move has the same caveat; v1 does not use it for failover. |
| No replicated outbox | An outgoing tell can be lost when its sender dies, even though the sender's state survives | Accepted v1 limitation; documented next to the loss window. A replicated outbox is a separate feature. |
| Flush without a replica | Callers might expect a durability barrier where none exists | `flush` throws; health reports the actor as unreplicated. |
| Orphan grace period | A genuinely gone actor stays visible for `failureTimeout` | Bounded by the same timeout; tells that arrive in the gap are retried, then dropped when the entry expires. |

## 8. API and CLI changes

- Public API: `createActor(String actorId, String type)` is the primary method. The
  `createActor(String, String, boolean)` overload is retained for source compatibility; both
  values now create a replicated actor and its Javadoc says so. The old flag should be removed in
  a later cleanup.
- `flush`, `tell`, `queryState`, `move`, `placement` keep their signatures; `flush` throws when
  no replica exists.
- CLI: `CREATE <actorId> [durable|volatile]` — the mode is optional and both values mean
  replicated; the reply is `OK <actorId> replicated` and no longer implies an unprotected mode.
  `WAIT <peer>` waits for the first heartbeat and is used by the process test before creating
  actors.
- `STATE` and `WHERE` output unchanged; `WHERE` is the observable way to see the distribution.
- No new wire message types. `PLACEMENT`, `STATE_SYNC`, `STATE_ACK`, `TELL` retry, and the
  existing promotion path are sufficient. The durability field in `PLACEMENT` / `STATE_SYNC` is
  always true.

## 9. Testing and acceptance

All new tests use real TCP and real nodes on ephemeral ports. Timing assertions poll with a
deadline; state assertions flush before a kill so the expected value is deterministic.

### 9.1 New tests

- `DistributedFailoverTest`: 3 nodes, 40 actors created with the old `volatile` value on A;
  flush; kill A; assert exactly one owner per actor, both B and C own a share, states match, and
  every actor gets a replacement replica. A second test kills B after re-replication and asserts
  C owns all 40.
- `NoSurvivingCopyTest`: an actor whose owner and replica holder are both gone is removed from
  the directory after the grace period and is not resurrected.
- `StartupLivenessTest`: an unreachable configured peer is not alive and is not selected as a
  replica; the actor is reported unreplicated and `flush` throws.
- `ProcessClusterFailoverIT`: three JVMs, create actors on A, flush, `destroyForcibly()` A,
  query from B and C, assert state and spread.

### 9.2 Existing tests to update

- `FailoverTest`: the single-node/no-live-peer case still exists and is intentional; `flush`
  throws and the actor is gone when its node dies. `NoSurvivingCopyTest` covers the two-holder
  loss separately.
- `ReplicationTest`: drop assertions that a volatile actor is not replicated.
- `MigrationTest`, `ClusterRoutingTest`, `LocalActorTest`: update `createActor` calls and CLI
  syntax.
- `ProcessFailoverIT`: update the CLI `CREATE` line.
- The acceptance matrix in `SPEC-openmesh-vm.md` gets new IDs (A9–A13) and a redefined A6.

### 9.3 Acceptance matrix (new/changed)

| ID | Criterion | Test |
|---|---|---|
| A9 | Every actor has one replica on another live node | `DistributedFailoverTest` |
| A10 | Killing a node promotes all its actors on survivors, with the last flushed state | `DistributedFailoverTest` |
| A11 | Surviving actors get a new replica; a second single-node failure preserves them | `DistributedFailoverTest.secondNodeDeathSurvivesAfterReReplication` |
| A12 | An actor with no surviving copy is gone and not resurrected | `NoSurvivingCopyTest` |
| A13 | Three real JVMs survive the forced kill of one node | `ProcessClusterFailoverIT` |
| A6 (revised) | Owner and replica both gone means the actor is gone | `NoSurvivingCopyTest` |

## 10. Documentation changes

- `docs/specs/SPEC-openmesh-vm.md`: change "durability is opt-in" to "every actor is replicated";
  update §2.3, §2.6, the acceptance matrix, and the known limitations (`k = 1`, split brain,
  type registration, loss window).
- `docs/intent/openmesh-vm.md`: decision 4 changes from "durable actors are replicated
  asynchronously, opt-in" to "every actor is replicated asynchronously; the last acknowledged
  snapshot is the survival contract". Record the change and its date.
- `README.md`: update design pillar 4, the quick start (`CREATE` without a flag), the two-node
  demo (with two nodes the survivor takes everything), and known limitations.
- `tasks/plan.md` / `tasks/todo.md`: add the feature plan after this design is approved.

## 11. Out of scope / builder's discretion

The builder may decide without another design round:

- The exact internal representation of "always replicated" (remove the boolean from `ActorCell`
  or keep it fixed true).
- Whether `maxReplicas` is derived from `maxDirectoryEntries` or raised with a documented
  default.
- Whether the old 3-argument `createActor` is removed or deprecated for one release.
- Batching or round-robin inside the replicator tick, as long as the contract and latency are
  documented and tested.

The builder must not change without a new design round:

- `k = 1`, the async last-snapshot guarantee, holder-promotion semantics, or the "no central
  store" decision.
- The survival condition in §6.3.
- The public wire format (a new message type or an incompatible field change).
- The no-quorum limitation and its documentation.

## 12. Implementation note

Implemented on `feature/distributed-failover` in a separate worktree, based on `ec5052c`. The
working tree also contains the earlier hardening fixes (flush snapshot correlation, state-only
replication, replica repair). The production-readiness audit followed with six lenses and fixed
BUG-045..050, SEC-016/017, DEBT-022..029, and PERF-014 (move-freeze death, pre-auth memory,
stdin/SIGTERM, bind address, orphan race, create limits, drop counters, mailbox-ack race,
lag warning, wire version, rejoin coverage, class split, lifecycle logging, durable cleanup,
cap docs, paced resync). Full suite: **129 tests, 0 failures, 0 errors** (2026-12-01),
including the three-JVM `ProcessClusterFailoverIT` (10 actors owned by B, 10 by C after A died).
