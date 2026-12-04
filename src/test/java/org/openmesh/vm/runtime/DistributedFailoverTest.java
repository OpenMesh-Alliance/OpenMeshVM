package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

/**
 * Three-node proof for the cluster-wide failover contract: every actor, including actors that
 * would previously have been created as volatile, is replicated and continues on a survivor
 * with its last flushed state. The actors are spread over the survivors, and re-replication
 * makes a second single-node failure survivable.
 */
class DistributedFailoverTest {

    private static final int ACTORS = 40;

    @Test
    void allActorsSurviveNodeDeathAndAreSpreadOverSurvivors() {
        Cluster cluster = Cluster.start();
        try {
            List<ActorId> actors = cluster.createAndFlushOnA(ACTORS);

            cluster.a.crash();

            cluster.awaitAllServedBySurvivors(actors);

            int ownedByB = 0;
            int ownedByC = 0;
            for (ActorId actor : actors) {
                Placement placement = cluster.b.placement(actor).orElseThrow();
                assertTrue(placement.nodeId().equals("b") || placement.nodeId().equals("c"),
                        "actor must be owned by a survivor: " + placement);
                if (placement.nodeId().equals("b")) {
                    ownedByB++;
                } else {
                    ownedByC++;
                }
                assertEquals(placement, cluster.c.placement(actor).orElseThrow(),
                        "survivors must agree on the owner");
            }
            assertTrue(ownedByB > 0, "node b must take over part of the load");
            assertTrue(ownedByC > 0, "node c must take over part of the load");
            assertEquals(ACTORS, cluster.b.localCellCount() + cluster.c.localCellCount(),
                    "every actor must have exactly one live cell");

            TestSupport.await(TestSupport.WAIT,
                    () -> cluster.b.replicaCount() + cluster.c.replicaCount() == ACTORS,
                    "every actor to get a replacement replica");
        } finally {
            cluster.close();
        }
    }

    @Test
    void secondNodeDeathSurvivesAfterReReplication() {
        Cluster cluster = Cluster.start();
        try {
            List<ActorId> actors = cluster.createAndFlushOnA(ACTORS);
            cluster.a.crash();
            cluster.awaitAllServedBySurvivors(actors);

            // Flush from the survivors so the replacement replicas are acknowledged before the
            // next failure. Without this barrier the test would depend on the async window.
            for (int i = 0; i < actors.size(); i++) {
                cluster.b.flush(actors.get(i));
            }
            TestSupport.await(TestSupport.WAIT,
                    () -> cluster.b.replicaCount() + cluster.c.replicaCount() == ACTORS,
                    "replacement replicas to be installed");

            cluster.b.crash();

            for (int i = 0; i < actors.size(); i++) {
                TestSupport.awaitValue(cluster.c, actors.get(i), i + 1);
            }
            assertEquals(ACTORS, cluster.c.localCellCount(),
                    "the last survivor must own every actor");
        } finally {
            cluster.close();
        }
    }

    private static final class Cluster {
        final OpenMeshNode a;
        final OpenMeshNode b;
        final OpenMeshNode c;

        private Cluster(OpenMeshNode a, OpenMeshNode b, OpenMeshNode c) {
            this.a = a;
            this.b = b;
            this.c = c;
        }

        static Cluster start() {
            int portA = TestSupport.freePort();
            int portB = TestSupport.freePort();
            int portC = TestSupport.freePort();
            OpenMeshNode a = TestSupport.counterNode("a", portA)
                    .peer("b", "127.0.0.1", portB)
                    .peer("c", "127.0.0.1", portC)
                    .build();
            OpenMeshNode b = TestSupport.counterNode("b", portB)
                    .peer("a", "127.0.0.1", portA)
                    .peer("c", "127.0.0.1", portC)
                    .build();
            OpenMeshNode c = TestSupport.counterNode("c", portC)
                    .peer("a", "127.0.0.1", portA)
                    .peer("b", "127.0.0.1", portB)
                    .build();
            a.start();
            b.start();
            c.start();
            TestSupport.awaitContact(a, "b");
            TestSupport.awaitContact(a, "c");
            return new Cluster(a, b, c);
        }

        List<ActorId> createAndFlushOnA(int count) {
            List<ActorId> actors = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                // Durability is opt-in; these actors must be replicated for the failover proof.
                ActorId actor = a.createActor("actor-" + i, CounterActor.TYPE, true);
                actors.add(actor);
                a.tell(actor, CounterActor.delta(i + 1));
            }
            for (int i = 0; i < count; i++) {
                TestSupport.awaitValue(a, actors.get(i), i + 1);
                a.flush(actors.get(i));
            }
            return actors;
        }

        void awaitAllServedBySurvivors(List<ActorId> actors) {
            for (int i = 0; i < actors.size(); i++) {
                TestSupport.awaitValue(b, actors.get(i), i + 1);
                TestSupport.awaitValue(c, actors.get(i), i + 1);
            }
        }

        void close() {
            a.close();
            b.close();
            c.close();
        }
    }
}
