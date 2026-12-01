# Tasks: OpenMeshVM v0

Plan: [plan.md](plan.md) · Spec: [../docs/specs/SPEC-openmesh-vm.md](../docs/specs/SPEC-openmesh-vm.md)

## Phase 1: Skeleton
- [x] 1. Maven project, wrapper, README, `.gitignore` — verify `.\mvnw.cmd -v` and package

## Phase 2: Memory and state
- [x] 2. `OffHeapBlock` + `OffHeapAllocator` — verify `OffHeapAllocatorTest`
- [x] 3. `ActorState` + `ActorId` — verify `ActorStateTest`

## Phase 3: Transport
- [x] 4. Wire messages + codec — verify `CodecTest`
- [x] 5. `TcpTransport` — verify `TcpTransportTest`

## Phase 4: Local runtime
- [x] 6. `ActorCell`, scheduler, `CounterActor`, local `OpenMeshNode` — verify `LocalActorTest`

## Phase 5: Cluster
- [x] 7. Directory, placement broadcast, routing, retry — verify `ClusterRoutingTest`

## Phase 6: Durability
- [x] 8. Replica selection, `STATE_SYNC`, `flush` — verify `ReplicationTest`
- [x] 9. Failure detection + promotion — verify `FailoverTest`

## Phase 7: Migration
- [x] 10. `move` protocol — verify `MigrationTest`

## Phase 8: Process-level proof
- [x] 11. `NodeMain` CLI + process test — verify `ProcessFailoverIT`

## Phase 9: Wrap-up
- [x] 12. README, spec sync, full suite — verify `.\mvnw.cmd test`

## Phase 10: Socket layer
- [x] 13. `SocketServer` config, events, value types — verify `SocketServerConfigTest`
- [x] 14. Listener lifecycle and accept handoff — verify `SocketServerAcceptTest`
- [x] 15. Close reasons and read timeout — verify `ReadTimeoutTest`, `HandlerFailureTest`
- [x] 16. Admission limits off the acceptor thread — verify `ConnectionLimitTest`
- [x] 17. Drain and quiescent stop — verify `DrainTest`, `QuiescentStopTest`
- [x] 18. Suspend/resume — verify `SuspendResumeTest`
- [x] 19. External close, package boundary — verify `ExternalCloseTest`, `PackageBoundaryTest`
- [x] 20. Adopt the layer in `TcpTransport` — verify `TcpTransportTest`, `ProcessFailoverIT`, full suite

