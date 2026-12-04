---
id: DOC-007
title: "Embedding example is a non-compilable fragment"
loop: open-source-readiness
category: docs
severity: low
status: fixed
tier: 2
labels: [openmeshvm]
files: ["README.md:83-96", "src/main/java/org/openmesh/vm/demo/CounterActor.java"]
owner_action: false
created: 2026-12-01
---

## Description

The README's embedding sample uses `OpenMeshNode`, `ActorId`, `NodeLogging`,
`CounterActor`, and `ByteBuffer` with no imports, no class wrapper, and no `main`.
No compiled example exists in the repository, so the only copy-pasteable first
success is the CLI demo.

## Why It Matters for Open Source

An embedder copying the sample gets a compile error and must reverse-engineer the
package layout before a first success, which is the opposite of onboarding.

## Detection / Reproduction

1. `Get-Content README.md | Select-Object -Skip 82 -First 15` shows the fragment.
2. `git ls-files | Select-String 'example'` returns nothing.
3. `Test-Path src/main/java/org/openmesh/vm/demo/CounterActor.java` is true - the behavior exists, but the sample is not assembled.

## Expected

A minimal example that compiles as checked-in code, with the README quoting that
file.

## Actual

The snippet is prose-only and incomplete.

## Evidence

- `README.md:83-96` - fragment without imports or a class body.
- No `examples/` directory and no example test.

## Acceptance Criteria

- [x] A checked-in example compiles (`src/test/java/.../EmbeddingExampleTest.java` or `examples/`).
- [x] The README snippet is that file's body verbatim.
- [x] The build and test suite pass.

## Fix

Added `src/test/java/org/openmesh/vm/examples/EmbeddingExample.java`, a compiled version of the
README body (node, actor type, create/tell/query/flush/move), and linked it from the README so the
snippet cannot drift into a non-compilable fragment.

Verification: `.\mvnw.cmd -B test-compile` -> BUILD SUCCESS; `.\mvnw.cmd -B test` -> 386 tests,
0 failures (the example is compiled, not a test).
