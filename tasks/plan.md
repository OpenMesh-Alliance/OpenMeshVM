# Implementation Plan: OpenMeshVM v0

## Overview

Build the v0 runtime described by `docs/specs/SPEC-openmesh-vm.md`: off-heap actor state, a dependency-free TCP cluster, replicated durable actors, explicit migration, and failover after an abrupt node death. Verification at every checkpoint is `.\mvnw.cmd test`.

## Architecture Decisions

- **Own slab allocator over direct `ByteBuffer`:** satisfies "off-heap, no Arena, maximum control" without `Unsafe` or FFM preview flags. Bounds-checked access, deterministic reuse, testable.
- **Stateless behaviors + opaque byte state:** the only way to make migration and replication truly byte-identical; prevents hidden Java-heap state.
- **One wire codec, one transport:** no abstractions we do not need yet. Length-prefixed frames over TCP; hand-written codec.
- **Async, coalesced replication with explicit `flush`:** matches the opt-in/async decision and gives tests a deterministic barrier.
- **Placement epochs + broadcast:** simple last-writer-wins directory; conflict resolution without a consensus layer in v0.
- **Shared virtual-thread executor with per-actor scheduling flag:** serialized actor execution without one thread per actor.
- **CLI over stdin for the process test:** lets a test drive two real JVMs and use `destroyForcibly()` as `kill -9`, with no extra admin server.

## Task List

### Phase 1: Skeleton
- [x] Task 1: Maven project, wrapper, README, `.gitignore`
  - Acceptance: `.\mvnw.cmd -v` works; `.\mvnw.cmd -q -DskipTests package` succeeds.
  - Verify: commands above.
  - Files: `pom.xml`, `mvnw*`, `.mvn/`, `.gitignore`, `README.md`.

### Phase 2: Memory and state
- [x] Task 2: `OffHeapBlock` + `OffHeapAllocator`
  - Acceptance: blocks are off-heap, reusable after free, bounds-checked, closed allocator rejects use.
  - Verify: `OffHeapAllocatorTest`.
  - Files: `memory/OffHeapBlock.java`, `memory/OffHeapAllocator.java`, test.
- [x] Task 3: `ActorState` view + `ActorId`
  - Acceptance: primitives and byte arrays round-trip; export/import is exact; used length tracked.
  - Verify: `ActorStateTest`.
  - Files: `api/ActorState.java`, `api/ActorId.java`, test.

### Phase 3: Transport
- [x] Task 4: Wire messages + codec
  - Acceptance: every message type round-trips; an unknown type decodes to `WireMessage.Unknown`, is skipped by the transport, and the connection stays open (forward compatibility); only encoding an unknown type is rejected.
  - Verify: `CodecTest`.
  - Files: `transport/WireMessage.java`, `transport/Codec.java`, test.
- [x] Task 5: `TcpTransport`
  - Acceptance: two transports exchange a message; handshake identifies peers; abrupt close is observable.
  - Verify: `TcpTransportTest`.
  - Files: `transport/Transport.java`, `transport/TcpTransport.java`, test.

### Phase 4: Local runtime
- [x] Task 6: `ActorCell`, scheduler, `CounterActor`, `OpenMeshNode` local path
  - Acceptance: create/tell/query on one node; per-actor order; state mutations visible.
  - Verify: `LocalActorTest`.
  - Files: `runtime/ActorCell.java`, `runtime/OpenMeshNode.java`, `api/Actor.java`, `api/ActorContext.java`, `api/Message.java`, `demo/CounterActor.java`, test.

### Phase 5: Cluster
- [x] Task 7: Directory + placement broadcast + routing + retry
  - Acceptance: actor created on A answers `tell`/`query` from B over TCP.
  - Verify: `ClusterRoutingTest`.
  - Files: `runtime/Directory.java`, `runtime/Placement.java`, `runtime/OpenMeshNode.java`, `transport/WireMessage.java`, test.

### Phase 6: Durability
- [x] Task 8: Replica selection, `STATE_SYNC`, `flush`
  - Acceptance: durable actor replicates; flush waits for acknowledged version.
  - Verify: `ReplicationTest`.
  - Files: `runtime/OpenMeshNode.java`, test. (Replication lives in the node: the runtime is one ~2,600-line class by design until it passes ~3,000 lines or a second project needs the pieces, at which point replication becomes a package-private collaborator.)
- [x] Task 9: Failure detection + promotion
  - Acceptance: owner death promotes replica with last flushed state; without replica the actor is gone.
  - Verify: `FailoverTest`.
  - Files: `runtime/OpenMeshNode.java`, test. (Failure detection shares the same single-class boundary as replication; both move out together.)

### Phase 7: Migration
- [x] Task 10: `move` protocol with byte-identical transfer
  - Acceptance: state identical before/after; processing continues on target; freeze mailbox is pushed.
  - Verify: `MigrationTest`.
  - Files: `runtime/OpenMeshNode.java`, `runtime/ActorCell.java`, test.

