---
id: SEC-027
title: "Nineteen public issue files expose absolute local paths and a personal username"
loop: open-source-readiness
category: security
severity: medium
status: open
tier: 2
labels: [openmeshvm]
files: ["issues/BUG-001-migration-message-loss.md:27", "issues/SEC-004-control-plane-identity.md:29", "issues/PERF-002-unbounded-mailbox-and-replication.md:26"]
owner_action: true
irreversible: true
created: 2026-12-01
---

## Description

Nineteen committed issue files contain absolute Windows paths of the form
`C:\Users\<name>\AppData\Local\Temp\opencode\...`, naming the maintainer's local
account and an AI-agent scratch directory. They are on `origin/main`, so the values
are already in public history.

## Why It Matters for Open Source

This publishes a personal username and the machine's directory layout in
security-sensitive reports, and the referenced harness paths do not exist for any
reader. It is unnecessary environment disclosure in an otherwise clean history.

## Detection / Reproduction

1. `git grep -lF -e 'C:\Users\' origin/main -- issues` returns 19 files.
2. `git grep -nF -e 'AppData\Local\Temp' origin/main -- issues` shows the pattern.
3. Same count at `HEAD`.

## Expected

Issue evidence uses repository-relative descriptions or pasted code, not absolute
paths from the author's machine.

## Actual

Nineteen files publish the paths, and they are already public.

## Evidence

- `issues/BUG-001-migration-message-loss.md:27` - "Harness: `C:\Users\m***\AppData\Local\Temp\opencode\...`" (redacted here; the full value is in the file).
- `issues/SEC-004-control-plane-identity.md:29` and `issues/PERF-002-unbounded-mailbox-and-replication.md:26` - same pattern.
- `git grep -lF -e 'C:\Users\' origin/main -- issues | Measure-Object -Line` - 19.

## Acceptance Criteria

- [ ] `git grep -lF -e 'C:\Users\' HEAD -- issues` returns nothing in the current tree.
- [ ] A forward-only edit or a history rewrite is chosen and recorded, with its consequence for forks stated.
- [ ] The build and test suite pass.

## Owner Action Required

Removing the text from `HEAD` does not remove it from public history. The owner
must choose between a forward-only edit (paths stay in history) and a history
rewrite with a mirror backup and a force push. Do not rewrite history during
implementation without a second explicit confirmation.

## Fix

<!-- Filled in the same commit as the fix. -->
