---
id: GOV-005
title: "No visible maintainer identity or review ownership"
loop: open-source-readiness
category: governance
severity: medium
status: open
tier: 2
labels: [openmeshvm]
files: ["CODEOWNERS (absent)", "MAINTAINERS.md (absent)", "umbrella/CHARTER.md:3"]
owner_action: true
created: 2026-12-01
---

## Description

No CODEOWNERS, MAINTAINERS.md, or named maintainer exists. The charter says
"maintained by the founding author" without naming a person, and the GitHub
organization's public member list is empty.

## Why It Matters for Open Source

Review ownership is invisible, so GitHub cannot request the right reviewer and an
outsider cannot tell who is accountable for a file or a decision.

## Detection / Reproduction

1. `Test-Path CODEOWNERS`, `Test-Path .github/CODEOWNERS`, `Test-Path MAINTAINERS.md` all return `False`.
2. `GET https://api.github.com/orgs/OpenMesh-Alliance/public_members` returns `[]`.

## Expected

A CODEOWNERS file or maintainer list names the current maintainer(s) and the areas
they own.

## Actual

Ownership must be inferred from a single git author identity.

## Evidence

- `umbrella/CHARTER.md:3` - "maintained by the founding author".
- Repository: no CODEOWNERS or MAINTAINERS file (`git ls-files`).
- Org API: `public_members: []`; contributors list contains only `LocalSoul`.

## Acceptance Criteria

- [ ] `CODEOWNERS` or `MAINTAINERS.md` names the maintainer(s) with paths or areas.
- [ ] The same identity is visible on the README or the org profile.
- [ ] The build and test suite pass.

## Owner Action Required

Confirm the public identity that should appear as maintainer and reviewer.

## Fix

<!-- Filled in the same commit as the fix. -->
