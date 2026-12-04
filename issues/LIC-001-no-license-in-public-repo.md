---
id: LIC-001
title: "No license grants rights in the public OpenMeshVM repository"
loop: open-source-readiness
category: legal
severity: critical
status: open
tier: 1
labels: [openmeshvm]
files: ["LICENSE (absent)", "pom.xml:7-14", "README.md:1-162", "umbrella/README.md:39", "umbrella/CHARTER.md:50"]
owner_action: true
created: 2026-12-01
---

## Description

The repository is public and cloneable, but it contains no license file, no license
block in the POM, and no license statement in either README. GitHub reports
`"license": null`. Default copyright therefore applies: nobody may legally copy,
modify, or redistribute the runtime. The charter and README defer the license
"before the first external contribution", a gate that has already been passed by
publishing the repository.

## Why It Matters for Open Source

Publication without a license means all rights reserved. Adopters, forks,
downstream packagers, and anyone who embeds the jar cannot use it, and a later
license grant cannot retroactively cover what people already downloaded.

## Detection / Reproduction

1. `git -C OpenMeshVM ls-files | Select-String '^(LICEN[CS]E|COPYING|NOTICE)'` returns nothing.
2. `Select-String -Path pom.xml -Pattern '<licenses>'` returns nothing.
3. `GET https://api.github.com/repos/OpenMesh-Alliance/OpenMeshVM` returns `"license": null, "visibility": "public"`.
4. `GET https://api.github.com/repos/OpenMesh-Alliance/OpenMeshVM/community/profile` returns `"license": null, "health_percentage": 25`.

## Expected

Tier 1 requires a root `LICENSE` with the full text of an OSI-approved license and
a recognised SPDX identifier, matching package metadata and a README license
section.

## Actual

No license exists anywhere in the tree, in history, or in the POM. Both READMEs
end without a License section, and `CHARTER.md:50` states "No license and no
contribution guide".

## Evidence

- `pom.xml:7-14` - groupId, artifactId, name, description, and `<url>https://github.com/openmesh-alliance</url>`; no `<licenses>`, `<scm>`, or `<developers>`.
- `README.md` - headings only at lines 13, 21, 33, 81, 123, 145, 156; no `## License`.
- `umbrella/README.md:39` - "A license, contribution guide, and project graduation rules will be added before the first external contribution".
- `umbrella/CHARTER.md:50` - "- No license and no contribution guide."
- `git log --all --oneline -- '*LICENSE*' '*NOTICE*'` - no commit ever added one.
- GitHub API (2026-12-01): repository is `"private": false, "created_at": "2026-11-30"`, `"license": null`, 0 releases and 0 tags.

## Acceptance Criteria

- [ ] `LICENSE` exists at the repository root with the full text of the chosen OSI-approved license.
- [ ] `.\mvnw.cmd -q help:evaluate -Dexpression=project.licenses -DforceStdout` prints the same SPDX identifier as `LICENSE`.
- [ ] Both READMEs contain a `## License` section naming the SPDX identifier and linking `LICENSE`.
- [ ] `GET .../community/profile` reports a non-null `license` for the default branch.
- [ ] The build and test suite pass.

## Owner Action Required

The owner must choose the license; this issue does not pick one. Trade-offs from
`references/oss-baseline.md`: MIT/BSD/ISC maximise adoption for libraries;
Apache-2.0 adds an explicit patent grant and fits infrastructure; MPL-2.0 is
file-level copyleft; GPL-3.0/AGPL-3.0 are strong copyleft for applications or
network services. Changing the license later needs every copyright holder's
agreement, so the first choice matters.

## Fix

<!-- Filled in the same commit as the fix. The commit subject carries the issue ID. -->
