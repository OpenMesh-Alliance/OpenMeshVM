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

SPEC §3.1's prose still says the first frame is `HELLO(nodeId)` although the codec now writes a
protocol version (the table already includes it). The CLI section says `WAIT` blocks at most 5 s,
but `NodeMain` uses 60 s. The flag list omits `--bind` and `--log-level`, and the README demo has
no bind step, so a documented multi-host setup listens only on loopback.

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

## Acceptance Criteria

- [ ] The stale statements are gone; `--bind`/loopback default is documented.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
