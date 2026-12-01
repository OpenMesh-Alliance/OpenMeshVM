---
id: BUG-065
title: "Bound post-handshake claimed ids and replica types in logs"
category: bug
severity: medium
status: fixed
labels: [security, logging, injection]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1035"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1225"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2217"
created: 2026-12-01
---

## Description

The handshake and placement paths render attacker-controlled ids through `displayId`, but the post-handshake rejection branches still interpolated `heartbeat.nodeId()`, `leave.nodeId()` and `hello.nodeId()` raw, and the promote-failure log interpolated a replica `type` raw. A member could inject newlines and send a 1 MB id, producing forged, unbounded records.

## Fix

All four paths use `TcpTransport.displayId`, which is bounded and replaces newlines/C1 controls/line separators.

Tests: `HeartbeatLogInjectionTest`, `PlacementLogInjectionTest`.

Verification: `.\mvnw.cmd test`.
