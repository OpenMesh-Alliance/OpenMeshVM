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

## Post-v0: Cluster-wide failover
- [x] 13. Replicate every actor; old flag is a compatibility no-op — verify `DistributedFailoverTest`
- [x] 14. No false-alive peers; assign replicas on first contact; `flush` throws while unreplicated — verify `StartupLivenessTest`
- [x] 15. Promote all replicas from a dead node, spread over survivors, install replacements — verify `DistributedFailoverTest`
- [x] 16. Dominating promotion epoch + failover grace for orphaned placements — verify `NoSurvivingCopyTest`
- [x] 17. Second failure after re-replication — verify `DistributedFailoverTest.secondNodeDeathSurvivesAfterReReplication`
- [x] 18. CLI `WAIT <peer>` for process-test readiness — verify `ProcessFailoverIT`
- [x] 19. Three-JVM `ProcessClusterFailoverIT`
- [x] 20. Spec, intent, README, plan/todo sync — verify full suite

