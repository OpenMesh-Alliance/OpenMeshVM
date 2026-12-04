---
id: LIC-002
title: "No inbound contribution license decision (DCO, CLA, or inbound = outbound)"
loop: open-source-readiness
category: legal
severity: high
status: open
tier: 2
labels: [openmeshvm, umbrella]
files: ["CONTRIBUTING.md (absent)", "umbrella/CHARTER.md:50", "umbrella/CHARTER.md:121"]
owner_action: true
created: 2026-12-01
---

## Description

Nothing states the terms under which an external patch is accepted. There is no
CONTRIBUTING.md, no DCO sign-off requirement, no CLA, and no "inbound = outbound"
sentence. The repository accepts pull requests from anyone while granting no
recorded rights to the project.

## Why It Matters for Open Source

Without a stated inbound rule the project cannot safely merge the first outside
patch: the owner holds no grant to redistribute the contributed code, and the
contributor has no stated terms. Retrofitting consent later means tracking down
each contributor.

## Detection / Reproduction

1. `Test-Path CONTRIBUTING.md` returns `False`.
2. `git -C OpenMeshVM log --format='%b' | Select-String 'Signed-off-by'` returns nothing (178 commits).
3. `GET https://api.github.com/repos/OpenMesh-Alliance/OpenMeshVM` reports `"web_commit_signoff_required": false, "pull_request_creation_policy": "all"`.

## Expected

Tier 2 requires an explicit decision: DCO, CLA, or "contributions are accepted
under the project license (inbound = outbound)", documented where contributors
will see it and enforced by the chosen mechanism.

## Actual

The decision is not documented. `CHARTER.md:50` says there is no contribution
guide, and `CHARTER.md:121` defers one "before the first external contribution".

## Evidence

- `umbrella/CHARTER.md:50` - "- No license and no contribution guide."
- `umbrella/CHARTER.md:121` - "License and contribution guide - before the first external contribution."
- `git ls-files | Select-String -i 'CONTRIBUTING'` - no output.
- API: `"web_commit_signoff_required": false`; no `Signed-off-by` trailer in any commit.

## Acceptance Criteria

- [ ] `CONTRIBUTING.md` (or a charter section) states DCO, CLA, or inbound = outbound under the SPDX identifier chosen in LIC-001.
- [ ] The chosen mechanism is enforced before the next external PR: DCO check, sign-off requirement, or a PR-template line.
- [ ] The build and test suite pass.

## Owner Action Required

Choose the mechanism. DCO is the lightweight default for most projects; a CLA is
a legal instrument and must not be added without a legal decision. Do not copy a
CLA from another project.

## Fix

<!-- Filled in the same commit as the fix. -->
