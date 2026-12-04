---
id: GOV-004
title: "Deferral triggers in CHARTER and README are unfalsifiable and already passed"
loop: open-source-readiness
category: governance
severity: high
status: open
tier: 2
labels: [openmeshvm, umbrella]
files: ["umbrella/CHARTER.md:53-54", "umbrella/CHARTER.md:117-125", "umbrella/README.md:39"]
owner_action: true
created: 2026-12-01
---

## Description

Four policies are deferred to triggers nobody can observe: license and
contribution guide "before the first external contribution", governance "when there
is more than one maintainer", release policy "before the first tagged release
intended for users", and a security process "before the first external
deployment". The repository is public, forkable, and accepts pull requests today,
so at least two triggers have effectively fired without the policy existing.

## Why It Matters for Open Source

An unfalsifiable trigger lets every deferred policy stay deferred forever while the
project is already usable and forkable. Readers also mistake public availability
for a grant of rights or an invitation to contribute.

## Detection / Reproduction

1. Read `umbrella/CHARTER.md:117-125` and `umbrella/README.md:39`.
2. Compare with hosting state: `GET https://api.github.com/repos/OpenMesh-Alliance/OpenMeshVM` returns `"private": false, "has_pull_requests": true, "allow_forking": true`.

## Expected

Each deferred item names a dated milestone or an explicit "not accepting X until
<observable state>" banner, and the text matches the hosting settings.

## Actual

The triggers are prose conditions that no event can clearly satisfy, and the repo
is already public.

## Evidence

- `umbrella/CHARTER.md:53-54` - "They will be written before the first external contribution".
- `umbrella/CHARTER.md:121-125` - license/contribution, governance, versioning, security, graduation deferrals.
- `umbrella/README.md:39` - repeats the deferral.
- API: repository public since 2026-11-30, `has_pull_requests: true`.

## Acceptance Criteria

- [ ] Every deferral names a milestone that can be checked (date, tag, or settings state), or states plainly that the policy is absent and what that means for readers.
- [ ] The charter no longer claims a gate that the hosting state contradicts.
- [ ] The same page states whether external issues and PRs will be answered.

## Owner Action Required

Replace the triggers with real milestones, or make the repository private until
the policies land. Choosing between those two is the owner's decision.

## Fix

<!-- Filled in the same commit as the fix. -->
