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
