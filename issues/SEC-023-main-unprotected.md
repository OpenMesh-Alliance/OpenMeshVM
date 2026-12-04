---
id: SEC-023
title: "Default branch main is unprotected and requires no status checks"
loop: open-source-readiness
category: security
severity: medium
status: open
tier: 3
labels: [openmeshvm]
files: [".github/workflows/ci.yml:1-80", "SECURITY.md (absent)"]
owner_action: true
created: 2026-12-01
---

## Description

GitHub reports `"protected": false` and `"protection": {"enabled": false}` for
`main`. Force pushes, branch deletion, and direct pushes that skip CI are all
allowed on the public default branch.

## Why It Matters for Open Source

The CI badge is the project's only quality signal. Without a required check, a red
or skipped run can be merged or pushed, and history can be rewritten on the branch
every clone tracks.

## Detection / Reproduction

1. `GET https://api.github.com/repos/OpenMesh-Alliance/OpenMeshVM/branches/main` returns `"protected": false, "protection": {"enabled": false, "required_status_checks": {"enforcement_level": "off", "contexts": []}}`.
2. `gh api repos/OpenMesh-Alliance/OpenMeshVM/branches/main/protection` returns `404 Branch not protected`.
3. `gh api repos/OpenMesh-Alliance/OpenMeshVM/rulesets` returns `[]`.

## Expected

Tier 3 requires no force push, no deletion, and required status checks on the
default branch.

## Actual

No protection is enabled.

## Evidence

- API response (2026-12-01) quoted above, default branch `main` at `93f78ba`.
- `gh api repos/OpenMesh-Alliance/OpenMeshVM/branches/main/protection` (authenticated as the owner) - `404 Branch not protected`.
- `gh api repos/OpenMesh-Alliance/OpenMeshVM/rulesets` - `[]`.
- `gh api repos/OpenMesh-Alliance/OpenMeshVM/actions/permissions` - `{"enabled":true,"allowed_actions":"all","sha_pinning_required":false}`.
- `.github/workflows/ci.yml:28-29` defines the `test` job whose result is not required.

## Acceptance Criteria

- [ ] Settings -> Rules (or Branches) on `main`: block force pushes, block deletions, require the `test (21)` and `test (25)` checks.
- [ ] A direct push that fails CI cannot land on `main`.
- [ ] The setting state is recorded in the issue.

## Owner Action Required

Enabling branch protection changes hosting settings. Confirm the required check
names after the JDK 25 job actually runs at least once; related CI-001.

## Fix

<!-- Filled in the same commit as the fix. -->
