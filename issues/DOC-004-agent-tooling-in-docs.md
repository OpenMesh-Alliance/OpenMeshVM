---
id: DOC-004
title: "Agent-tooling instructions are about to be published as project documentation"
loop: open-source-readiness
category: docs
severity: medium
status: open
tier: 2
labels: [openmeshvm]
files: ["docs/superpowers/plans/2026-12-01-crdt-store.md:3", "docs/superpowers/specs/2026-12-01-crdt-store-design.md", "docs/superpowers/specs/2026-11-30-distributed-actor-failover-design.md"]
owner_action: false
created: 2026-12-01
---

## Description

The active branch tracks three files under `docs/superpowers/`. The plan opens with
"For agentic workers: REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development",
which is orchestration instruction for an AI agent, not project documentation. The
files are absent from `origin/main`, so merging the branch publishes them.

## Why It Matters for Open Source

A public repository should not present its internal agent workflow as design
documentation. It creates a second, undocumented docs location next to
`docs/specs/` and invites readers to follow instructions meant for tooling.

## Detection / Reproduction

1. `git ls-files docs/superpowers` returns three paths.
2. `git ls-tree --name-only origin/main -- docs/superpowers` returns nothing.
3. `Get-Content docs/superpowers/plans/2026-12-01-crdt-store.md -TotalCount 3` shows the agent instruction.

## Expected

One documented location for design docs, containing human-facing text.

## Actual

A branch-only `docs/superpowers/` tree mixes design content with agent instructions.

## Evidence

- `docs/superpowers/plans/2026-12-01-crdt-store.md:3` - "> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development ...".
- `docs/superpowers/specs/2026-12-01-crdt-store-design.md` and `2026-11-30-distributed-actor-failover-design.md` - tracked on the branch, absent from `main`.

## Acceptance Criteria

- [ ] Agent-only instructions are removed from the published tree (moved under the ignored `.superpowers/` directory or rewritten as human design text).
- [ ] Design documents live in one documented location, for example `docs/specs/`.
- [ ] The build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
