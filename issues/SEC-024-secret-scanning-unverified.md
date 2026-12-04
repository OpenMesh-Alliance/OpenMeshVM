---
id: SEC-024
title: "Secret scanning and push protection are disabled"
loop: open-source-readiness
category: security
severity: medium
status: open
tier: 3
labels: [openmeshvm]
files: [".github/workflows/ci.yml:1-80", ".github/secret_scanning.yml (absent)"]
owner_action: true
created: 2026-12-01
---

## Description

No secret scanning, push protection, or gitleaks/trufflehog job is configured.
The GitHub-side state is now verified with an authenticated `gh`: secret scanning
and push protection are both disabled. A full history scan with gitleaks and
trufflehog found no secrets today, but nothing prevents the next accidental
commit from reaching the public remote.

## Why It Matters for Open Source

A public repository is the worst place for a leaked credential: once pushed, it is
mirrored and cached. A scanning backstop is the difference between a blocked push
and an incident.

## Detection / Reproduction

1. `gh api repos/OpenMesh-Alliance/OpenMeshVM --jq .security_and_analysis` returns
   `secret_scanning`, `secret_scanning_push_protection`,
   `secret_scanning_non_provider_patterns`, and
   `secret_scanning_validity_checks` all `disabled`.
2. `.github/workflows/` contains only `ci.yml`, which runs `./mvnw -B test` and nothing else.
3. `gitleaks detect --source . --log-opts=--all` found no leaks in 177 commits;
   `trufflehog git https://github.com/OpenMesh-Alliance/OpenMeshVM --only-verified`
   reported 0 verified and 0 unverified secrets. There is no current exposure, but
   no prevention either.

## Expected

Tier 3 requires secret scanning and push protection, or a documented decision to
omit them.

## Actual

Secret scanning and push protection are disabled on the repository, and no scanner
runs in CI.

## Evidence

- `gh api repos/OpenMesh-Alliance/OpenMeshVM` (2026-12-01, owner account) -
  `"security_and_analysis": {"secret_scanning": {"status": "disabled"}, "secret_scanning_push_protection": {"status": "disabled"}, "secret_scanning_non_provider_patterns": {"status": "disabled"}, "secret_scanning_validity_checks": {"status": "disabled"}}`.
- `git ls-files .github` - only `.github/workflows/ci.yml`.
- No `.github/secret_scanning.yml`, no gitleaks/trufflehog workflow.
- Current tree and history are clean: gitleaks 8.30.1 (177 commits, no leaks) and trufflehog 3.100.1 (0 verified, 0 unverified).

## Acceptance Criteria

- [ ] `gh api repos/OpenMesh-Alliance/OpenMeshVM --jq .security_and_analysis` reports `secret_scanning` and `secret_scanning_push_protection` as `enabled`.
- [ ] A test commit containing a known-fake token is blocked or flagged.
- [ ] The state is recorded in this issue with the date checked.

## Owner Action Required

Enable secret scanning and push protection in Settings -> Code security, or record
a deliberate decision to omit them. No local scanner replaces push protection,
because it runs before the commit reaches the remote.

## Fix

<!-- Filled in the same commit as the fix. -->
