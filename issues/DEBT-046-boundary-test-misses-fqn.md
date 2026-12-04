---
id: DEBT-046
title: "Boundary test misses fully-qualified VM references"
loop: production-readiness
category: debt
severity: low
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/test/java/org/openmesh/vm/socket/PackageBoundaryTest.java:24"]
owner_action: false
created: 2026-12-01
---

## Description

`PackageBoundaryTest` scans only lines whose first token is `import`. A fully qualified reference
such as `org.openmesh.vm.runtime.OpenMeshNode` in a method body passes the guard.

## Why It Matters

The one test that protects the extraction boundary can be bypassed by a style the compiler accepts.
The boundary is a design decision, so the guard should be sound.

## Detection / Reproduction

`PackageBoundaryTest.java:22-29`; add `org.openmesh.vm.api.ActorId.of("x")` to a socket class and the
test stays green.

## Expected

Any non-`socket` `org.openmesh.vm` reference fails the test.

## Acceptance Criteria

- [x] The scan matches qualified names anywhere in the file, not only import lines.
- [x] A negative test proves a qualified reference fails.
- [x] Full suite green.

## Fix

`PackageBoundaryTest` scans every line of every socket source for `org.openmesh.vm.<not socket>`
instead of only import lines; a negative test feeds it a fully qualified reference and asserts it is
flagged.

Test: `PackageBoundaryTest.aFullyQualifiedReferenceIsCaughtAnywhereInTheFile`.

Verification: `.\mvnw.cmd -B test` -> 378 tests, 0 failures.