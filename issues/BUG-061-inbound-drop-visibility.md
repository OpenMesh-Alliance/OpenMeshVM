---
id: BUG-061
title: "Count and rate-limit inbound queue drops"
category: bug
severity: medium
status: fixed
labels: [observability, backpressure, logging]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1088"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1120"
  - "src/main/java/org/openmesh/vm/runtime/NodeHealth.java:12"
created: 2026-12-01
---

## Description

A full inbound queue rejected the frame on the peer's socket-reader thread and wrote one WARNING per rejected frame. Once a slow actor filled the 4,096-frame queue, a fast sender produced a stderr write at wire rate. The loss itself was invisible in `STATUS`, which only reported outbound drops.

## Fix

`recordInboundDrop` increments a node-level `inboundDroppedFrames` counter and logs at most one warning per peer per second, including the number of drops since the previous record. `NodeHealth`/`STATUS` expose `inboundDropped`, `outboundBytes`, `repairs` and `repairAgeMs`; the repair queue records enqueue timestamps.

Tests: `InboundDropAccountingTest.aFloodedInboundQueueIsCountedAndLoggedAtMostOncePerSecond`.

Verification: `.\mvnw.cmd test`.
