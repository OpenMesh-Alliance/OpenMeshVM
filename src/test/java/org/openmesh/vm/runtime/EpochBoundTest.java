package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class EpochBoundTest {

    @Test
    void aMaximumEpochPlacementCannotPoisonLaterMoves() throws Exception {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .peer("evil", "127.0.0.1", TestSupport.freePort())
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .build()) {
            a.start();
            b.start();
            ActorId actor = a.createActor("victim", CounterActor.TYPE, false);
            ActorId marker = a.createActor("marker", CounterActor.TYPE, false);

            try (TestPeer evil = TestPeer.connect("evil", a.port())) {
                evil.send(new WireMessage.Placement(actor, "a", Long.MAX_VALUE, false,
                        CounterActor.TYPE));
                evil.send(new WireMessage.Tell(marker, 1, CounterActor.delta(1)));
                TestSupport.awaitValue(a, marker, 1);
            }

            assertEquals(1, a.placement(actor).orElseThrow().epoch(),
                    "an out-of-range epoch must be ignored");
            a.move(actor, "b");
            assertEquals("b", a.placement(actor).orElseThrow().nodeId());
        }
    }

    @Test
    void anEpochAtTheAbsoluteLimitCannotPoisonLaterMoves() throws Exception {
        long maxEpoch = Long.MAX_VALUE - 1_000_000L;
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .peer("evil", "127.0.0.1", TestSupport.freePort())
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .build()) {
            a.start();
            b.start();
            ActorId actor = a.createActor("victim", CounterActor.TYPE, false);
            ActorId marker = a.createActor("marker", CounterActor.TYPE, false);

            try (TestPeer evil = TestPeer.connect("evil", a.port())) {
                evil.send(new WireMessage.Placement(actor, "a", maxEpoch, false,
                        CounterActor.TYPE));
                evil.send(new WireMessage.Placement(actor, "a", maxEpoch - 1, false,
                        CounterActor.TYPE));
                evil.send(new WireMessage.Tell(marker, 1, CounterActor.delta(1)));
                TestSupport.awaitValue(a, marker, 1);
            }

            assertEquals(1, a.placement(actor).orElseThrow().epoch(),
                    "an epoch far above the known one must be ignored");
            a.move(actor, "b");
            assertEquals("b", a.placement(actor).orElseThrow().nodeId());
            assertEquals(2, a.placement(actor).orElseThrow().epoch());
        }
    }

    @Test
    void aPoisonedUnknownIdCanStillBeCreated() throws Exception {
        long maxEpoch = Long.MAX_VALUE - 1_000_000L;
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .peer("evil", "127.0.0.1", TestSupport.freePort())
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .build()) {
            a.start();
            b.start();
            ActorId squat = ActorId.of("squat");
            ActorId squatSync = ActorId.of("squat-sync");
            ActorId marker = a.createActor("marker", CounterActor.TYPE, false);
            try (TestPeer evil = TestPeer.connect("evil", a.port())) {
                evil.send(new WireMessage.Placement(squat, "a", maxEpoch, false,
                        CounterActor.TYPE));
                evil.send(new WireMessage.StateSync(squatSync, "evil", maxEpoch - 1, false,
                        CounterActor.TYPE, 0, true, 0, new byte[0], java.util.List.of(), 1));
                evil.send(new WireMessage.Tell(marker, 1, CounterActor.delta(1)));
                TestSupport.awaitValue(a, marker, 1);
            }

            assertTrue(a.placement(squat).isEmpty(),
                    "an unknown id must not accept an epoch far above a fresh actor");
            assertTrue(a.placement(squatSync).isEmpty(),
                    "a replica sync for an unknown id must also be bounded");

            ActorId created = a.createActor("squat", CounterActor.TYPE, false);
            a.move(created, "b");
            assertEquals("b", a.placement(created).orElseThrow().nodeId());
            assertEquals(2, a.placement(created).orElseThrow().epoch());
        }
    }
}
