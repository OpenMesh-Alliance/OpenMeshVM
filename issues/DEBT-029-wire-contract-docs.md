---
id: DEBT-029
title: "Align the ProtocolException contract and plan text with unknown-type handling"
category: debt
severity: low
status: fixed
labels: [documentation, wire-protocol]
files:
  - "src/main/java/org/openmesh/vm/transport/ProtocolException.java:3"
  - "tasks/plan.md:37"
  - "tasks/plan.md:100"
created: 2026-12-01
---

## Description

`ProtocolException` says it is raised when a frame cannot be decoded into a known message, but `Codec.decode` returns `WireMessage.Unknown` for an unknown type and the transport skips it. `tasks/plan.md` still lists "unknown type raises a typed exception" as acceptance and reports "89 tests" as the verification while the suite is 135.

## Evidence

- `src/main/java/org/openmesh/vm/transport/ProtocolException.java:3` — stale contract.
- `tasks/plan.md:37` — stale acceptance.
- `tasks/plan.md:100` — stale test count.

## Acceptance Criteria

- [x] The exception Javadoc and the plan state decode-to-`Unknown`/skip and encode-reject.
- [x] The plan's verification entry is updated or marked historical.
- [x] No behavior change.

## Fix

## Fix

Documentation-only: SPEC §3 now states that the runtime is one class by design up to about 3,000 lines, `tasks/plan.md` uses the same boundary, the `ProtocolException` contract and Task 4 acceptance match decode-to-`Unknown`, the wire table carries numeric type bytes in order, §2.3 matches the empty-mailbox tick, and §3.2 names the platform reader/writer threads.

Verification: `.\mvnw.cmd test`; no code behavior changed.
