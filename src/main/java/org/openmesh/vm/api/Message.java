package org.openmesh.vm.api;

import java.util.Arrays;
import java.util.Objects;

/**
 * An opaque message delivered to an actor.
 *
 * <p>The payload is owned by the runtime; {@link #payload()} returns a defensive copy so actor
 * code cannot mutate the copy stored in a replicated mailbox.</p>
 */
public final class Message {

    private final long id;
    private final byte[] payload;

    public Message(long id, byte[] payload) {
        this.id = id;
        this.payload = Objects.requireNonNull(payload, "payload").clone();
    }

    public long id() {
        return id;
    }

    public byte[] payload() {
        return payload.clone();
    }

    public int size() {
        return payload.length;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof Message message)) {
            return false;
        }
        return id == message.id && Arrays.equals(payload, message.payload);
    }

    @Override
    public int hashCode() {
        return 31 * Long.hashCode(id) + Arrays.hashCode(payload);
    }

    @Override
    public String toString() {
        return "Message[id=" + id + ", bytes=" + payload.length + "]";
    }
}
