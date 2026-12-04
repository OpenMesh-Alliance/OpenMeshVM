---
id: SEC-029
title: "Ignore rules miss secret files, heap dumps, and the agent ledger"
loop: open-source-readiness
category: security
severity: low
status: fixed
tier: 1
labels: [openmeshvm, umbrella]
files: [".gitignore:1-22", "umbrella/.gitignore:1-22", "umbrella/AGENTS.md:63"]
owner_action: false
created: 2026-12-01
---

## Description

Both `.gitignore` files cover `target/`, `*.class`, `*.log`, IDE state, and
`.tools/`, but not `.env*`, `*.pem`, `*.key`, `*.p12`, `*.jks`, `id_rsa*`,
`*credentials*`, or `*.hprof`. `.superpowers/` is hidden only by an untracked
`*` rule inside the ledger itself, although `AGENTS.md` claims it is git-ignored.

## Why It Matters for Open Source

One `git add -A` is enough to stage a keystore, a copied Maven `settings.xml`, a
multi-hundred-MB heap dump, or an agent transcript into a public repository. The
guards are absent rather than working.

## Detection / Reproduction

1. `git check-ignore -v heap.hprof` exits 1 (not ignored).
2. `git check-ignore -v .superpowers/notes.md` exits 1 (not ignored).
3. `git check-ignore -v test.env` exits 1 (not ignored).
4. `Select-String -Path .gitignore -Pattern 'env|pem|key|hprof|superpowers'` returns nothing.

## Expected

Tier 1 requires ignore rules that keep build output, secrets, and local state out.

## Actual

The patterns are missing, and the claim in `AGENTS.md` is not backed by a tracked rule.

## Evidence

- `.gitignore:1-22` and `umbrella/.gitignore:1-22` - identical content, no secret or heap-dump patterns.
- `git check-ignore -v .superpowers/sdd/` resolves only through `.superpowers/sdd/.gitignore:1:*`, which is untracked.
- `umbrella/AGENTS.md:63` - "`.superpowers/sdd/` is a git-ignored agent ledger".

## Acceptance Criteria

- [x] `.gitignore` lists `.env*`, `*.pem`, `*.key`, `*.p12`, `*.jks`, `id_rsa*`, `*credentials*`, `*.hprof`, and `.superpowers/`.
- [x] `git check-ignore heap.hprof .superpowers/notes.md test.env` succeeds in a fresh clone.
- [x] Root and project ignore files are either identical by generation or documented as separate.
- [x] The build and test suite pass.

## Fix

`.gitignore` (and the untracked umbrella copy) now list `.env*`, `*.env`, `*.pem`, `*.key`, `*.p12`,
`*.jks`, `id_rsa*`, `*credentials*`, `*.hprof`, and `.superpowers/`, so the AGENTS.md claim about the
agent ledger is backed by a tracked rule.

Verification: `git check-ignore -v --no-index heap.hprof .superpowers/notes.md test.env` resolves all
three; `.\mvnw.cmd -B test` -> 386 tests, 0 failures.
