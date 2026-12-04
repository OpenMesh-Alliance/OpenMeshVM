package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorFailedException;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.AskResult;
import org.openmesh.vm.api.AskTimeoutException;

class AskTest {

    @Test
    void aLocalAskReturnsOneReplyWithOwnerAndEpoch() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("echo", TestActors.RequestEcho::new)
                .build()) {
            node.start();
            ActorId actor = node.createActor("echo-1", "echo", false, 4096);

            AskResult first = node.askResult(actor, longBytes(2), Duration.ofSeconds(1));
            assertArrayEquals(longBytes(2), first.payload());
            assertEquals("a", first.ownerNode());
            assertEquals(1, first.epoch());

            byte[] second = node.ask(actor, longBytes(3), Duration.ofSeconds(1));
            assertArrayEquals(longBytes(5), second);
        }
    }

    @Test
    void aTimeoutFailsWithAskTimeoutException() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("blocking-request",
                        () -> new TestActors.BlockingRequest(entered, release))
                .build()) {
            node.start();
            ActorId actor = node.createActor("blocked", "blocking-request", false, 4096);

            assertThrows(AskTimeoutException.class,
                    () -> node.ask(actor, longBytes(1), Duration.ofMillis(50)));
            assertEquals(1, node.health().askTimeouts(), "a timeout must clean up and be counted");
            assertTrue(entered.await(2, TimeUnit.SECONDS), "request must have reached the actor");
            release.countDown();
        }
    }

    @Test
    void aThrowingRequestFailsTheAsk() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("throwing-request", TestActors.ThrowingRequest::new)
                .build()) {
            node.start();
            ActorId actor = node.createActor("throwing", "throwing-request", false, 4096);

            ActorFailedException failure = assertThrows(ActorFailedException.class,
                    () -> node.ask(actor, longBytes(1), Duration.ofSeconds(1)));
            assertEquals("failed", failure.code());
        }
    }

    @Test
    void anActorWithoutRequestSupportFailsTheAsk() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("plain", TestActors.Capacity::new)
                .build()) {
            node.start();
            ActorId actor = node.createActor("plain", "plain", false, 4096);

            assertThrows(ActorFailedException.class,
                    () -> node.ask(actor, longBytes(1), Duration.ofSeconds(1)));
        }
    }

    @Test
    void aSecondReplyDoesNotReplaceTheFirst() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("twice", TestActors.TwiceReply::new)
                .build()) {
            node.start();
            ActorId actor = node.createActor("twice", "twice", false, 4096);

            byte[] reply = node.ask(actor, new byte[0], Duration.ofSeconds(1));
            assertArrayEquals(new byte[] {1}, reply);
        }
    }

    @Test
    void aContinuationMayQueryTheSameActor() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("echo", TestActors.RequestEcho::new)
                .build()) {
            node.start();
            ActorId actor = node.createActor("continuation", "echo", false, 4096);

            CompletableFuture<Long> epoch = node.askAsync(actor, longBytes(1),
                            Duration.ofSeconds(1))
                    .thenApply(value -> node.queryState(actor).epoch());

            assertEquals(1, epoch.get(2, TimeUnit.SECONDS));
        }
    }

    private static byte[] longBytes(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }
}
