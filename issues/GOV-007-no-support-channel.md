---
id: GOV-007
title: "No support channel for a public repository"
loop: open-source-readiness
category: governance
severity: medium
status: open
tier: 2
labels: [openmeshvm]
files: ["SUPPORT.md (absent)", "README.md:145-162"]
owner_action: true
created: 2026-12-01
---

## Description

There is no SUPPORT.md and no Support section in the README. GitHub Discussions is
disabled, the org has no public email, and the tracker has zero issues. A user who
hits a documented v0 limitation has no route to ask.

## Why It Matters for Open Source

Adopters judge a project by whether anyone answers. With no channel and no stated
response expectation, the first question becomes either silence or an unannounced
interrupt for the maintainer.

## Detection / Reproduction

1. `Test-Path SUPPORT.md` returns `False`.
2. `Select-String -Path README.md -Pattern '^## '` shows no Support section.
3. `GET https://api.github.com/repos/OpenMesh-Alliance/OpenMeshVM` returns `"has_discussions": false`.

## Expected

A SUPPORT.md or README section names one real channel, states an honest response
expectation, and says what is out of scope.

## Actual

No channel is documented and no contact data exists.

## Evidence

- `README.md` headings: Design pillars, Quick start, Two-node demo, Embedding, How it works, Known v0 limitations, Next steps - no Support.
- API: `"has_discussions": false, "has_issues": true, "open_issues_count": 0`.
- Org API: `"email": null`.

## Acceptance Criteria

- [ ] `SUPPORT.md` or a README "Support" section names a real channel (GitHub Issues with an expectation, or Discussions enabled).
- [ ] The section states what is out of scope, for example production incidents on a v0 demo.
- [ ] The build and test suite pass.

## Owner Action Required

Choose the channel and the response expectation. Only promise what one maintainer
can meet.

## Fix

<!-- Filled in the same commit as the fix. -->
