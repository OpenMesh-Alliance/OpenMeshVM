---
id: GOV-006
title: "No issue or pull-request templates"
loop: open-source-readiness
category: governance
severity: medium
status: fixed
tier: 2
labels: [openmeshvm]
files: [".github/ISSUE_TEMPLATE (absent)", ".github/PULL_REQUEST_TEMPLATE.md (absent)"]
owner_action: false
created: 2026-12-01
---

## Description

`.github/` contains only `workflows/ci.yml`. There is no bug-report template and no
pull-request template, so the first report will omit the JDK version, the exact
command sequence, the v0 limitation being hit, and the expected behavior.

## Why It Matters for Open Source

For a runtime with asynchronous replication caveats, triage without version and
reproduction is guesswork, and a PR without a stated verification command cannot be
checked against the project's "verify before claiming" rule.

## Detection / Reproduction

1. `Get-ChildItem .github -Recurse` lists only `workflows\ci.yml`.
2. Community profile: `"issue_template": null, "pull_request_template": null`.

## Expected

Tier 2 requires templates that ask for version, reproduction, and expected
behavior, and a PR checklist that asks which verification command was run.

## Actual

Only the CI workflow exists under `.github/`.

## Evidence

- `GET .../community/profile` (2026-12-01) - `"issue_template": null, "pull_request_template": null`.
- `git ls-files .github` - only `.github/workflows/ci.yml`.

## Acceptance Criteria

- [x] `.github/ISSUE_TEMPLATE/bug_report.md` asks for JDK version, commit or version, exact command sequence, expected vs actual, and relevant log lines.
- [x] `.github/PULL_REQUEST_TEMPLATE.md` asks which verification command ran and its result.
- [x] Opening a new issue in the GitHub UI shows the template.

## Fix

Added `.github/ISSUE_TEMPLATE/bug_report.md` (JDK, version/commit, exact command sequence,
expected vs actual, log excerpt) and `.github/PULL_REQUEST_TEMPLATE.md` (verification command and
result, full-suite reminder, docs/spec checkbox).
