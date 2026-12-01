---
id: DEBT-031
title: "Make the replication wording match the empty-mailbox snapshot"
category: debt
severity: low
status: fixed
labels: [documentation, replication]
files:
  - "docs/specs/SPEC-openmesh-vm.md:50"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:800"
created: 2026-12-01
---

## Description

SPEC §2.3 calls the continuous replication tick "state-only" and says it does not copy the mailbox, while §3.1 and the code send `mailboxIncluded = true` with an empty mailbox once the mailbox has drained. A replica implemented literally from §2.3 can keep a stale mailbox and reintroduce the replay/loss class BUG-036 fixed.

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:50` — "state-only ... without copying the mailbox".
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:800` — the tick calls `sendSync(cell, true)`.

## Acceptance Criteria

- [ ] §2.3 and §3.1 agree on what the tick sends.
- [ ] The wording matches the actual code path.
- [ ] No behavior change.

## Fix

## Fix

Documentation-only: SPEC §3 now states that the runtime is one class by design up to about 3,000 lines, `tasks/plan.md` uses the same boundary, the `ProtocolException` contract and Task 4 acceptance match decode-to-`Unknown`, the wire table carries numeric type bytes in order, §2.3 matches the empty-mailbox tick, and §3.2 names the platform reader/writer threads.

Verification: `.\mvnw.cmd test`; no code behavior changed.

## Fix (2026-12-01, final scan)

README no longer calls the CLI replication cadence 50 ms: it states that 50 ms is the API default and the CLI configures 20 ms (matching NodeMain).


## Round-4 verification (2026-12-01)

README now states the API defaults (50 ms replication, 200 ms heartbeats) and the CLI overrides (20 ms / 100 ms) and describes the empty-mailbox tick; NodeMain was not changed.

