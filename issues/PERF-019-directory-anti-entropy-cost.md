---
id: PERF-019
title: "Send the periodic directory snapshot only when the directory changed"
category: debt
severity: medium
status: fixed
labels: [performance, directory, anti-entropy, traffic]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:881"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1155"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:556"
created: 2026-12-01
---

## Description

The periodic anti-entropy exchange added for BUG-052 re-sends the entire directory to every alive peer every 10 s, one `PLACEMENT` frame per entry, even when nothing changed. A 100,000-entry directory is ~196 paced chunks (~5 s) per peer per interval, competing with tells and state syncs on the same data queue.

## Reproduction

Static: with `maxDirectoryEntries = 100,000`, each pass emits ~100,000 placements at ~10k frames/s per peer, re-triggered every 10 s. The existing `DirectoryAntiEntropyTest` asserts repeated syncs with no changes, which is exactly the wasted traffic.

## Expected

An idle directory produces no periodic traffic; after a change (or a dropped broadcast) the changed state is repaired.

## Actual

The full directory is re-sent forever regardless of changes.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:881` — periodic full sync per alive peer.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1155` — one frame per entry.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:556` — placements share the data queue.

## Acceptance Criteria

- [x] An idle directory produces no periodic placement frames.
- [x] A placement lost to a transient write still converges after a change.
- [x] `DirectoryAntiEntropyTest`, `DirectoryBootstrapTest`, and `LateJoinTest` stay green.
- [x] The project's build and test suite pass.

## Fix

## Fix

`Directory` keeps a monotonic version, bumped only when a placement actually changes. A peer records the version it last completed a snapshot for; the periodic check re-sends only when `directoryVersion` is newer and at most once per `directorySyncInterval`. An idle directory now produces no periodic traffic, while a change (including one whose broadcast was dropped) still converges.

Test: `DirectoryAntiEntropyTest.aChangedDirectoryIsRepairedButAnIdleOneStaysSilent` (first-contact snapshot, silence for two intervals, then a repair after a change). Verification: `.\mvnw.cmd test`.
