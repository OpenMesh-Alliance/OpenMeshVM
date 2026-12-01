---
id: DEBT-019
title: "Include the node id in operational logs and document log-level control"
category: debt
severity: medium
status: fixed
labels: [observability, logging, operations]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:585"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:609"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:229"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:143"
created: 2026-12-01
---

## Description

Several WARN/ERROR paths omit the local node id, and there is no documented JUL configuration or CLI option for DEBUG. Multi-node deployments cannot reliably attribute a warning to a node or enable diagnostics through the documented interface.

## Expected

Every operational warning identifies the node plus peer/actor/event, and a documented flag or properties file controls log level.

## Actual

Attribution is inconsistent and DEBUG requires external JUL knowledge.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:585` — unknown-actor warning lacks node id.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:609` — pending-tell limit warning lacks node id.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:229` — accept warning lacks node id.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:143` — no logging option.

## Acceptance Criteria

- [x] Operational WARN/ERROR lines include the node and relevant peer/actor/event.
- [x] A documented CLI flag or JUL properties file enables DEBUG.
- [x] A test asserts representative fields are present.

## Fix

The remaining operational warnings now carry `[selfId]`, including unknown-actor drops, pending-tell limits/expiry, accept/handshake failures, and outbound send failures. `NodeMain` accepts `--log-level INFO|DEBUG|WARN|ERROR` and maps DEBUG to JUL `FINE`.

Tests: `NodeLogAttributionTest.operationalWarningsNameTheNode`; CLI check `"STOP" | java ... --log-level DEBUG` prints `READY a <port>`. Verification: `.\mvnw.cmd test` (107 tests, 0 failures).

## Regression (2026-12-01, round 2)

The fix claimed `[selfId]` on outbound send failures, but several operational paths still omit it, and `--log-level` is not in the documented flag list.

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2176` - outbound send-failure WARN has no node id.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1885` - replica-loss WARN has no node id.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:921` - placement-handler ERROR has no node id.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:441` - protocol-error WARN has no node id.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:604` - outbound-queue-full WARN has no node id.
- `docs/specs/SPEC-openmesh-vm.md:173` and `README.md` - `--log-level` exists in `NodeMain` but is not documented.

Acceptance: the named paths carry `[selfId]`, `NodeLogAttributionTest` covers send-failure and replica-loss, and SPEC/README list `--log-level` with values and default.

## Fix (2026-12-01, round 2)

Every remaining operational WARN/ERROR in `OpenMeshNode` (send failures, replica loss, placement/handler failures, transfer/repair/promotion paths, queue overflow) now starts with `[selfId]`; `TcpTransport` protocol errors and outbound-queue overflow do the same. `NodeLogAttributionTest` adds a lost-replica case and `TransportFailureLogTest` requires `[a]` on the send-failure warning. SPEC §5 and README document `--log-level INFO|DEBUG|WARN|ERROR` (default `INFO`, `DEBUG` maps to JUL `FINE`).

Verification: `.\mvnw.cmd test` (136 tests, 0 failures).

## Fix (2026-12-01, final scan)

ActorCell warnings/errors now start with [ownerNode]; SerialExecutor is labelled (data:peer / control:peer) in its error records; NodeMain's stdin warning names the node; the INFO lifecycle lines for replica promotion/replacement/drop carry [selfId].


## Round-4 verification (2026-12-01)

Remaining DEBUG records (connection close, tell drop/deferral, unknown wire type, shutdown skips, promotion skip) now carry [selfId]; the SerialExecutor ERROR prefix names the local node.

