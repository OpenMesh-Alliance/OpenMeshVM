---
id: DEBT-005
title: "Fix documentation drift in CLI, acceptance matrix, and allocator contract"
category: debt
severity: low
status: fixed
labels: [documentation, cli, tests]
files:
  - "docs/specs/SPEC-openmesh-vm.md:160"
  - "docs/specs/SPEC-openmesh-vm.md:177"
  - "docs/specs/SPEC-openmesh-vm.md:252"
  - "src/main/java/org/openmesh/vm/memory/OffHeapAllocator.java:16"
created: 2026-11-30
---

## Description

Several docs no longer match the implementation: the CLI section contains a placeholder command and omits `FLUSH`/`WHERE` responses plus the timeout flags; the acceptance matrix names a test method that does not exist; and the allocator Javadoc claims "not thread-safe" although every public method is synchronized.

## Reproduction

Follow SPEC §5, try the placeholder command, check the response list against `NodeMain`, run `-Dtest=FailoverTest#noReplica` (no such method), and read the allocator class comment.

## Expected

Docs describe the real commands, flags, responses, test names, and synchronization guarantee.

## Actual

- `.\mvnw.cmd -q compile exec:java?` is a placeholder marked "not used".
- `FLUSH <version>` and `WHERE <actor> <node> <epoch>` are missing from the response list.
- `--failure-timeout-ms` / `--call-timeout-ms` and `QUIT` are undocumented.
- `FailoverTest.noReplica` does not exist (actual: `actorWithoutReplicaIsGoneAfterNodeDeath`).
- Allocator says "not thread-safe" but is fully synchronized.

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:160` — placeholder command.
- `docs/specs/SPEC-openmesh-vm.md:177` — incomplete response list.
- `docs/specs/SPEC-openmesh-vm.md:252` — nonexistent test name.
- `src/main/java/org/openmesh/vm/memory/OffHeapAllocator.java:16` — wrong synchronization claim.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:126` — real flags/commands.

## Acceptance Criteria

- [ ] SPEC §5 lists the real command, flags, and response set with no placeholder.
- [ ] The acceptance matrix references existing test methods.
- [ ] The allocator Javadoc describes the actual synchronization guarantee.
- [ ] Full suite passes.

## Fix

SPEC §5 now matches the CLI: the placeholder command is gone, `STATUS` and `QUIT` are documented, and `--failure-timeout-ms` / `--call-timeout-ms` are listed. SPEC §6 reflects the real repository root (`OpenMeshVM/`, including `.github/` and `issues/`). The acceptance matrix points at the existing `FailoverTest.actorWithoutReplicaIsGoneAfterNodeDeath`, and the allocator Javadoc now states that allocator operations are synchronized while blocks are not.

Verification: `.\mvnw.cmd test` (59 tests, 0 failures).
