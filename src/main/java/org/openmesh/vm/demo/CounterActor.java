package org.openmesh.vm.demo;

import java.nio.ByteBuffer;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorState;
import org.openmesh.vm.api.Message;

/**
 * Reference behavior used by tests and the CLI.
 *
 * <p>Layout: a big-endian long total at offset 0, the last processed message id at offset 8.
 * The actor keeps no Java fields; deleting the behavior instance would lose nothing.</p>
 */
public final class CounterActor implements Actor {

    public static final String TYPE = "counter";

    public static byte[] delta(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }

    public static long value(byte[] state) {
        if (state.length < Long.BYTES) {
            return 0L;
        }
        return ByteBuffer.wrap(state).getLong(0);
    }

    @Override
    public void onMessage(ActorContext context, Message message) {
        byte[] payload = message.payload();
        if (payload.length != Long.BYTES) {
            throw new IllegalArgumentException("counter expects exactly 8 payload bytes");
        }
        long delta = ByteBuffer.wrap(payload).getLong();
        ActorState state = context.state();
        state.writeLong(0, state.readLong(0) + delta);
        state.writeLong(8, message.id());
    }
}
