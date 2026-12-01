---
id: SEC-021
title: "Bound outbound per-peer queues by retained bytes"
category: bug
severity: medium
status: fixed
labels: [security, resource-exhaustion, transport, amplification]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:38"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:618"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1758"
created: 2026-12-01
---

## Description

Outbound per-peer queues were bounded only by frame count. A small inbound request produces a full-state `QUERY_REPLY`, and a non-reading peer pins one state copy per queued reply: measured ≈60 KB of inbound frames retained ≈335 MB outbound (≈5,800×) with a 256 KiB state and a 1,024-frame control queue. The same applies to queued `STATE_SYNC`/`TRANSFER` frames for a replica that stops reading.

## Reproduction

`OutboundAmplification`: a member sends 1,200 tiny queries for an actor with a 256 KiB state and never reads; the control queue grows to 1,023 frames and the heap grows by ~335 MiB.

## Expected

Every outbound queue enforces a retained-byte budget in addition to the frame count; excess frames are dropped (logged, rate-limited).

## Actual

Only frame counts are bounded.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:38` — count-only constants.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:618` — offer by count.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1758` — a query copies the whole state.

## Acceptance Criteria

- [x] Outbound queues bound retained bytes per peer and drop excess frames.
- [x] A regression with a non-reading peer stays within the configured budget.
- [x] The project's build and test suite pass.

## Fix

`OutboundFrame` carries the `WireSize.estimate` of the message; each peer tracks `queuedBytes` and drops a frame that would exceed `MAX_OUTBOUND_BYTES` (64 MiB) across its data and control queues. Liveness frames (heartbeat/`LEAVE`) are exempt and tiny. `TcpTransport.outboundQueuedBytes()` exposes the diagnostic.

Test: `OutboundByteBudgetTest.aNonReadingPeerCannotGrowTheOutboundQueueBeyondItsByteBudget` (20 × 4 MiB tells to a non-reading peer stay ≤ 64 MiB; without the budget it measured 79.7 MB). Verification: `.\mvnw.cmd test`.
