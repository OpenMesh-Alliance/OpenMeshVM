---
id: DEBT-026
title: "Log effective configuration at startup and shutdown"
category: debt
severity: medium
status: fixed
labels: [observability, lifecycle, operations]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:162"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:480"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:101"
created: 2026-12-01
---

## Description

`start()` and `shutdown()` emit no INFO lifecycle line. A running node does not record its id,
bound port, peers, timeouts, or resource limits, and shutdown is not distinguishable as graceful
or abrupt in the log. Some WARN/ERROR lines on the data path also omit the node id.

## Reproduction

Start a node with `STOP` on stdin; the only output is `READY` plus unrelated warnings. No
startup/effective-config or shutdown line appears.

## Expected

`start()` logs node id, bound port, peers, failure timeout, and limits at INFO; `close()` logs
graceful/abrupt shutdown. Data-path WARN/ERROR lines carry the node id (and peer/actor).

## Actual

Lifecycle is silent and some data-path logs are unattributed.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:162` — `start()`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:480` — `shutdown()`.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:101` — transport start.

## Acceptance Criteria

- [ ] Startup logs the effective configuration at INFO.
- [ ] Shutdown logs graceful vs. abrupt.
- [ ] Data-path WARN/ERROR lines carry the node id.
- [ ] The project's build and test suite pass.

## Fix

`start()` logs the node id, bind host/port, peers, heartbeat/failure/replication intervals,
mailbox budget, replica cap, and directory cap at INFO. `shutdown()` logs graceful vs. abrupt
shutdown with the id and port. Added `LifecycleLoggingTest`.

Verification: `.\mvnw.cmd test` → 124 tests, 0 failures.
