---
id: CI-006
title: "Jar builds are not reproducible"
loop: open-source-readiness
category: release
severity: low
status: fixed
tier: 3
labels: [openmeshvm]
files: ["pom.xml:16-22", "pom.xml:53-71"]
owner_action: false
created: 2026-12-01
---

## Description

`pom.xml` sets no `project.build.outputTimestamp`, and the jar plugin uses
`<forceCreation>true</forceCreation>`, so entry timestamps change on every build.
Two packages of the same commit therefore differ byte-for-byte.

## Why It Matters for Open Source

A published SHA-256 cannot prove that a downloaded artifact matches a source
revision, and the JDK 21 and JDK 25 matrix legs cannot be compared.

## Detection / Reproduction

1. `Select-String -Path pom.xml -Pattern 'outputTimestamp'` returns nothing.
2. `pom.xml:69` - `<forceCreation>true</forceCreation>`.
3. Build twice at different wall-clock times and compare `Get-FileHash target/openmesh-vm-*.jar`.

## Expected

Tier 3 requires reproducible artifacts so checksums are verifiable.

## Actual

The archive is rewritten on each build.

## Evidence

- `pom.xml:16-22` - properties without an output timestamp.
- `pom.xml:67-69` - comment explains the manifest is always rewritten.
- `.github/workflows/ci.yml:67-72` - each build uploads its own jar.

## Acceptance Criteria

- [x] `<project.build.outputTimestamp>` is set to a fixed value (release date or `git` commit time).
- [x] Two clean `.\mvnw.cmd -DskipTests -Dopenmesh.build=<same> package` runs of one commit produce identical jar SHA-256 values.
- [x] The manifest assertions in CI still pass.

## Fix

`<project.build.outputTimestamp>` is fixed at `2026-01-01T00:00:00Z`, so archive entries no longer
carry wall-clock timestamps. The manifest still records `Implementation-Build` from
`-Dopenmesh.build`.

Verification: two packages with `-Dopenmesh.build=ci-repro` produced the same SHA-256
(`ACDAB93B...CDEAE`), the manifest still carries `Main-Class`/`Implementation-Version`/
`Implementation-Build`, and `.\mvnw.cmd -B test` -> 386 tests, 0 failures.
