package org.openmesh.vm.api;

import java.util.Arrays;
import java.util.Objects;

/**
 * An opaque message delivered to an actor.
 *
 * <p>The sender is part of the message identity: two nodes may legitimately use the same numeric
 * id, so deduplication must never key on the id alone. The payload is owned by the runtime;
 * {@link #payload()} returns a defensive copy so actor code cannot mutate the copy stored in a
 * replicated mailbox.</p>
 */
public final class Message {

    private final long id;
    private final String sender;
    private final byte[] payload;

    public Message(long id, String sender, byte[] payload) {
        this.id = id;
        this.sender = Objects.requireNonNull(sender, "sender");
        this.payload = Objects.requireNonNull(payload, "payload").clone();
    }

    public long id() {
        return id;
    }

    public String sender() {
        return sender;
    }

    public byte[] payload() {
        return payload.clone();
    }

    /**
     * Internal fast path for the codec. The returned array must not be mutated or retained
     * outside the immediate serialization call.
     */
    public byte[] payloadDirect() {
        return payload;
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
        return id == message.id && sender.equals(message.sender)
                && Arrays.equals(payload, message.payload);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * Long.hashCode(id) + sender.hashCode()) + Arrays.hashCode(payload);
    }

    @Override
    public String toString() {
        return "Message[id=" + id + ", sender=" + sender + ", bytes=" + payload.length + "]";
    }
}
