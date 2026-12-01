---
id: BUG-062
title: "Make READY build identity distinguish CI builds"
category: bug
severity: medium
status: fixed
labels: [release, observability, ci]
files:
  - "pom.xml:17"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:84"
  - ".github/workflows/ci.yml:36"
created: 2026-12-01
---

## Description

`Implementation-Version` was the constant `0.1.0-SNAPSHOT` for every commit, so `READY ... build=<version>` could not identify which build was running during a deploy or rollback, and the CI equality check compared the pom version with itself.

## Fix

The jar manifest now carries `Implementation-Build` (default `dev`). CI packages with `-Dopenmesh.build=<short SHA>` and asserts the manifest and the smoke `READY` line equal `<project.version>+<sha>`; the artifact name includes the stamp. `NodeMain.buildVersion()` appends the stamp when it is not `dev`, so classes builds stay `dev`.

Verified manually: `READY stamp 7392 build=0.1.0-SNAPSHOT+deadbeef1234`.

Verification: `.\mvnw.cmd test` and a packaged-jar smoke start.

## Round-5 follow-up (2026-12-01)

The jar plugin has `forceCreation=true`: an up-to-date jar otherwise kept the previous `Implementation-Build` when only `-Dopenmesh.build` changed. Verified: `READY stamp 7395 build=0.1.0-SNAPSHOT+cmdstamp` after a package with an unchanged tree.

