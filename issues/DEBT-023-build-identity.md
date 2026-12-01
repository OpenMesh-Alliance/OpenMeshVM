---
id: DEBT-023
title: "Expose the build version in the jar manifest and at startup"
category: debt
severity: low
status: open
labels: [release, observability, packaging]
files:
  - "pom.xml:53"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:52"
created: 2026-12-01
---

## Description

The jar manifest carries no `Implementation-Version`, and the `READY` line carries no build identity. During a deploy or rollback an operator cannot confirm from the running process or the deployed jar which build is active.

## Reproduction

`.\mvnw.cmd -DskipTests package` then inspect `META-INF/MANIFEST.MF`: it contains only `Manifest-Version`, `Created-By`, `Build-Jdk-Spec`, and `Main-Class`. The process prints `READY <id> <port>` with no version.

## Expected

The manifest contains `Implementation-Version` matching the Maven project version, and startup logs (or `READY`) expose it.

## Actual

No version identity anywhere in the artifact or startup output.

## Evidence

- `pom.xml:53` — jar plugin configures only `Main-Class`.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:52` — `READY` has no version.

## Acceptance Criteria

- [ ] The jar manifest contains `Implementation-Version` equal to the project version.
- [ ] Startup output identifies that version and a test asserts it.
- [ ] The project's build and test suite pass.

## Fix
