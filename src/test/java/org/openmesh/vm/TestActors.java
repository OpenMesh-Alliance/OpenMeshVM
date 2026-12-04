package org.openmesh.vm;

import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorState;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.api.Reply;
import org.openmesh.vm.api.RequestActor;

/** Shared actor behaviors for tests that need to hold or slow an actor. */
public final class TestActors {

    private TestActors() {
    }

    private static long longPayload(Message message) {
        return ByteBuffer.wrap(message.payload()).getLong();
    }

    private static byte[] longPayload(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }

    /**
     * Blocks the first message until {@code release} is counted down, then processes messages
     * normally. The message count is kept in the first {@code long} of the actor state.
     */
    public static final class Gate implements Actor {

        private final CountDownLatch entered;
        private final CountDownLatch release;
        private final long subsequentMessageDelayMillis;

        public Gate(CountDownLatch entered, CountDownLatch release) {
            this(entered, release, 0);
        }

        public Gate(CountDownLatch entered, CountDownLatch release,
                    long subsequentMessageDelayMillis) {
            this.entered = entered;
            this.release = release;
            this.subsequentMessageDelayMillis = subsequentMessageDelayMillis;
        }

        @Override
        public void onMessage(ActorContext context, Message message) {
            ActorState state = context.state();
            if (state.readLong(0) == 0) {
                entered.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            } else if (subsequentMessageDelayMillis > 0) {
                try {
                    Thread.sleep(subsequentMessageDelayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            state.writeLong(0, state.readLong(0) + 1);
        }
    }

    /** Blocks every message until released, then counts messages in the first {@code long}. */
    public static final class Blocking implements Actor {

        private final CountDownLatch entered;
        private final CountDownLatch release;

        public Blocking(CountDownLatch entered, CountDownLatch release) {
            this.entered = entered;
            this.release = release;
        }

        @Override
        public void onMessage(ActorContext context, Message message) {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            ActorState state = context.state();
            state.writeLong(0, state.readLong(0) + 1);
        }
    }

    /** Adds the request's long delta to the first long and replies with the new total. */
    public static final class RequestEcho implements RequestActor {

        @Override
        public void onMessage(ActorContext context, Message message) {
        }

        @Override
        public void onRequest(ActorContext context, Message message, Reply reply) {
            long total = context.state().readLong(0) + longPayload(message);
            context.state().writeLong(0, total);
            reply.send(longPayload(total));
        }
    }

    /** Blocks the first request until released, then replies with {@code 1}. */
    public static final class BlockingRequest implements RequestActor {

        private final CountDownLatch entered;
        private final CountDownLatch release;

        public BlockingRequest(CountDownLatch entered, CountDownLatch release) {
            this.entered = entered;
            this.release = release;
        }

        @Override
        public void onMessage(ActorContext context, Message message) {
        }

        @Override
        public void onRequest(ActorContext context, Message message, Reply reply) {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                reply.fail("interrupted");
                return;
            }
            reply.send(longPayload(1));
        }
    }

    /** Fails every request. */
    public static final class ThrowingRequest implements RequestActor {

        @Override
        public void onMessage(ActorContext context, Message message) {
        }

        @Override
        public void onRequest(ActorContext context, Message message, Reply reply) {
            throw new IllegalStateException("request failed");
        }
    }

    /** Replies once, then attempts a second reply. */
    public static final class TwiceReply implements RequestActor {

        @Override
        public void onMessage(ActorContext context, Message message) {
        }

        @Override
        public void onRequest(ActorContext context, Message message, Reply reply) {
            reply.send(new byte[] {1});
            reply.send(new byte[] {2});
        }
    }

    /** Records the actor's off-heap capacity in the first {@code int}. */
    public static final class Capacity implements Actor {

        @Override
        public void onMessage(ActorContext context, Message message) {
            context.state().writeInt(0, context.state().capacity());
        }
    }

    /** Sleeps a fixed time per message, then counts messages in the first {@code long}. */
    public static final class Slow implements Actor {

        private final long sleepMillis;

        public Slow(long sleepMillis) {
            this.sleepMillis = sleepMillis;
        }

        @Override
        public void onMessage(ActorContext context, Message message) throws InterruptedException {
            Thread.sleep(sleepMillis);
            ActorState state = context.state();
            state.writeLong(0, state.readLong(0) + 1);
        }
    }
}
