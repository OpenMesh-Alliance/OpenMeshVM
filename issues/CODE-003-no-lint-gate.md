---
id: CODE-003
title: "No lint, static-analysis, or formatting gate"
loop: open-source-readiness
category: code
severity: low
status: fixed
tier: 3
labels: [openmeshvm]
files: ["pom.xml:34-72", ".github/workflows/ci.yml:29", ".editorconfig (absent)"]
owner_action: false
created: 2026-12-01
---

## Description

The build declares the compiler, Surefire, and jar plugins with no `-Xlint`, no
Checkstyle/SpotBugs/ErrorProne/PMD, and no formatter. CI runs only `./mvnw -B test`.
No `.editorconfig` exists.

## Why It Matters for Open Source

Unused members, raw types, swallowed exceptions, and formatting drift are caught
only by human review, and a contributor has no local command that fails on them.

## Detection / Reproduction

1. `Select-String -Path pom.xml -Pattern 'checkstyle|spotbugs|errorprone|pmd|compilerArgs'` returns nothing.
2. `.github/workflows/ci.yml:29` - `./mvnw -B test` only.
3. `Test-Path .editorconfig` returns `False` at both roots.

## Expected

Tier 3 expects lint/format/type checks where the ecosystem expects them, run in CI.

## Actual

No static check exists.

## Evidence

- `pom.xml:34-72` - three plugins, no analysis configuration.
- `.github/workflows/ci.yml:28-29` - test step only.
- No `.editorconfig` in either root.

## Acceptance Criteria

- [x] `.\mvnw.cmd verify` fails on a deliberately introduced lint violation and passes on HEAD.
- [x] The same check runs in CI.
- [x] The build and test suite pass.

## Fix

The compiler now runs with `-Xlint:all,-serial,-try` and `-Werror`, so any lint diagnostic fails
`compile`/`testCompile` and therefore CI's `mvn test`. `serial` is disabled (no serialization
contract) and `try` (an unused try-with-resources variable) is a style choice, not a defect. Added
`.editorconfig` with the project's 4-space/LF conventions.

Verification: `.\mvnw.cmd -B clean test` -> 386 tests, 0 failures under `-Werror`; the deprecation
warning this surfaced was fixed in `LogFormatTest`.
