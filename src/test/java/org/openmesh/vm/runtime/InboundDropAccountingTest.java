package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestLogs;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.transport.WireMessage;

/**
 * A peer that floods a blocked actor must see one bounded warning per second, and the loss must
 * be visible in health instead of only being written to stderr at wire rate.
 */
class InboundDropAccountingTest {

    private static final CountDownLatch entered = new CountDownLatch(1);
    private static final CountDownLatch release = new CountDownLatch(1);

    static final class Blocked implements Actor {
        @Override
        public void onMessage(ActorContext context, Message message) {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void aFloodedInboundQueueIsCountedAndLoggedAtMostOncePerSecond() throws Exception {
        Logger logger = Logger.getLogger(OpenMeshNode.class.getName());
        TestLogs.CapturingHandler handler = new TestLogs.CapturingHandler();
        Level previous = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("probe", "127.0.0.1", TestSupport.freePort())
                .actorType("blocked", Blocked::new)
                .maxInboundQueue(1)
                .failureTimeout(Duration.ofSeconds(30))
                .build()) {
            node.start();
            ActorId actor = node.createActor("blocked-1", "blocked", false);
            try (TestPeer probe = TestPeer.connect("probe", node.port())) {
                for (int i = 0; i < 200; i++) {
                    probe.send(new WireMessage.Tell(actor, i + 1, new byte[] {1}));
                }
                entered.await(5, TimeUnit.SECONDS);
                TestSupport.await(Duration.ofSeconds(5),
                        () -> node.health().inboundDroppedFrames() > 0,
                        "the inbound drop counter to move");

                long warnings = handler.records.stream()
                        .filter(record -> record.getLevel() == Level.WARNING)
                        .filter(record -> record.getMessage() != null
                                && record.getMessage().contains("inbound queue for"))
                        .count();
                assertTrue(warnings <= 2,
                        "the queue-full warning must be rate-limited, saw " + warnings);
            } finally {
                release.countDown();
            }
        } finally {
            release.countDown();
            logger.removeHandler(handler);
            logger.setLevel(previous);
        }
    }
}
