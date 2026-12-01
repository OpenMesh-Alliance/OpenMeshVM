---
id: BUG-066
title: "Rate-limit reconnect directory resync and remove duplicate snapshots"
category: bug
severity: medium
status: fixed
labels: [security, resource-exhaustion, directory]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1248"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1315"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:402"
created: 2026-12-01
---

## Description

Every registered session cleared the peer's directory markers, so a ~100-byte handshake forced a full O(directory) snapshot; a simultaneous-connect candidate replacement fired the connect callback twice, and the cleared markers also made the periodic tick resend. Reconnecting in a loop amplified to ~100k placements per attempt on a 100k-entry directory.

## Fix

The connect handler only marks a resync as pending; the first heartbeat for that session performs it. Directory resyncs are limited to one per peer per second (a skipped one stays pending and retries), restart reconciliation has its own one-per-second limit, and the periodic version/interval markers are preserved across reconnects. A generation token supersedes an in-flight snapshot. The transport announces a connect only when the new session replaces a closed/absent one, not when a live candidate is swapped during simultaneous connect.

Test: `DirectoryResyncRateTest.rapidReconnectsSendAtMostOneFullSnapshot`; `DirectoryReconnectTest` still converges.

Verification: `.\mvnw.cmd test`.
