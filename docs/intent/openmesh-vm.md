# Intent: OpenMeshVM

Status: confirmed (2026-11-30)

## Statement of Intent

- **Outcome:** OpenMeshVM is a distributed actor runtime written in Java. Every actor keeps its state in serializable off-heap bytes managed by a custom allocator (no `Arena`). Actors can move between nodes, and their state survives a node crash through a replica on another node. Without another node, the state is gone.
- **User:** Third parties building distributed systems on the runtime. OpenMesh-Alliance is the umbrella; OpenMeshVM is its first project.
- **Why now:** The alliance is starting, and the VM is the foundation every other project will build on.
- **Success for v0:** Two nodes; an actor is created, receives messages, migrates byte-identically to the other node; a forced kill of the origin node lets the actor continue on the replica with the last replicated state, observable through a test/CLI.
- **Constraint:** Only truly necessary dependencies; Maven project at `OpenMesh-Alliance/OpenMeshVM`; every actor is replicated asynchronously at message boundaries, with at-least-once redelivery while the sender survives.
- **Out of scope for v0:** Disk persistence, auth/multi-tenancy, exactly-once, hot code reload, GUI, cross-language support, mature governance.

## Design Decisions Recorded During the Interview

1. Actors are mobile; migration is a first-class operation, not only a failure path.
2. State is canonical off-heap memory, not a checkpoint of a Java object graph.
3. No `java.lang.foreign.Arena`; memory management is implemented in the project for maximum control.
4. Every actor is replicated asynchronously; replication is no longer opt-in. A crash can lose state written after the last acknowledged snapshot.
5. The Alliance is an umbrella over independent projects, not a monorepo in the Apache sense. The code of the first project lives in a subdirectory for now.
6. (2026-12-01) On node death, all of its actors are taken over by the surviving nodes, spread across them, with their last replicated state. There is no central store; an actor whose owner and only replica both die is lost. This is the Horde-style failover contract.
