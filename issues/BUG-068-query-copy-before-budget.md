---
id: BUG-068
title: "Do not copy actor state for a query reply that cannot be queued"
category: bug
severity: medium
status: fixed
labels: [security, resource-exhaustion, query]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1852"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:257"
created: 2026-12-01
---

## Description

`QUERY` copied the whole state before `send` checked the control byte budget. A peer that did not read could send thousands of tiny queries, each forcing a full copy and then dropping the reply (measured: 3,000 queries over a 4 MiB state, 2,997 dropped).

## Fix

`TcpTransport.hasControlCapacity` checks the retained control bytes (including the frame currently being written) before `ActorCell.stateView()` runs; a query whose reply cannot be queued is dropped without copying. The check is conservative and does not change normal queries.

Test: `QueryCopyBudgetTest.aQueryStormDoesNotCopyStateForRepliesThatCannotBeQueued`.

Verification: `.\mvnw.cmd test`.

## Round-5 hardening (2026-12-01)

The capacity guard counts the in-flight control frame separately from data, so a large state sync does not reject otherwise admissible query replies.

