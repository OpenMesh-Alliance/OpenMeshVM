package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.ActorUnavailableException;
import org.openmesh.vm.api.AskResult;
import org.openmesh.vm.transport.WireMessage;

class AskRemoteTest {

    @Test
    void aRemoteAskReturnsTheReplyWithOwnerAndEpoch() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("echo", TestActors.RequestEcho::new)
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA)
                .actorType("echo", TestActors.RequestEcho::new)
                .build()) {
            a.start();
            b.start();
            ActorId actor = a.createActor("echo-remote", "echo", false, 4096);
            TestSupport.await(Duration.ofSeconds(5), () -> b.placement(actor).isPresent(),
                    "placement of echo-remote on b");

            AskResult result = b.askResult(actor, longBytes(7), Duration.ofSeconds(2));

            assertArrayEquals(longBytes(7), result.payload());
            assertEquals("a", result.ownerNode());
            assertEquals(1, result.epoch());
        }
    }

    @Test
    void anAskToAnUnknownActorFailsFast() {
        try (OpenMeshNode b = TestSupport.counterNode("b", 0)
                .actorType("echo", TestActors.RequestEcho::new)
                .build()) {
            b.start();
            assertThrows(ActorUnavailableException.class,
                    () -> b.ask(ActorId.of("missing"), longBytes(1), Duration.ofSeconds(1)));
        }
    }

    @Test
    void aDuplicateAskReturnsTheCachedReplyAndAppliesOnce() throws Exception {
        int port = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", port)
                .peer("b", "127.0.0.1", TestSupport.freePort())
                .actorType("echo", TestActors.RequestEcho::new)
                .build()) {
            a.start();
            ActorId actor = a.createActor("echo-once", "echo", false, 4096);

            try (TestPeer peer = TestPeer.connect("b", a.port())) {
                WireMessage.Ask ask = new WireMessage.Ask(actor, 42L, longBytes(2));
                peer.send(ask);
                assertArrayEquals(longBytes(2), replyPayload(peer, 42L));
                peer.send(ask);
                assertArrayEquals(longBytes(2), replyPayload(peer, 42L));
            }

            assertArrayEquals(longBytes(2), a.queryState(actor).state(),
                    "the second ask must come from the reply cache");
        }
    }

    @Test
    void anAskFailsWhenTheOwnerDiesWithoutAReplica() throws Exception {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("blocking-request",
                        () -> new TestActors.BlockingRequest(entered, release))
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA)
                .build()) {
            a.start();
            b.start();
            ActorId actor = a.createActor("crash-ask", "blocking-request", false, 4096);
            TestSupport.await(Duration.ofSeconds(5), () -> b.placement(actor).isPresent(),
                    "placement on b");

            CompletableFuture<byte[]> pending = CompletableFuture.supplyAsync(
                    () -> b.ask(actor, longBytes(1), Duration.ofSeconds(3)));
            assertTrue(entered.await(2, TimeUnit.SECONDS), "the ask must reach the actor");

            a.crash();
            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> pending.get(2, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof ActorUnavailableException,
                    "a dead owner without a replica must fail fast, not time out");
            release.countDown();
        }
    }

    private static byte[] replyPayload(TestPeer peer, long requestId) throws Exception {
        for (int i = 0; i < 20; i++) {
            WireMessage message = peer.receive();
            if (message instanceof WireMessage.AskReply reply && reply.requestId() == requestId) {
                assertTrue(reply.ok(), "ask reply must be successful");
                return reply.payload();
            }
        }
        throw new AssertionError("no ASK_REPLY for request " + requestId);
    }

    private static byte[] longBytes(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }
}
