---
id: DOC-006
title: "README does not say who the project is for"
loop: open-source-readiness
category: docs
severity: low
status: fixed
tier: 1
labels: [openmeshvm, umbrella]
files: ["README.md:1-12", "umbrella/README.md:1-12"]
owner_action: false
created: 2026-12-01
---

## Description

Both READMEs describe what the project is and its status, but neither states the
audience. The only audience sentence lives in the intent document ("Third parties
building distributed systems"), which neither README links for that purpose.

## Why It Matters for Open Source

A visitor cannot judge whether this is a research artifact, an internal tool, or
infrastructure worth adopting. The Tier 1 README minimum asks for "who it is for".

## Detection / Reproduction

1. `Get-Content README.md -TotalCount 12` - description and status only.
2. `Select-String -Path docs/intent/openmesh-vm.md -Pattern 'Third parties'` - the audience claim exists only there.

## Expected

An explicit audience line in the first screen of each README, matching the intent
document.

## Actual

The audience must be inferred.

## Evidence

- `README.md:5-7` - what it is and status, no audience.
- `umbrella/README.md:3` - what the umbrella is, no audience.
- `docs/intent/openmesh-vm.md:8` - "Third parties building distributed systems" (not linked as the audience statement).

## Acceptance Criteria

- [x] Both READMEs state the intended user in one sentence within the first screen.
- [x] The sentence is consistent with the intent document.
- [x] The build and test suite pass.

## Fix

Both READMEs now state the audience in the first screen ("third parties building distributed systems
who need a JVM actor runtime that moves and survives node loss"), consistent with
`docs/intent/openmesh-vm.md`. The umbrella README is not a Git repository (HYG-001); its edit is
local-only and cannot be committed from this project.
