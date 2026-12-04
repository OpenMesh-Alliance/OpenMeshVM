---
id: DEBT-036
title: "Align the wire preamble, CLI wait window, and flag list with the code"
category: debt
severity: medium
status: open
labels: [docs, wire-protocol, cli]
files:
  - "docs/specs/SPEC-openmesh-vm.md:120"
  - "docs/specs/SPEC-openmesh-vm.md:193"
  - "docs/specs/SPEC-openmesh-vm.md:180"
created: 2026-12-01
---

## Description

The docs drifted from the post-fix runtime: SPEC §3.1's prose says `HELLO(nodeId)` although the
codec writes a protocol version; `WAIT` is documented as 5 s but uses 60 s; the flag list omits
`--bind`/`--log-level`; the architecture diagrams still say "state-only" although the tick sends
`mailboxIncluded=true` with an empty mailbox; the replica-store rule omits the equal-version/newer-
mailbox case that flush relies on; liveness is described as heartbeat-only although read progress
marks a peer alive; the acceptance matrix omits the three-JVM process test and reuses A13; and the
`move` Javadoc promises `IllegalArgumentException` for the remote "already owner" case that throws
`IllegalStateException`.

## Reproduction

`Select-String -Path docs/specs/SPEC-openmesh-vm.md -Pattern 'HELLO\\(nodeId\\)|max 5 s|--log-level|--bind'`
shows the stale text.

## Expected

The prose, wait window, and flag list match the code; `--bind` and its loopback default are
documented in the spec and README.

## Actual

Stale/omitted documentation.

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:120` — versionless HELLO prose.
- `docs/specs/SPEC-openmesh-vm.md:193` — 5 s wait.
- `docs/specs/SPEC-openmesh-vm.md:180` — flags omit `--bind`/`--log-level`.
- `docs/specs/SPEC-openmesh-vm.md:109` / `README.md:130` — state-only diagram.
- `docs/specs/SPEC-openmesh-vm.md:54` / design:141 — incomplete replica-store rule.
- `docs/specs/SPEC-openmesh-vm.md:50,95` — heartbeat-only liveness.
- `docs/specs/SPEC-openmesh-vm.md:284` — A13 collision / missing process test.
- `OpenMeshNode.java:396` — `move` exception Javadoc.

## Acceptance Criteria

- [ ] The stale statements are gone; `--bind`/loopback default is documented.
- [ ] The diagrams, replica-store rule, liveness wording, acceptance matrix, and `move` Javadoc
  match the code.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
