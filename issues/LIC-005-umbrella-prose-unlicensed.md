---
id: LIC-005
title: "Umbrella root documents carry no license"
loop: open-source-readiness
category: legal
severity: medium
status: open
tier: 1
labels: [umbrella]
files: ["umbrella/LICENSE (absent)", "umbrella/README.md:39", "umbrella/CHARTER.md:50"]
owner_action: true
created: 2026-12-01
---

## Description

The umbrella root is not a git repository and holds `README.md`, `CHARTER.md`,
`AGENTS.md`, and two empty doc directories with no license. If the umbrella is
published, its charter and prose have no terms even after OpenMeshVM receives a
code license.

## Why It Matters for Open Source

The charter is the document that defines the alliance. Without terms, nobody may
reuse or quote it, and the umbrella's publication would repeat the OpenMeshVM
license gap at a second layer.

## Detection / Reproduction

1. `Get-ChildItem C:\Users\maxbo\OpenMesh-Alliance -File | Where-Object Name -match '^(LICEN[CS]E|COPYING|NOTICE)'` returns nothing.
2. `Test-Path C:\Users\maxbo\OpenMesh-Alliance\.git` returns `False`.
3. `Get-ChildItem -Recurse -File C:\Users\maxbo\OpenMesh-Alliance\docs` returns 0 files.

## Expected

A published umbrella has a root `LICENSE` that covers its prose, explicitly scoped
if it differs from the code license, and the README names it.

## Actual

No license exists at the umbrella root.

## Evidence

- `umbrella/README.md:39` - license deferred "before the first external contribution".
- `umbrella/CHARTER.md:50` - "No license and no contribution guide."
- Umbrella root file listing: `.gitattributes`, `.gitignore`, `AGENTS.md`, `CHARTER.md`, `README.md`, `docs/`, `OpenMeshVM/` - no license file.

## Acceptance Criteria

- [ ] A root `LICENSE` scoped to the umbrella's documents exists (it may reuse the OpenMeshVM license with a scope note).
- [ ] `umbrella/README.md` links it from a License section.
- [ ] A fresh clone or archive of the published umbrella contains the license file.

## Owner Action Required

Decide whether the umbrella documents use the same license as OpenMeshVM or a
documentation-oriented license, and record the scope explicitly.

## Fix

<!-- Filled in the same commit as the fix. -->
