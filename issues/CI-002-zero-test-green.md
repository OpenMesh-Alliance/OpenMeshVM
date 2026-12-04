---
id: CI-002
title: "A green CI run cannot prove that any test executed"
loop: open-source-readiness
category: release
severity: medium
status: fixed
tier: 2
labels: [openmeshvm]
files: ["pom.xml:43-52", ".github/workflows/ci.yml:28-29"]
owner_action: false
created: 2026-12-01
---

## Description

Surefire includes `**/*Test.java` and `**/*IT.java` but sets no
`<failIfNoTests>`, whose default is `false`. CI runs a bare `./mvnw -B test`, and
Surefire reports are uploaded only on failure. Renaming or moving test classes can
therefore reduce the suite to zero tests while the workflow still reports success,
and no run records how many tests ran.

## Why It Matters for Open Source

The badge is the only quality signal adopters see. A gate that passes with zero
tests is worse than no gate, because it looks like one.

## Detection / Reproduction

1. `Select-String -Path pom.xml -Pattern 'failIfNoTests'` returns nothing.
2. `.github/workflows/ci.yml:28-29` - `run: ./mvnw -B test`, no count assertion.
3. `.github/workflows/ci.yml:74-80` - reports uploaded only `if: failure()`.

## Expected

A green run fails when no test matches, and records or asserts the executed count.

## Actual

Both safeguards are absent.

## Evidence

- `pom.xml:47-50` - `<includes>` for `*Test.java` and `*IT.java`, no `failIfNoTests`.
- `.github/workflows/ci.yml:28-29` and `:74-80`.
- Current suite: 136 test classes; the local reports show 273 tests.

## Acceptance Criteria

- [x] `<failIfNoTests>true</failIfNoTests>` is set, and a run with no matching test fails.
- [x] A green run asserts a non-zero executed count (for example by grepping `Tests run:` from the Surefire summary).
- [x] The build and test suite pass.

## Fix

Surefire sets `<failIfNoTests>true</failIfNoTests>`, and CI parses `target/surefire-reports/*.txt`
after the run and fails unless the summed `Tests run:` count is greater than zero.

Verification: `.\mvnw.cmd -B test` -> 386 tests, 0 failures; the CI count command prints
`executed tests: 386`.
