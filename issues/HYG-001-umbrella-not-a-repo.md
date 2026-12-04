---
id: HYG-001
title: "Umbrella root is not a Git repository and cannot be cloned or reviewed"
loop: open-source-readiness
category: hygiene
severity: high
status: open
tier: 1
labels: [umbrella]
files: ["umbrella/.git (absent)", "umbrella/README.md:9", "umbrella/CHARTER.md:1-8"]
owner_action: true
created: 2026-12-01
---

## Description

`C:\Users\maxbo\OpenMesh-Alliance` is not a git repository. `README.md`,
`CHARTER.md`, `AGENTS.md`, `.gitignore`, `.gitattributes`, and the empty `docs/`
tree exist only on this machine. The only repository is the nested
`OpenMeshVM/`, and the GitHub organization contains exactly one repository.

## Why It Matters for Open Source

The alliance-level documents that define the project cannot be cloned, reviewed in
a diff, branched, or restored from a remote. The umbrella presents itself through a
README nobody can reach, and its `.gitignore`/`.gitattributes` are inert.

## Detection / Reproduction

1. `git -C C:\Users\maxbo\OpenMesh-Alliance rev-parse --show-toplevel` returns `fatal: not a git repository` (exit 128).
2. `Test-Path C:\Users\maxbo\OpenMesh-Alliance\.git` returns `False`.
3. `GET https://api.github.com/orgs/OpenMesh-Alliance/repos` returns only `OpenMeshVM`.

## Expected

The umbrella either is its own repository with a remote, or its content lives in a
published location (a profile repository or a submodule), and a clone follows the
documented layout.

## Actual

The umbrella is an untracked folder on one machine.

## Evidence

- Root listing: `.gitattributes`, `.gitignore`, `AGENTS.md`, `CHARTER.md`, `README.md`, `docs/`, `OpenMeshVM/`.
- `umbrella/README.md:9` - links `[OpenMeshVM](OpenMeshVM/)` as if browsable.
- `umbrella/docs/intent` and `docs/specs` exist but contain 0 files.
- Root `.gitignore` and `.gitattributes` are byte-identical copies of the project ones.

## Acceptance Criteria

- [ ] `git -C <root> rev-parse --show-toplevel` succeeds, or the umbrella content is published elsewhere and the README says where.
- [ ] `git clone <umbrella-remote>` yields `README.md` and `CHARTER.md` and a documented path to `OpenMeshVM/`.
- [ ] Empty `docs/intent` and `docs/specs` directories are removed or populated.

## Owner Action Required

Decide the umbrella's publication model: own repository, organization profile
repository, or submodule of OpenMeshVM. Initializing a repository is safe; pushing
or making it public is an owner decision.

## Fix

<!-- Filled in the same commit as the fix. -->
