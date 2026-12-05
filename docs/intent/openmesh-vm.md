# Intent: OpenMeshVM

Status: confirmed (2026-11-30); session-host addendum proposed 2026-12-04; remote-health addendum 2026-12-05.

## Statement of Intent

- **Outcome:** OpenMeshVM is a distributed actor runtime written in Java. Every actor keeps its state in serializable off-heap bytes managed by a custom allocator (no `Arena`). Actors can move between nodes, and their state survives a node crash through a replica on another node. Without another node, the state is gone.
- **User:** Third parties building distributed systems on the runtime. OpenMesh-Alliance is the umbrella; OpenMeshVM is its first project.
- **Why now:** The alliance is starting, and the VM is the foundation every other project will build on.
- **Success for v0:** Two nodes; an actor is created, receives messages, migrates byte-identically to the other node; a forced kill of the origin node lets the actor continue on the replica with the last replicated state, observable through a test/CLI.
- **Constraint:** Only truly necessary dependencies; Maven project at `OpenMesh-Alliance/OpenMeshVM`; replication is opt-in per actor, asynchronous at message boundaries, with at-least-once redelivery.
- **Out of scope for v0:** Disk persistence, auth/multi-tenancy, exactly-once, hot code reload, GUI, cross-language support, mature governance.

## Design Decisions Recorded During the Interview

1. Actors are mobile; migration is a first-class operation, not only a failure path.
2. State is canonical off-heap memory, not a checkpoint of a Java object graph.
3. No `java.lang.foreign.Arena`; memory management is implemented in the project for maximum control.
4. Durable actors are replicated asynchronously, opt-in. A crash can lose state written after the last acknowledged snapshot.
5. The Alliance is an umbrella over independent projects, not a monorepo in the Apache sense. The code of the first project lives in a subdirectory for now.

## Addendum 2026-12-04: Session-host capabilities

Status: proposed, awaiting review. No code exists yet.

- **Trigger:** The first external consumer is a stateful, server-rendered web application (a
  Phoenix-LiveView-style server) built as its own artifact on top of OpenMeshVM.
- **Outcome:** The runtime can host per-client sessions. A caller can `ask` an actor and wait
  for one reply; an actor can push bytes to a local connection endpoint; a session can be
  created with a per-actor state size and deleted when its connection closes; the host can
  observe promotion and placement changes to reconnect clients after failover.
- **Constraint:** No new runtime dependency and no change to the actor contract (single
  message at a time, off-heap state, stateless behavior). The wire format changes; protocol
  version 2 is mandatory and mixed-version clusters are rejected.
- **Non-goals for this addendum:** cluster-wide create-if-absent (still needs quorum), a
  clustered or watchable CRDT store, durable timers, TLS/authentication, and incremental
  replication.
- **Success:** A durable session actor on node A answers an `ask`, is flushed, A is killed
  with `destroyForcibly()`, the replica promotes, and the same `ask` succeeds from node B with
  the state intact.

## Addendum 2026-12-05: Remote health and protocol 3

Status: accepted with the remote-health slice.

- **Wire protocol:** version 3. The two new frames are `HEALTH_REQUEST` (40) and
  `HEALTH_REPLY` (41); types 36-39 remain reserved for the cluster event bus and telemetry.
  Mixed-version clusters are still rejected at the handshake.
- **Remote health:** a read-only, advisory capability (`remoteHealth`, `clusterHealth`). It does
  not add a control plane, quorum, or a durability guarantee.
- **Consumer:** remote health is the first runtime dependency of the OpenMeshLive artifact; the
  cluster health dashboard polls it through `clusterHealth`.
