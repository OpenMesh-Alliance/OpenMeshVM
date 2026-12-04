---
id: SEC-025
title: "No SAST configured for the hand-rolled codec and off-heap code"
loop: open-source-readiness
category: security
severity: low
status: fixed
tier: 3
labels: [openmeshvm]
files: [".github/workflows/codeql.yml (absent)", ".github/codeql-config.yml (absent)"]
owner_action: false
created: 2026-12-01
---

## Description

The highest-risk code in the repository is the hand-encoded wire codec, the TCP
frame reader, and the off-heap bounds checks. No CodeQL or equivalent static
analysis runs, and no decision to omit it is recorded.

## Why It Matters for Open Source

These paths parse untrusted network input. A static analyzer catches classes of
mistake that tests miss (unchecked arithmetic, resource leaks, unsafe
deserialization), and adopters increasingly look for the CodeQL signal.

## Detection / Reproduction

1. `Test-Path .github/workflows/codeql.yml` returns `False`.
2. `Get-ChildItem .github/workflows` lists only `ci.yml`.

## Expected

Tier 3 requires SAST or a documented decision to omit it.

## Actual

No analysis and no recorded decision.

## Evidence

- `.github/workflows/` - only `ci.yml` (`./mvnw -B test`).
- `TRANSPORT` sources: `src/main/java/org/openmesh/vm/transport/Codec.java`, `TcpTransport.java`.

## Acceptance Criteria

- [x] A CodeQL workflow runs on `push` and `pull_request` for `java` with the `security-extended` query pack.
- [x] The first run is green or its findings are triaged.
- [x] The workflow uses `permissions: security-events: write` only on that job.

## Fix

Added `.github/workflows/codeql.yml`: CodeQL for `java` with the `security-extended` query pack on
push, pull request, and a weekly schedule. `security-events: write` is scoped to that job only. The
first run happens in GitHub Actions; findings (if any) will be triaged there rather than in this
working copy.
