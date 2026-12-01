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

## Regression (2026-12-01, final scan)

The periodic exchange repaired a changed directory, but a reconnect did not. Snapshot completion was recorded when chunks were merely enqueued, and a new session neither invalidated that record nor re-bootstrapped. A peer that received part of a snapshot, dropped the socket, and reconnected inside failureTimeout permanently missed the rest (0 of 300 placements in DirectoryReconnectTest before the fix).

- src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1288 - lastDirectoryVersions.put after enqueueing, not after delivery.
- src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1825 - disconnect did not resync.
- src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1228 - first contact only once.

## Fix (2026-12-01, final scan)

TcpTransport exposes a connect handler invoked when a new session becomes the registered one; OpenMeshNode.onPeerConnected clears the peer's contact/directory bookkeeping and sends a fresh snapshot. sendDirectoryChunk aborts without marking completion when a send fails. DirectoryReconnectTest reads 20 of 300 placements, waits for the snapshot to be written, reconnects before the failure timeout, and asserts all 300 arrive; it saw 0 without the fix.

Verification: mvnw.cmd test.

