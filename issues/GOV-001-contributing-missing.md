---
id: GOV-001
title: "CONTRIBUTING.md is missing from the public repository"
loop: open-source-readiness
category: governance
severity: high
status: open
tier: 2
labels: [openmeshvm]
files: ["CONTRIBUTING.md (absent)", "umbrella/CHARTER.md:121", "umbrella/README.md:39"]
owner_action: true
created: 2026-12-01
---

## Description

The public repository has no CONTRIBUTING.md. There are no instructions for
building, testing, submitting a change, or what review to expect, and no statement
that contributions are not yet accepted. GitHub's community profile reports
`"contributing": null` and `"health_percentage": 25`.

## Why It Matters for Open Source

The first outside patch arrives into a process that does not exist. A contributor
cannot tell whether to open an issue, which command must pass, or whether the
maintainer will respond at all.

## Detection / Reproduction

1. `Test-Path CONTRIBUTING.md` returns `False` in both the project root and the umbrella root.
2. `GET https://api.github.com/repos/OpenMesh-Alliance/OpenMeshVM/community/profile` returns `"contributing": null`.

## Expected

Tier 2 requires a CONTRIBUTING.md covering dev environment, build/test/lint
commands, commit and PR conventions, review expectations, and where to ask
questions.

## Actual

The file is absent and its absence is not announced anywhere.

## Evidence

- `umbrella/CHARTER.md:121` - "License and contribution guide - before the first external contribution."
- `umbrella/README.md:39` - same deferral.
- Community profile: `"contributing": null, "health_percentage": 25`.

## Acceptance Criteria

- [ ] `CONTRIBUTING.md` covers prerequisites (JDK 21+), `.\mvnw.cmd test`, the module layout, commit style, PR expectations, and the support channel.
- [ ] The community profile reports a non-null `files.contributing`.
- [ ] The build and test suite pass.

## Owner Action Required

Name a real support channel and a real review expectation the single maintainer can
meet. Do not invent an email address or a chat that does not exist.

## Fix

<!-- Filled in the same commit as the fix. -->
