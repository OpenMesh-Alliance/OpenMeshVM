---
id: SEC-022
title: "No SECURITY.md or private vulnerability reporting channel"
loop: open-source-readiness
category: security
severity: high
status: open
tier: 1
labels: [openmeshvm, umbrella]
files: ["SECURITY.md (absent)", "README.md:1-162", "umbrella/CHARTER.md:124"]
owner_action: true
created: 2026-12-01
---

## Description

The repository is public and has a hand-rolled wire codec and off-heap memory
handling, but no SECURITY.md, no private reporting route, and no security section
in the README. GitHub private vulnerability reporting is not documented as enabled.
The charter defers a disclosure process "before the first external deployment",
which the public repository already is.

## Why It Matters for Open Source

A researcher who finds a remote-frame or memory-safety bug has no non-public route
and will either stay silent or open a public issue that discloses the flaw before a
fix exists. This is the one Tier 1 policy that must exist before publishing.

## Detection / Reproduction

1. `Test-Path SECURITY.md`, `Test-Path .github/SECURITY.md` return `False`.
2. `Select-String -Path README.md -Pattern 'secur|vulnerab'` returns nothing.
3. `GET .../community/profile` reports no security policy file.

## Expected

A SECURITY.md naming GitHub Security Advisories as the private channel, supported
versions, in-scope and out-of-scope areas (no authentication or TLS in v0), response
expectations one maintainer can meet, and safe harbor.

## Actual

No policy exists and the deferral trigger has already fired.

## Evidence

- `umbrella/CHARTER.md:124` - "Security disclosure process - before the first external deployment."
- Repository: no `SECURITY.md` in root or `.github/`; never added in history.
- `README.md` headings (13, 21, 33, 81, 123, 145, 156) - no Security section.

## Acceptance Criteria

- [ ] `SECURITY.md` names GitHub Security Advisories, never a public issue, and lists supported versions and scope.
- [ ] The README links it under `## Security`.
- [ ] GitHub Settings -> Code security -> Advisories shows private vulnerability reporting enabled.
- [ ] The build and test suite pass.

## Owner Action Required

Confirm the private reporting channel and which response targets are realistic.
Do not invent an address or promise a SLA the maintainer cannot meet.

## Fix

<!-- Filled in the same commit as the fix. -->
