---
id: CI-001
title: "CI never gates a pull request and 14 of 44 runs on main failed"
loop: open-source-readiness
category: release
severity: medium
status: open
tier: 2
labels: [openmeshvm]
files: [".github/workflows/ci.yml:3-6", "README.md:3"]
owner_action: true
created: 2026-12-01
---

## Description

The workflow declares `pull_request`, but all 44 recorded runs were `push` events
and no pull request has ever been opened. Fourteen of those runs failed, so the
public default branch carries a 32% red rate while the README shows a CI badge.

## Why It Matters for Open Source

A contributor sees a badge and a test job but no evidence that a change is checked
before it lands. Regressions are found after merge, on the branch every clone
tracks. "Green" is also unverifiable for the JDK 25 leg, which has never run on
`main` (see CI-005).

## Detection / Reproduction

1. `GET https://api.github.com/repos/OpenMesh-Alliance/OpenMeshVM/actions/workflows/ci.yml/runs?per_page=100` returns `total_count: 44`, conclusions `{success: 30, failure: 14}`, events `{push: 44}`.
2. `GET https://api.github.com/repos/OpenMesh-Alliance/OpenMeshVM/pulls?state=all` returns `[]`.
3. `.github/workflows/ci.yml:3-6` declares `pull_request:`.

## Expected

Tier 2 requires that the test suite gates changes: a PR run that is a required
check, and a green default branch.

## Actual

Tests run only after the change is already on `main`, and the badge can be red.

## Evidence

- GitHub Actions API (2026-12-01): 44 runs, 30 success, 14 failure, all `push`, window 2026-11-30T20:50Z to 2026-12-01T04:46Z.
- GitHub pulls API: 0 pull requests ever.
- `.github/workflows/ci.yml:3-6` - `push` to `main` and `pull_request`.
- `README.md:3` - CI badge on the default branch.

## Acceptance Criteria

- [ ] The next change to `main` arrives through a `pull_request` run of `ci.yml`.
- [ ] The run is a required status check (related SEC-023).
- [ ] Three consecutive PRs pass without a red commit on `main`.
- [ ] The badge is green at the time of merge.

## Owner Action Required

Adopt the PR flow for the owner's own changes; it is a working-practice change, not
a code change. Related: DEBT-016 (fixed) covered the red-main cause, not the missing
PR gate.

## Fix

<!-- Filled in the same commit as the fix. -->
