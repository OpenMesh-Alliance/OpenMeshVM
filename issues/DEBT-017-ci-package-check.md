---
id: DEBT-017
title: "Build and verify the documented jar in CI"
category: debt
severity: medium
status: fixed
labels: [ci, packaging, release]
files:
  - ".github/workflows/ci.yml:24"
  - "pom.xml:53"
  - "docs/specs/SPEC-openmesh-vm.md:165"
created: 2026-12-01
---

## Description

CI runs only `test`. The jar manifest and packaging configuration are never exercised, although the spec documents `package` and the POM defines `Main-Class: org.openmesh.vm.cli.NodeMain`.

## Expected

CI runs `package` or `verify`, asserts the jar exists, and checks the manifest entry point.

## Actual

A broken jar or manifest can merge unnoticed; CI produces no release artifact.

## Evidence

- `.github/workflows/ci.yml:24` — only `./mvnw -B test`.
- `pom.xml:53` — jar manifest configuration.
- `docs/specs/SPEC-openmesh-vm.md:165` — documented package command.

## Acceptance Criteria

- [x] CI builds the jar and asserts the expected filename and `Main-Class`.
- [x] A deliberately broken manifest fails the CI check.

## Fix

CI now runs `./mvnw -B -DskipTests package`, asserts the jar exists, and greps the manifest for `Main-Class: org.openmesh.vm.cli.NodeMain`.

Verification: `.\mvnw.cmd -q -DskipTests package` produced `target/openmesh-vm-0.1.0-SNAPSHOT.jar`; its manifest contains the expected `Main-Class`.
