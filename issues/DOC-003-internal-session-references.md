---
id: DOC-003
title: "Public spec and intent cite an internal session and interview as their authority"
loop: open-source-readiness
category: docs
severity: medium
status: open
tier: 2
labels: [openmeshvm]
files: ["docs/specs/SPEC-openmesh-vm.md:3", "docs/intent/openmesh-vm.md:14", "tasks/plan.md:100"]
owner_action: false
created: 2026-12-01
---

## Description

The spec's status line says it was "approved by the active session objective", the
intent document has a section "Design Decisions Recorded During the Interview", and
the plan refers to "production-readiness rounds 1-4". An outside reader has no way
to know who approved the contract or what those internal events were.

## Why It Matters for Open Source

The spec is presented as the project's authoritative contract. Grounding its
approval in an unnamed session weakens that authority and makes the document look
like internal notes rather than a public commitment.

## Detection / Reproduction

1. `Select-String -Path docs/specs/SPEC-openmesh-vm.md -Pattern 'approved by'` matches line 3.
2. `Select-String -Path docs/intent/openmesh-vm.md -Pattern 'Interview'` matches line 14.
3. `Select-String -Path tasks/plan.md -Pattern 'rounds'` matches line 100.

## Expected

Public documents name a maintainer and a date for approval, and avoid references
that only make sense inside a private working session.

## Actual

Approval and provenance point at internal process names.

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:3` - "Status: approved by the active session objective (2026-11-30)."
- `docs/intent/openmesh-vm.md:14` - "## Design Decisions Recorded During the Interview".
- `tasks/plan.md:100` - "production-readiness rounds 1-4 fixed 66 findings".
- All three lines are on `origin/main`.

## Acceptance Criteria

- [ ] A search for `active session|the interview|rounds [0-9]` over tracked public docs returns nothing.
- [ ] Each status line names a maintainer and a date.
- [ ] The build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
