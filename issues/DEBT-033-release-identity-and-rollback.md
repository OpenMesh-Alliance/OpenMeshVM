---
id: DEBT-033
title: "Give the released jar an identity, retain it in CI, and document rollback"
category: debt
severity: medium
status: open
labels: [release, ci, rollback, observability]
files:
  - "pom.xml:9"
  - ".github/workflows/ci.yml:27"
  - "docs/specs/SPEC-openmesh-vm.md:147"
created: 2026-12-01
---

## Description

The jar manifest carries no `Implementation-Version` or commit, startup/`STATUS` do not expose a
build identity, CI builds the jar but uploads only failure reports and never starts it, and there
is no upgrade/rollback runbook despite the version-gated protocol. An operator cannot tie a
running node to a build or roll back safely.

## Reproduction

`jar xf target/openmesh-vm-*.jar META-INF/MANIFEST.MF` shows only `Main-Class`, `Created-By`, and
`Build-Jdk-Spec`; no version. CI logs show `mvn package` and a manifest grep, no `java -jar`.

## Expected

Manifest/build identity is logged and exposed in `STATUS`; CI uploads the jar and smoke-starts it;
a runbook documents stop/replace/verify and the health checks for upgrade/rollback.

## Actual

No identity, no retained artifact, no runbook.

## Evidence

- `pom.xml:9` — SNAPSHOT version, no output timestamp.
- `.github/workflows/ci.yml:27` — package without smoke start/artifact upload.
- `docs/specs/SPEC-openmesh-vm.md:147` — same-version rolling upgrade requirement.

## Acceptance Criteria

- [ ] The jar manifest and startup/`STATUS` expose a version/commit.
- [ ] CI uploads the jar and smoke-starts it.
- [ ] A rollback runbook is linked from README/spec.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
