---
id: CI-003
title: "No version tag, release, changelog, checksum, provenance, or SBOM"
loop: open-source-readiness
category: release
severity: medium
status: open
tier: 3
labels: [openmeshvm]
files: ["pom.xml:9", "pom.xml:53-71", ".github/workflows/ci.yml:67-72", "CHANGELOG.md (absent)"]
owner_action: true
created: 2026-12-01
---

## Description

The project calls v0 "implemented and verified", but no version tag, GitHub
release, changelog, checksum, signature, provenance attestation, or SBOM exists.
`pom.xml` stays at `0.1.0-SNAPSHOT`. The only tags are three local `backup/*`
labels that `git push --tags` would publish. CI uploads unsigned jars as 7-day
artifacts.

## Why It Matters for Open Source

A third party cannot obtain a versioned v0 artifact or prove that a downloaded jar
matches a commit. The first real release would need all of this machinery built
from scratch, and the backup tags would pollute the release namespace.

## Detection / Reproduction

1. `git tag` lists only `backup/failover-old-v1`, `backup/pre-merge-2026-12-01`, `backup/store-fix-2026-12-01`.
2. `GET .../releases` returns `[]`; `GET .../tags` returns `[]`.
3. `git ls-files | Select-String 'CHANGELOG|sbom|spdx'` returns nothing.
4. `git ls-remote --tags origin` returns nothing.

## Expected

Tier 3 requires semver tags, published release notes, a tag-triggered workflow
with least privilege and pinned actions, checksums, signatures or provenance, and
an SBOM.

## Actual

No release path exists, and the version stays a snapshot.

## Evidence

- `pom.xml:9` - `<version>0.1.0-SNAPSHOT</version>`.
- `pom.xml:53-71` - jar plugin only, no `maven-gpg-plugin` or distribution management.
- `.github/workflows/ci.yml:67-72` - unsigned jar uploaded with `retention-days: 7`.
- `CHARTER.md:123` defers a versioning policy "before the first tagged release intended for users".

## Acceptance Criteria

- [ ] Pushing an annotated `v0.1.0` tag produces a GitHub release with the jar, `SHA256SUMS`, release notes, and an SBOM (CycloneDX or SPDX).
- [ ] The jar has Sigstore/SLSA provenance or a detached signature, with `id-token: write` scoped to that job.
- [ ] `CHANGELOG.md` has an entry matching the tag and the POM version.
- [ ] `git ls-remote --tags origin` contains no `backup/*` entries.

## Owner Action Required

Decide whether v0 is released at all, which version number it carries, and whether
the `backup/*` tags are deleted locally before any `git push --tags`. Deleting or
publishing tags is an owner decision.

## Fix

<!-- Filled in the same commit as the fix. -->
