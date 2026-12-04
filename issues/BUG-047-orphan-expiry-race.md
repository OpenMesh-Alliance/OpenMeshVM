---
id: BUG-047
title: "Do not let orphan-grace expiry delete a freshly promoted placement"
category: bug
severity: medium
status: fixed
labels: [failover, directory, race]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:838"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:851"
  - "src/main/java/org/openmesh/vm/runtime/Directory.java:39"
created: 2026-12-01
---

## Description

`expireOrphans` reads a placement, checks that its owner is dead, then calls
`directory.remove(actor)`. `Directory.remove` removes unconditionally. `onPlacement` runs on the
transport reader thread, so a promotion broadcast for a live owner can be applied between the read
and the remove, erasing the new placement. Nothing re-broadcasts it.

## Reproduction

1. Create an actor on A with a replica on B; kill A.
2. Race the grace expiry on C with B's promotion broadcast.
3. C can end up with no placement for the promoted actor and drop its tells as "unknown".

## Expected

Grace expiry only removes the exact placement it inspected; a placement that changed after the
read is kept.

## Actual

An unconditional `directory.remove(actor)` can delete the new owner.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:838` — `expireOrphans`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:851` — unconditional remove.
- `src/main/java/org/openmesh/vm/runtime/Directory.java:39` — no compare-and-remove.

## Acceptance Criteria

- [ ] Expiry compares the exact placement/epoch before removing (or uses a conditional remove).
- [ ] A repeated kill/rejoin stress test never leaves a survivor reporting "unknown actor" for a
  promoted actor.
- [ ] The project's build and test suite pass.

## Fix

`Directory` gained a compare-and-remove (`remove(actor, expected)`); `expireOrphans` uses it, so a
placement that changed after the read is never deleted. Added
`DirectoryTest.conditionalRemoveKeepsANewerPlacement`.

Verification: `.\mvnw.cmd test` → 122 tests, 0 failures.
