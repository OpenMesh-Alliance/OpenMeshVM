---
id: DEBT-023
title: "Expose the build version in the jar manifest and at startup"
category: debt
severity: low
status: fixed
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

- [x] The jar manifest contains `Implementation-Version` equal to the project version.
- [x] Startup output identifies that version and a test asserts it.
- [x] The project's build and test suite pass.

## Fix

## Fix

The jar manifest now adds the Maven default implementation entries, so `Implementation-Version` is `0.1.0-SNAPSHOT`; `NodeMain` logs `OpenMeshVM <version> starting as node <id> on port <port>` at startup (`dev` when running from classes). CI asserts `Implementation-Version` is present. Verified locally: manifest shows `Implementation-Version: 0.1.0-SNAPSHOT`, and `java -jar ...` printed `OpenMeshVM 0.1.0-SNAPSHOT starting as node v on port 7381`.

Verification: `.\mvnw.cmd test` and `.\mvnw.cmd -DskipTests package`.

## Fix (2026-12-01, final scan)

READY now includes the build version (READY <id> <port> build=<version>) independent of the log level; CI evaluates project.version and compares it with the manifest and the smoke READY line.

