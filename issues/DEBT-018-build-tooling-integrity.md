---
id: DEBT-018
title: "Pin CI actions and verify the Maven wrapper checksum"
category: debt
severity: medium
status: fixed
labels: [supply-chain, ci, maven-wrapper]
files:
  - ".mvn/wrapper/maven-wrapper.properties:3"
  - ".github/workflows/ci.yml:15"
  - ".github/workflows/ci.yml:18"
  - ".github/workflows/ci.yml:29"
created: 2026-12-01
---

## Description

The wrapper downloads Maven 3.9.9 without `distributionSha256Sum`. CI uses floating major action tags and currently warns that Node 20 and `setup-java@v4` are deprecated.

## Expected

The wrapper declares the official Maven SHA-256, and actions are pinned to immutable SHAs or maintained versions.

## Actual

Downloaded build tooling is not integrity-checked, and action behavior can change independently of the repository.

## Evidence

- `.mvn/wrapper/maven-wrapper.properties:3` — no checksum property.
- `.github/workflows/ci.yml:15` — `actions/checkout@v4`.
- `.github/workflows/ci.yml:18` — `actions/setup-java@v4`.
- `.github/workflows/ci.yml:29` — `actions/upload-artifact@v4`.

## Acceptance Criteria

- [x] The wrapper rejects a Maven distribution with the wrong SHA-256.
- [x] Actions are pinned to immutable SHAs or upgraded to maintained major versions.

## Fix

The wrapper declares the official SHA-256 of the Maven 3.9.9 distribution. CI actions are pinned to immutable commits: checkout v7.0.1, setup-java v6.3.0, and upload-artifact v7.0.2.

Verification: `.\mvnw.cmd -v` still reports Maven 3.9.9; the downloaded archive's SHA-512 matched the official Maven Central checksum, and its SHA-256 is the one now pinned.
