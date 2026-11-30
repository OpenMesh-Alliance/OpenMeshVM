---
id: BUG-008
title: "Align tell retry cadence and deadline with the spec"
category: bug
severity: medium
status: fixed
labels: [delivery, configuration, documentation]
files:
  - "docs/specs/SPEC-openmesh-vm.md:71"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:133"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:937"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:127"
created: 2026-11-30
---

## Description

The spec documents retries every 200 ms with a 5-second deadline. The runtime retries every 100 ms and defaults the deadline to 10 seconds; only the CLI overrides the deadline to 5 seconds. Embedders therefore get twice the documented retry rate and twice the redelivery window, increasing duplicate traffic and unbounded per-message resends.

## Reproduction

1. Build a node with defaults and inspect the scheduled retry interval / `callTimeout`.
2. Send a tell to a black-holed owner and count retransmissions for one second.

There is no configuration point for the retry interval; it is hardcoded.

## Expected

Defaults match the spec (200 ms, 5 s), or the spec is updated to the actual values and the retry interval becomes configurable.

## Actual

Hardcoded 100 ms tick (`OpenMeshNode.java:133`), `callTimeout` default 10 s (`:937`), CLI 5 s (`NodeMain.java:127`).

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:71` — documented 200 ms / 5 s.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:133` — `scheduleAtFixedRate(..., 100, 100, ...)`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:937` — `callTimeout = Duration.ofSeconds(10)`.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:127` — CLI uses 5000 ms.

## Acceptance Criteria

- [ ] Public defaults match the spec, or the spec is amended first.
- [ ] The retry interval is configurable and documented.
- [ ] A test counts retransmissions for one unacknowledged tell over 1 s and observes at most the documented cadence.
- [ ] Full suite passes.

## Fix

The public defaults now match the spec: retry every 200 ms (`Builder.retryInterval`) and a 5 s `callTimeout`. Both are configurable and validated. A transient disconnect also kicks one heartbeat into the outbound queue so reconnect happens immediately rather than at the next tick, which keeps the 200 ms cadence from turning a short socket close into a failure-timeout event.

Tests: `RetryConfigTest.defaultsMatchTheSpec`, `overridesAreHonoured`; the full suite was run three times consecutively without a failure. Verification: `.\mvnw.cmd test` (48 tests, 0 failures).
