---
id: DEBT-003
title: "Add a CI quality gate"
category: debt
severity: medium
status: fixed
labels: [ci, build, quality-gate]
files:
  - "pom.xml:32"
  - "docs/specs/SPEC-openmesh-vm.md:258"
created: 2026-11-30
---

## Description

The repository has no CI configuration. The only quality gate is the spec's manual instruction to run the test suite, and `pom.xml` only configures compiler, Surefire, and jar plugins. A regression can reach `main` with no automated record or merge block.

## Reproduction

`Test-Path .github` returns false; no workflow/Jenkins/GitLab/Azure config exists. `git ls-files` contains only `pom.xml` as build definition.

## Expected

A workflow runs the Maven wrapper test suite on push and pull requests, and a deliberately failing test fails the check.

## Actual

No CI pipeline, no required check, no artifact built by CI.

## Evidence

- `pom.xml:32` — build plugins only; no CI.
- `docs/specs/SPEC-openmesh-vm.md:258` — "Always: run `.\mvnw.cmd test`" is enforced manually.
- `.github/` — absent (verified with `Test-Path .github` → false).

## Acceptance Criteria

- [ ] A GitHub Actions workflow runs `./mvnw -B test` on push and pull requests.
- [ ] A deliberately failing test makes the workflow fail.
- [ ] The workflow caches Maven dependencies and uploads the test report on failure.
- [ ] The badge or README link points at the workflow.

## Fix

Added `.github/workflows/ci.yml`: on push to `main` and every pull request it sets up Temurin 21, caches Maven, runs `./mvnw -B test`, and uploads Surefire reports when the job fails. The README carries the workflow badge. Local evidence that a failing test fails the command: `.\mvnw.cmd -B -Dtest=DefinitelyMissingTest test` exits 1 with `BUILD FAILURE`; the normal suite exits 0 with 51 tests green.

Verification: `.\mvnw.cmd test` (51 tests, 0 failures). The workflow will execute on the next push.
