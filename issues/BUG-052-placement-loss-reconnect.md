---
id: BUG-052
title: "Repair one-shot placement loss on reconnect or periodically"
category: bug
severity: medium
status: fixed
labels: [directory, anti-entropy, reconnect]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:479"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:961"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1510"
created: 2026-12-01
---

## Description

A `PLACEMENT` whose write fails is dropped, not retried. Because first-contact bootstrap is one-shot and reconnect does not exchange the directory, a transient lost placement is never repaired. A short restart has the same effect.

## Expected

Placement dissemination retries until acknowledged or is repaired by periodic/reconnect anti-entropy.

## Actual

One lost frame can leave a peer with a stale or missing placement indefinitely.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:479` — failed write drops the frame.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:961` — bootstrap only on first contact.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1510` — reconnect does not resync.

## Fix

Live peers now exchange the directory periodically: `heartbeatTick` triggers `sendDirectoryTo` for any alive peer whose last sync is older than `directorySyncInterval` (new builder option, default 10 s). The paced chunk sender is reused, so a large directory is still deferred while the outbound queue is under pressure. First-contact bootstrap still runs immediately.

Test: `DirectoryAntiEntropyTest.aPeerReceivesTheDirectoryRepeatedlyWithoutNewEvents` connects a raw member after an actor exists (so the broadcast is lost), asserts the first-contact snapshot, then counts repeated placements with a 300 ms interval and requires at least 3. With the periodic trigger disabled the test sees 1. Verification: `.\mvnw.cmd test` (127 tests, 0 failures).


- [x] A dropped placement converges after reconnect or a periodic exchange.
- [x] A test drops one placement and asserts directory convergence.
