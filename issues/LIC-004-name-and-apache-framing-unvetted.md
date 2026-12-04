---
id: LIC-004
title: "Project name and Apache Foundation framing are unvetted"
loop: open-source-readiness
category: legal
severity: medium
status: open
tier: 4
labels: [umbrella]
files: ["umbrella/README.md:3", "pom.xml:7", "umbrella/CHARTER.md:1-8"]
owner_action: true
irreversible: true
created: 2026-12-01
---

## Description

The umbrella describes itself as "in the spirit of the Apache Foundation" and uses
the name "OpenMesh" plus the Maven groupId `org.openmesh`, which implies control of
the `openmesh.org` reverse-DNS namespace. No trademark, name-use, or
non-affiliation statement exists. "OpenMesh" is already used by an established
networking brand and by an unrelated Python mesh library.

## Why It Matters for Open Source

A name already in use elsewhere, combined with a foundation comparison, can read as
affiliation or endorsement. Correcting a name after adoption is expensive for
users and for the project, so the decision belongs before wider publication.

## Detection / Reproduction

1. `Select-String -Path README.md -Pattern 'Apache Foundation'` matches line 3.
2. `git ls-files | Select-String -i 'TRADEMARK'` returns nothing.
3. Search for the existing "OpenMesh" products is an owner/legal check, not a code check.

## Expected

Tier 4 (the umbrella ambition the project claims) includes a name-use statement
separate from the copyright license, and any foundation reference is clearly
non-affiliating.

## Actual

No decision is recorded, and the README makes the foundation comparison without a
disclaimer.

## Evidence

- `umbrella/README.md:3` - "in the spirit of the Apache Foundation, but starting from one foundational piece of infrastructure."
- `pom.xml:7` - `<groupId>org.openmesh</groupId>`.
- `umbrella/CHARTER.md:1-8` - status line names no legal entity and no trademark position.

## Acceptance Criteria

- [ ] The owner records a name-clearance decision (keep with a disclaimer, or rename).
- [ ] If the Apache comparison stays, README states there is no affiliation with the Apache Software Foundation.
- [ ] Any resulting name-use note is linked from the README.

## Owner Action Required

Trademark and name scope are legal decisions. This issue only records the gap; it
does not rename the project, the artifact, or the Maven groupId.

## Fix

<!-- Filled in the same commit as the fix. -->
