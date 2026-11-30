---
id: BUG-032
title: "Bound pending tells by bytes, not only count"
category: bug
severity: high
status: fixed
labels: [memory, delivery, limits]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:584"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1647"
created: 2026-11-30
---

## Description

`pendingTells` retained full payloads and was bounded only by 10,000 messages. 125 × 1 MB tells OOMed a 256 MB heap, and near-16 MiB frames could be retained.

## Reproduction

Blocked owner mailbox; loop `tell` with 1 MB payloads → OOM at ~125 pending.

## Expected

A configurable byte budget rejects new pending tells with a rate-limited warning before OOM.

## Actual

Count-only bound.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:584` — pending add.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1647` — count default.

## Acceptance Criteria

- [ ] `maxPendingTellBytes` bounds retained payload bytes; overflow is rejected and subtracted correctly.
- [ ] Ack/expiry/local-delivery release the byte budget.
- [ ] A regression test keeps pending tells within the budget.
- [ ] Full suite passes.

## Fix

Added `Builder.maxPendingTellBytes` (default 64 MiB) and an atomic byte counter updated on add/ack/expiry/local delivery; overflow drops with `WARN`.

Test: `PendingTellBytesTest.pendingTellBytesAreBounded`. Verification: `.\mvnw.cmd test` (84 tests, 0 failures).