### Phase 8: Process-level proof
- [x] Task 11: `NodeMain` CLI + process test
  - Acceptance: two real JVMs; create/tell/flush on A; `destroyForcibly()` A; B serves the actor and accepts new messages.
  - Verify: `ProcessFailoverIT`.
  - Files: `cli/NodeMain.java`, `it/ProcessFailoverIT.java`.

### Phase 9: Wrap-up
- [x] Task 12: README, spec sync, full test run
  - Acceptance: `.\mvnw.cmd test` green; README shows how to run the demo and explains limitations.
  - Verify: full test run output.
  - Files: `README.md`, `docs/specs/SPEC-openmesh-vm.md` if needed.

## Session-host track (v0.1 — merged into `main`)

The session-host API (ask/reply, push endpoints, per-actor capacity, deletion, ownership
events) is specified in `docs/specs/SPEC-openmesh-vm.md` §12 and planned in
`docs/superpowers/plans/2026-12-04-session-host-api.md`.

- [x] Task 13: Session-host API end to end
  - Acceptance: SPEC §10 v0.1 criteria; `SessionFailoverIT` proves ask + flush + kill + ask.
  - Verify: the plan's per-task tests, then `.\mvnw.cmd test` (see the verification log).
  - Files: `api/`, `memory/SizeClasses.java`, `runtime/`, `transport/`, `cli/NodeMain.java`, tests.
  - Status: implemented and merged into `main` with the failover and store lines (2026-12-05).

## Checkpoints

- After Task 5: codec + transport green.
- After Task 7: cluster routing green over real TCP.
- After Task 10: all in-JVM behavior green (migration, failover).
- After Task 11: process-level kill proof green.
- Final: full suite green, docs consistent.

## Verification Log

- 2026-11-30: `.\mvnw.cmd test` → 32 tests, 0 failures, 0 errors.
- 2026-11-30: suite repeated three times in a row → all green (no observed flakiness).
- 2026-11-30: `.\mvnw.cmd -DskipTests package` → `target/openmesh-vm-0.1.0-SNAPSHOT.jar` (90,456 bytes).
- 2026-11-30: `ProcessFailoverIT` spawned two JVMs (e.g. pids 23936 / 23200), migrated `counter-2` to node b, killed node a with `destroyForcibly()`, and node b reported `STATE counter-1 3 b 2` (the flushed value) followed by `STATE counter-1 7 b 3` after another message.
- 2026-11-30: `ActorMessagingTest` guards against the two-actor send deadlock found in review by separating mailbox and state locks.
- 2026-11-30 (historical): production-readiness rounds 1-4 fixed 66 findings. That run's verification was `.\mvnw.cmd test` -> 89 tests, 0 failures. The current suite count is in the latest verification entry below.
- 2026-12-01: socket layer (design `docs/superpowers/specs/2026-12-01-socket-library-design.md`,
  plan `docs/superpowers/plans/2026-12-01-socket-library.md`) added and adopted. `.\mvnw.cmd test`
  → 338 tests, 0 failures, 0 errors, BUILD SUCCESS (JDK 25 local, includes `ProcessFailoverIT`).
  `TcpTransport.java` 901 → 896 lines: `acceptLoop`, `serveAccepted`, `openInbound`, and the accept
  counter are gone; the library owns accept, limits, and drain. `maxInboundConnections` stays a hard
  cap because the transport configures `maxConnectionsRetryCount(0)`.
- 2026-12-01: socket-layer tests green per task: `SocketServerConfigTest` 2, `SocketServerAcceptTest`
  2, `ReadTimeoutTest`+`HandlerFailureTest` 2, `ConnectionLimitTest` 1, `DrainTest` 3 +
  `QuiescentStopTest` 1, `SuspendResumeTest` 1, `ExternalCloseTest` 1, `PackageBoundaryTest` 1.
- 2026-12-04: session-host track (`feature/session-host-api`) implemented per
  `docs/superpowers/plans/2026-12-04-session-host-api.md`. After the review fix pass,
  `.\mvnw.cmd -B test` → 426 tests, 0 failures, 0 errors, BUILD SUCCESS (JDK 25).
  `SessionFailoverIT` spawned two JVMs, created a
  durable 16 KiB session, `ASK`ed it, flushed, killed the owner with `destroyForcibly()`, re-asked
  on the peer (`ASK 5`), told it to 8, deleted it (`DELETE ok`), and a later `ASK` returned `ERR`.
  The baseline `ControlQosTest` flake did not recur in the final run.
- 2026-12-05: consolidated `feature/session-host-api`, `feature/distributed-failover`, and
  `feature/crdt-store` into `main`. The failover branch's old transport was not restored; its
  unique pieces (loopback bind, lifecycle/lag logging, distributed-failover tests, `WAIT`)
  were ported onto the current socket stack. The store plane is wired into the node and uses
  wire types 23-35 (actor/session planes keep 1-22). Final `.\mvnw.cmd -B test` → 549 tests,
  0 failures, 0 errors, BUILD SUCCESS (JDK 25), including `SessionFailoverIT`,
  `ProcessClusterFailoverIT`, and the store cluster/failover tests. The temporary feature
  worktrees and local feature branches were removed; `origin` was not pushed.

## Risks and Mitigations

