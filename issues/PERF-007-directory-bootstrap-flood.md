---
id: PERF-007
title: "Batch directory bootstrap instead of one placement frame per entry"
category: debt
severity: medium
status: fixed
labels: [bootstrap, directory, transport]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:843"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:448"
created: 2026-11-30
---

## Description

On first contact a node queues one `PLACEMENT` frame per directory entry. With 100k entries and a 4096-frame outbound queue, ~96k frames are dropped and never retried; `contacted` is already set, so the directory stays incomplete.

## Reproduction

Node A with 100,000 placements; start peer B: ~96k dropped frames, B's directory incomplete.

## Expected

A batched or paced directory-sync message delivers all placements within the bound and retries missing ones.

## Actual

One frame per entry, silent drops.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:843` — per-placement send loop.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:448` — 4096-frame queue.

## Acceptance Criteria

- [ ] Bootstrap is batched/chunked and completes for 100k entries without silent loss.
- [ ] Late-join test with a large directory passes.
- [ ] Full suite passes.

## Fix

A first contact now takes one directory snapshot and sends it in chunks of 512 placements, 25 ms apart. If the outbound queue is still above 2,048 frames, the next chunk is deferred; a per-peer guard prevents duplicate bootstrap runs. Placements are never silently dropped by the queue bound.

Test: `DirectoryBootstrapTest.aLargeDirectoryIsBootstrapPacedWithoutDroppingPlacements` (5,000 entries, above the 4,096-frame queue). Verification: `.\mvnw.cmd test` (89 tests, 0 failures).
