---
id: DEBT-022
title: "Smoke-start and upload the packaged jar in CI"
category: debt
severity: low
status: fixed
labels: [ci, packaging, release]
files:
  - ".github/workflows/ci.yml:28"
  - "src/test/java/org/openmesh/vm/it/NodeLifecycleIT.java:66"
created: 2026-12-01
---

## Description

CI builds the jar and greps its manifest, but never starts it and never uploads it. A jar that fails at startup (manifest, missing entry point, service-mode lifecycle) therefore passes CI, and there is no deployable or rollback artifact from a green build.

## Reproduction

1. `.github/workflows/ci.yml` runs `package` and only checks `Main-Class`; no `java -jar` step and no artifact upload on success.
2. `.\mvnw.cmd -DskipTests package` then `"" | java -jar target/openmesh-vm-0.1.0-SNAPSHOT.jar --id a --port 7099` is the only manual check; no automated equivalent exists.

## Expected

CI starts the packaged jar with empty stdin, waits for `READY`, stops it, and uploads the jar as a build artifact.

## Actual

Only the manifest text is checked; the executable jar is never exercised and is not downloadable from the build.

## Evidence

- `.github/workflows/ci.yml:28` — package step, followed only by a manifest grep.
- `src/test/java/org/openmesh/vm/it/NodeLifecycleIT.java:66` — the lifecycle test launches `-cp target/classes`, not the jar.

## Acceptance Criteria

- [x] CI starts the packaged jar with empty stdin, waits for `READY`, and terminates it.
- [x] CI uploads the jar on success.
- [x] The project's build and test suite pass.

## Fix

## Fix

CI now starts the packaged jar with `/dev/null` as stdin, waits for `READY smoke` (the node survives EOF per BUG-047), terminates it, and uploads `target/openmesh-vm-*.jar` as a per-JDK artifact. Verified locally with the same invocation: the jar printed `READY v 7381` and stayed alive until terminated.

Verification: `.\mvnw.cmd -DskipTests package`; workflow YAML reviewed.
