---
id: SEC-019
title: "Bound inbound and outbound queues by retained bytes, not only count"
category: bug
severity: medium
status: open
labels: [security, resource-limits, transport, queues]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:38"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:482"
  - "src/main/java/org/openmesh/vm/runtime/SerialExecutor.java:30"
created: 2026-12-01
---

## Description

Per-peer outbound queues cap frames (4,096) but retain no byte accounting; a single `QUERY_REPLY`
or `STATE_SYNC` can carry the full actor state. Inbound `SerialExecutor` queues also only count
tasks, so decoded 16 MiB frames can be retained behind a slow handler. A member that sends small
requests or large frames and stops reading can retain hundreds of MiB or more.

## Reproduction

A configured member sends ~1,200 tiny queries for an actor with a 256 KiB state and stops reading:
the outbound queue reaches the frame cap with ~335 MiB retained. Large inbound frames behind a
busy actor similarly bypass the byte bound.

## Expected

Both queues enforce configurable retained-byte budgets in addition to count; excess work is
dropped/rejected with rate-limited logs.

## Actual

Count-only bounds.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:38` — frame-only cap.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:482` — queue tracks count only.
- `src/main/java/org/openmesh/vm/runtime/SerialExecutor.java:30` — task-count only.
- SEC-006 claims byte bounds that are missing here.

## Acceptance Criteria

- [ ] A non-reading peer keeps queued bytes within the configured budget.
- [ ] A backed-up inbound queue rejects by bytes and releases capacity after drain.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
