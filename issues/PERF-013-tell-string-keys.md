---
id: PERF-013
title: "Use primitive or record keys instead of concatenated strings on the tell path"
category: debt
severity: low
status: fixed
labels: [allocation, tell, hot-path]
files:
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:226"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1742"
created: 2026-12-01
---

## Description

Every enqueue builds `sender + "#" + id` for dedup, and every cross-node tell/retry builds `actor + "#" + id` for the pending table. These short-lived strings and their backing arrays scale with message rate.

## Expected

Dedup and pending tables use a record or primitive composite key.

## Actual

One to two String allocations per tell plus retry rebuilds.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:226` — dedup key concatenation.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1742` — `tellKey` concatenation.

## Acceptance Criteria

- [x] No per-tell String is allocated for dedup or pending lookup.
- [x] Delivery and dedup tests remain green.

## Fix

Dedup uses `MessageKey(sender, messageId)` and the pending table uses `TellKey(actor, messageId)` records instead of concatenated strings.

Verification: `.\mvnw.cmd test` (111 tests, 0 failures), including the tell/dedup/retry tests.
