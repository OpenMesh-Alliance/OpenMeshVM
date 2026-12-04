---
id: GOV-003
title: "No written decision model for merges, releases, or maintainer lifecycle"
loop: open-source-readiness
category: governance
severity: high
status: open
tier: 2
labels: [openmeshvm, umbrella]
files: ["umbrella/CHARTER.md:37-54", "umbrella/CHARTER.md:122"]
owner_action: true
created: 2026-12-01
---

## Description

The charter states that one person maintains the project and that there is no
committee, voting body, or elected maintainer set, but it does not say who may
merge, who cuts a release, how a second maintainer is added, or how one is
removed. No GOVERNANCE.md exists.

## Why It Matters for Open Source

A contributor cannot tell what authority exists or how to earn it, and a release
has no stated approver. At Tier 2 the minimum is a short, honest model, not a
foundation charter.

## Detection / Reproduction

1. `Test-Path GOVERNANCE.md` returns `False` in both roots.
2. `Select-String -Path CHARTER.md -Pattern 'merge|release authority|maintainer'` shows only deferrals.

## Expected

A GOVERNANCE.md or an expanded CHARTER section states review/merge authority,
release authority, and a concrete maintainer nomination and removal path.

## Actual

Authority is described only negatively ("no committee, no voting body") and the
rest is deferred.

## Evidence

- `umbrella/CHARTER.md:39-41` - "maintained by its founding author. There is no committee, no voting body, and no elected maintainer set yet."
- `umbrella/CHARTER.md:49` - "No formal governance, voting, or amendment process."
- `umbrella/CHARTER.md:122` - governance deferred "when there is more than one maintainer".

## Acceptance Criteria

- [ ] A tracked document states who merges, who releases, and how maintainers are added and removed.
- [ ] The OpenMeshVM README links it.
- [ ] The stated process is staffable by the visible maintainers.

## Owner Action Required

Decide the model: single-maintainer with documented succession, or a small
reviewer set. This is the owner's call, not an agent's.

## Fix

<!-- Filled in the same commit as the fix. -->
