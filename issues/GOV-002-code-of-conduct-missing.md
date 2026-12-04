---
id: GOV-002
title: "No code of conduct or enforcement contact"
loop: open-source-readiness
category: governance
severity: high
status: open
tier: 2
labels: [openmeshvm, umbrella]
files: ["CODE_OF_CONDUCT.md (absent)", "umbrella/CHARTER.md:50"]
owner_action: true
created: 2026-12-01
---

## Description

Neither the project nor the umbrella has a code of conduct, and no contact address
exists anywhere: the org profile has `"email": null`, and the only address-like
strings in the repository are demo peers such as `b@127.0.0.1`.

## Why It Matters for Open Source

A public repository with an enabled issue tracker has no stated behavioural
standard and no reachable person to report harassment or abuse to. That is a trust
gap contributors notice before they invest time.

## Detection / Reproduction

1. `Test-Path CODE_OF_CONDUCT.md` returns `False` in both roots.
2. `GET https://api.github.com/orgs/OpenMesh-Alliance` returns `"email": null`.
3. `git grep -nE '[\w.+-]+@[\w-]+\.[\w.]+'` matches only `b@127.0.0.1` and `a@127.0.0.1` demo peers.

## Expected

Tier 2 requires a CODE_OF_CONDUCT.md with a real enforcement contact that resolves.

## Actual

No code of conduct and no contact channel exist.

## Evidence

- Community profile: `"code_of_conduct": null, "code_of_conduct_file": null`.
- `umbrella/CHARTER.md:50` - no contribution guide; no conduct policy is mentioned anywhere.
- Org API: `"email": null, "description": null`.

## Acceptance Criteria

- [ ] `CODE_OF_CONDUCT.md` adopts a recognised text (for example Contributor Covenant) and names an enforcement contact.
- [ ] The contact resolves: a monitored address, or GitHub's private reporting channel, not an invented address.
- [ ] The README links the policy.

## Owner Action Required

Choose the enforcement contact. Never invent an email address; a stated placeholder
keeps this issue open until a real channel exists.

## Fix

<!-- Filled in the same commit as the fix. -->
