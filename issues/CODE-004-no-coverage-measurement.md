---
id: CODE-004
title: "No coverage measurement backs the test suite"
loop: open-source-readiness
category: code
severity: low
status: fixed
tier: 3
labels: [openmeshvm]
files: ["pom.xml:34-72", ".github/workflows/ci.yml:28-29"]
owner_action: false
created: 2026-12-01
---

## Description

The suite has 136 test classes against 45 main classes, but no JaCoCo or other
coverage tool is configured and CI publishes no coverage report.

## Why It Matters for Open Source

Nobody can see which failure paths and error branches are untested, especially in
the new store classes and the codec's malformed-input branches. Test additions are
driven by review findings rather than evidence, and adopters cannot judge the suite
beyond its size.

## Detection / Reproduction

1. `git grep -in 'jacoco'` returns nothing.
2. `Select-String -Path pom.xml,.github/workflows/ci.yml -Pattern 'coverage'` returns nothing.
3. `git ls-files "src/test/**" | Measure-Object -Line` counts 141 files.

## Expected

Tier 3 expects a coverage report, published by CI, with a threshold or a documented
decision not to enforce one.

## Actual

No measurement exists.

## Evidence

- `pom.xml:34-72` - compiler, Surefire, jar plugins only.
- `.github/workflows/ci.yml:28-29` - test step without a coverage goal.

## Acceptance Criteria

- [x] `.\mvnw.cmd test` produces a coverage report and CI publishes it.
- [x] Either a threshold is enforced or the README states that coverage is reported but not gated.
- [x] The build and test suite pass.

## Fix

JaCoCo 0.8.12 runs `prepare-agent` and `report` during `test`, so `.\mvnw.cmd test` writes
`target/site/jacoco/`. CI uploads that directory as `coverage-jdk<version>` and the README states
coverage is reported but not gated by a threshold.

Verification: `.\mvnw.cmd -B test` -> 386 tests, 0 failures; `target/site/jacoco/index.html` exists.
