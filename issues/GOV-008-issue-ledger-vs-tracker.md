---
id: GOV-008
title: "In-tree issue ledger is the only tracker while GitHub Issues is empty"
loop: open-source-readiness
category: governance
severity: medium
status: open
tier: 2
labels: [openmeshvm]
files: ["issues/ (161 files)", "README.md:1-162", "umbrella/AGENTS.md:63"]
owner_action: true
created: 2026-12-01
---

## Description

All 161 findings live as committed markdown files under `issues/`, all marked
`status: fixed`, with no index. GitHub Issues is enabled and empty, has no
templates, and the README never mentions `issues/`. The convention is documented
only in the umbrella's untracked `AGENTS.md`.

## Why It Matters for Open Source

A visitor cannot tell whether to file on GitHub or in the tree, so the public
tracker silently accepts nothing. An internal ledger published as source also
looks like a set of closed tickets with no way to search or link to them.

## Detection / Reproduction

1. `Get-ChildItem issues -File | Measure-Object` returns 161.
2. `Get-ChildItem issues -File | ForEach-Object { Select-String -Path $_ -Pattern '^status:' }` shows 161/161 `status: fixed`.
3. `GET https://api.github.com/repos/OpenMesh-Alliance/OpenMeshVM/issues?state=all` returns `[]`.
4. `Select-String -Path README.md -Pattern 'issues/'` returns nothing.

## Expected

Either the ledger is published as GitHub issues, or a tracked `issues/README.md`
explains the convention and the README points to it, with one triage path.

## Actual

The tracker is empty, the ledger is undocumented, and no issue template exists.

## Evidence

- `issues/` - 161 files; 96 are on `origin/main`.
- API: `"has_issues": true, "open_issues_count": 0`; no triage label beyond GitHub defaults.
- `umbrella/AGENTS.md:63` - the convention lives outside the project repository.
- `README.md` - no reference to `issues/`.

## Acceptance Criteria

- [ ] Either `.github/ISSUE_TEMPLATE/` plus a README pointer exists, or GitHub Issues is disabled and a tracked `issues/README.md` explains the ledger and how to submit a finding.
- [ ] A triage path is written down (who triages, which label marks new items).
- [ ] The build and test suite pass.

## Owner Action Required

Choose the tracker: GitHub Issues for external reports, the file ledger for
internal process, or both with a mapping. Related: GOV-006, HYG-003.

## Fix

<!-- Filled in the same commit as the fix. -->
