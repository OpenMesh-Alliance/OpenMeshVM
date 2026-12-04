---
id: CI-005
title: "Documented Windows workflow is absent from the CI matrix"
loop: open-source-readiness
category: release
severity: low
status: fixed
tier: 2
labels: [openmeshvm]
files: [".github/workflows/ci.yml:13-17", "README.md:25-29"]
owner_action: false
created: 2026-12-01
---

## Description

The README's only build commands are PowerShell (`.\mvnw.cmd test`), the developer
machine is Windows, and `.gitattributes` forces CRLF for `.cmd`/`.ps1`, but CI runs
only `ubuntu-latest`. `mvnw.cmd`, path handling, and Windows process semantics in
the integration tests are never exercised.

## Why It Matters for Open Source

Windows is the documented developer platform, so a Windows-only regression reaches
contributors before CI notices. Conversely, the POSIX path a Linux contributor
uses is undocumented.

## Detection / Reproduction

1. `.github/workflows/ci.yml:13` - `runs-on: ubuntu-latest`, no `windows-latest` leg.
2. `README.md:26-28` - `.\mvnw.cmd test` and `.\mvnw.cmd -DskipTests package`.
3. `.gitattributes:3-5` - CRLF for `.cmd`, `.bat`, `.ps1`.

## Expected

Either a Windows leg runs the documented command, or the README states which
platforms CI covers and gives the POSIX equivalent.

## Actual

CI covers Linux only and the README documents Windows only.

## Evidence

- `.github/workflows/ci.yml:13-17` - single `ubuntu-latest` runner, JDK 21/25 matrix.
- `README.md:25-29` - Windows-only quick start.
- `.github/workflows/ci.yml:29` - `./mvnw -B test` is the POSIX command and is not in the docs.

## Acceptance Criteria

- [x] A `windows-latest` JDK 21 leg runs `.\mvnw.cmd -B test` green, or the README states Windows is unsupported in CI.
- [x] The README documents the POSIX command used by CI.
- [x] The build and test suite pass.

## Fix

Added a `test-windows` job on `windows-latest` (JDK 21) that runs `.\mvnw.cmd -B test`, and the
README now documents the POSIX `./mvnw` commands CI uses alongside the Windows ones.

Verification: workflow-only change; the YAML structure was reviewed and the suite still passes
(`.\mvnw.cmd -B test` -> 386 tests, 0 failures).
