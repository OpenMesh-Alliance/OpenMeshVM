---
id: LIC-003
title: "Maven Wrapper ships Apache-2.0 code without NOTICE or license text"
loop: open-source-readiness
category: legal
severity: medium
status: fixed
tier: 1
labels: [openmeshvm]
files: ["mvnw:3-18", "mvnw.cmd:3-18", ".mvn/wrapper/maven-wrapper.properties:4"]
owner_action: false
created: 2026-12-01
---

## Description

`mvnw` and `mvnw.cmd` are Apache Maven Wrapper scripts carrying the ASF license
header, which requires recipients to receive a copy of the Apache-2.0 license and
the upstream NOTICE. The repository has neither a `NOTICE`/`THIRD_PARTY_NOTICES`
file nor any license text file to point at.

## Why It Matters for Open Source

Apache-2.0 section 4 requires redistributors to include the license and retain
attribution notices. A downstream legal review will flag the repository as
non-compliant even after the project's own license lands, and the fix is cheap now
and awkward later.

## Detection / Reproduction

1. `Get-Content mvnw -TotalCount 20` shows the ASF header and "See the NOTICE file distributed with this work".
2. `Test-Path NOTICE` returns `False`; `Test-Path THIRD_PARTY_NOTICES` returns `False`.
3. `git ls-files | Select-String 'NOTICE'` returns nothing.

## Expected

Third-party attribution names the wrapper, its version, and its license, and the
Apache-2.0 text is available to recipients.

## Actual

The wrapper is vendored without any attribution file.

## Evidence

- `mvnw:3-18` and `mvnw.cmd:3-18` - ASF copyright and Apache-2.0 header.
- `.mvn/wrapper/maven-wrapper.properties:4` - `wrapperVersion=3.3.4`.
- Repository root - no `NOTICE`, no `LICENSE` (see LIC-001).

## Acceptance Criteria

- [x] `NOTICE` or `THIRD_PARTY_NOTICES` records "Apache Maven Wrapper 3.3.4 - Apache-2.0".
- [x] The repository license bundle includes the Apache-2.0 text or a clear pointer to it.
- [x] The build and test suite pass.

## Fix

Added `THIRD_PARTY_NOTICES.md` naming "Apache Maven Wrapper 3.3.4 - Apache-2.0", its upstream, and a
direct pointer to the Apache-2.0 text. The project's own license is still tracked by LIC-001 (owner
action); this notice is the third-party attribution Apache-2.0 section 4 requires either way.
