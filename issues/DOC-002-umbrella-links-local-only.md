---
id: DOC-002
title: "Umbrella README documentation links only resolve on the author's machine"
loop: open-source-readiness
category: docs
severity: medium
status: open
tier: 1
labels: [umbrella]
files: ["umbrella/README.md:21-26", "umbrella/CHARTER.md:79-84"]
owner_action: true
created: 2026-12-01
---

## Description

The umbrella README and charter link to `OpenMeshVM/docs/...` and
`OpenMeshVM/tasks/...` with relative paths. The umbrella is not a git repository,
so those files exist only as local files outside any published tree. Once the
umbrella is published without a submodule, every documentation link 404s.

## Why It Matters for Open Source

The umbrella's entire Documentation section and its project links become dead on
publication, which is exactly the moment new readers arrive.

## Detection / Reproduction

1. `Test-Path C:\Users\maxbo\OpenMesh-Alliance\.git` returns `False`.
2. `Get-Content README.md` lines 21-26 contain four relative `OpenMeshVM/...` links.
3. No `.gitmodules` exists at the umbrella root.

## Expected

A fresh clone of the published umbrella resolves every link, through a submodule
or absolute `github.com/OpenMesh-Alliance/OpenMeshVM/...` URLs.

## Actual

The links depend on a local directory that is not part of any repository.

## Evidence

- `umbrella/README.md:24-26` - links to intent, spec, plan, and todo under `OpenMeshVM/`.
- `umbrella/CHARTER.md:79-84` - the same four documents.
- Umbrella root: no `.git`, no `.gitmodules`.

## Acceptance Criteria

- [ ] Every documentation link in the published umbrella resolves, checked after a fresh clone or archive.
- [ ] The chosen mechanism (submodule, absolute URL, or copied index) is stated in the README.

## Owner Action Required

Decide whether the umbrella becomes its own repository with OpenMeshVM as a
submodule, or links absolutely to the project repository. Related: HYG-001.

## Fix

<!-- Filled in the same commit as the fix. -->