| Risk | Impact | Mitigation |
|---|---|---|
| Timing flakiness in failure detection | High | Configurable timeouts, polling helpers with deadlines, generous margins |
| Windows `destroyForcibly` semantics differ from SIGKILL | Medium | Document equivalence; verify promotion via second process, not shutdown hooks |
| Actor state accidentally kept in Java fields | High | Stateless behavior contract, code review, demo actor only uses `ActorState` |
| Replication races with migration/failover | High | All transitions under the actor lock; epoch-based placement; explicit flush barrier |
| Process test classpath issues | Medium | Runtime has zero dependencies; spawn `java -cp target/classes` |

## Open Questions (deferred, not blocking v0)

- Supervision trees and failure semantics for actor-level crashes.
- Stable storage / event sourcing for durable state.
- Quorum-based ownership to eliminate split brain.
- Replica placement that rebalances as nodes join.
- Wire-format version negotiation.
- Telemetry as its own package (`org.openmesh.vm.telemetry`), planned 2026-12-01. Layers below it
  (socket/transport, runtime) emit events and do no inline logging; the package is the consumer.
  Recorded now so the socket layer is designed with emission points, not with a logging dependency.

## Post-v0: Cluster-wide actor failover (2026-12-01)

Design: [`docs/superpowers/specs/2026-11-30-distributed-actor-failover-design.md`](../docs/superpowers/specs/2026-11-30-distributed-actor-failover-design.md)

### Task list

- [x] Task 1: Replicate every actor, not only `durable` ones; keep the old flag as a compatibility no-op.
  - Acceptance: an actor created with the old `volatile` value gets a replica and survives owner death.
  - Verify: `DistributedFailoverTest`.
  - Files: `runtime/OpenMeshNode.java`.
- [x] Task 2: Do not treat configured-but-uncontacted peers as alive or as replicas; assign missing replicas on first contact.
  - Acceptance: `isAlive` and health report false/0 before the first heartbeat; `flush` throws while unreplicated.
  - Verify: `StartupLivenessTest`.
  - Files: `runtime/OpenMeshNode.java`, test.
- [x] Task 3: Promote all replicas from a dead node, spread over the survivors, and install replacement replicas.
  - Acceptance: 40 actors from A are served by B and C, both own a share, no duplicates, and every actor gets a new replica.
  - Verify: `DistributedFailoverTest`.
  - Files: `runtime/OpenMeshNode.java`, test.
- [x] Task 4: Make promotion epoch dominate a stale directory entry and keep a failover grace window for orphaned placements.
  - Acceptance: promotion uses `max(directory, replica) + 1`; tells in the gap become pending; orphaned entries expire after `failureTimeout`.
  - Verify: `NoSurvivingCopyTest`, full suite.
  - Files: `runtime/OpenMeshNode.java`, test.
- [x] Task 5: Second failure after re-replication.
  - Acceptance: after A dies and replacement replicas are flushed, killing B leaves C owning every actor.
  - Verify: `DistributedFailoverTest.secondNodeDeathSurvivesAfterReReplication`.
- [x] Task 6: CLI `WAIT <peer>` and process-test readiness.
  - Acceptance: `ProcessFailoverIT` waits for first contact before `CREATE`/`FLUSH`.
  - Verify: `ProcessFailoverIT`.
- [x] Task 7: Three-JVM process test (`ProcessClusterFailoverIT`).
  - Acceptance: kill A with `destroyForcibly()`, query from B and C, assert state and spread.
  - Verify: `ProcessClusterFailoverIT` (20 actors: 10 owned by B, 10 by C).
- [x] Task 8: Spec, intent, README, plan/todo sync.
  - Acceptance: documents describe every-actor replication, `k = 1`, no outbox, and the survival condition.
  - Verify: review.

### Verification log

- 2026-12-01: `.\mvnw.cmd test` → 98 tests, 0 failures, 0 errors (feature branch worktree).
- 2026-12-01: `DistributedFailoverTest` (2 tests) and `NoSurvivingCopyTest` green.
- 2026-12-01: `ProcessClusterFailoverIT` green: killed A forcibly, B and C each owned 10 of 20 actors, `unreplicated=0`, `replicas=10` per survivor.
- 2026-12-01: production-readiness loop fixed BUG-045..050, SEC-016/017, DEBT-022..029, PERF-014; full suite 129 tests, five consecutive green runs after the flake fixes.

## Post-v0: Remote health (2026-12-05)

### Verification log

- 2026-12-05: Remote health. `.\mvnw.cmd test` → BUILD SUCCESS (567 tests, 0 failures, 0 errors,
  0 skipped), `RemoteHealthTest` 8/8 and `HealthWireTest` 2/2 green. Covered: codec round-trips
  with and without store, all-fields health mapping, cluster aggregation with one and two silent
  peers, unknown node, timeout, the 64-probe budget (the 65th fails fast), proportional WireSize,
  and protocol 3 rejection.
- 2026-12-05: Run on JDK 25 (Temurin 25.0.5) locally; no JDK 21 installed on this machine, so the
  JDK 21 leg is covered by CI only.

