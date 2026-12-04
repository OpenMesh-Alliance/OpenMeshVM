---
id: DOC-001
title: "Quick start fails on a fresh clone of the public repository"
loop: open-source-readiness
category: docs
severity: high
status: fixed
tier: 1
labels: [openmeshvm, umbrella]
files: ["README.md:26", "umbrella/README.md:31"]
owner_action: false
created: 2026-12-01
---

## Description

The first command in the public README is `cd OpenMesh-Alliance\OpenMeshVM`, which
only exists inside the author's umbrella directory. A clone of
`https://github.com/OpenMesh-Alliance/OpenMeshVM` creates a directory named
`OpenMeshVM`, and the README contains no `git clone` step at all. The umbrella
README's `cd OpenMeshVM` has the same problem on a clone, because the umbrella is
not a published repository.

## Why It Matters for Open Source

The first copy-pasteable command errors out. That is the cheapest way to lose a
new user, and it contradicts the Tier 1 requirement that install instructions work
on a clean clone.

## Detection / Reproduction

1. `git clone https://github.com/OpenMesh-Alliance/OpenMeshVM` into an empty directory.
2. Run `cd OpenMesh-Alliance\OpenMeshVM` from the README verbatim - the path does not exist.
3. `Select-String -Path README.md -Pattern 'clone'` returns nothing.

## Expected

The quick start starts with the clone command and then uses paths that exist in the
cloned tree.

## Actual

Both READMEs assume the local umbrella layout.

## Evidence

- `README.md:26` - "cd OpenMesh-Alliance\OpenMeshVM" (also on `origin/main`).
- `umbrella/README.md:31` - "cd OpenMeshVM".
- `README.md:3` - badge and project URL point at the standalone repository.

## Acceptance Criteria

- [x] `git clone https://github.com/OpenMesh-Alliance/OpenMeshVM && cd OpenMeshVM` appears before the build commands.
- [x] Running the quick-start block verbatim from a clean clone succeeds.
- [x] The umbrella README either links to the repository instead of a local path, or is only used after a clone of the umbrella.

## Fix

Both READMEs now start the quick start with
`git clone https://github.com/OpenMesh-Alliance/OpenMeshVM.git` and then `cd OpenMeshVM`, so the
block works from an empty directory instead of assuming the author's umbrella layout. The umbrella
README no longer implies that its sibling directory exists in a clone.

Verification: `.\mvnw.cmd -B test` -> 376 tests, 0 failures (docs-only change).
