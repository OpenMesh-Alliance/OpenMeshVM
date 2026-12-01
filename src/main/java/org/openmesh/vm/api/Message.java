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

    /** Longest accepted sender id in characters. */
    public static final int MAX_SENDER_LENGTH = 128;

    private final long id;
    private final String sender;
    private final byte[] payload;
    private final int senderBytes;

    public Message(long id, String sender, byte[] payload) {
        this(id, sender, payload, false);
    }

    /**
     * Internal fast path: takes ownership of {@code payload} without a defensive copy. Used by
     * the wire codec and the node for arrays that were just allocated for this message. The
     * caller must not retain or mutate the array afterwards.
     */
    public static Message adopt(long id, String sender, byte[] payload) {
        return new Message(id, sender, payload, true);
    }

    private Message(long id, String sender, byte[] payload, boolean owned) {
        this.id = id;
        this.sender = Objects.requireNonNull(sender, "sender");
        if (sender.isEmpty() || sender.length() > MAX_SENDER_LENGTH) {
            throw new IllegalArgumentException(
                    "sender must be 1-" + MAX_SENDER_LENGTH + " characters");
        }
        this.senderBytes = utf8Length(sender);
        this.payload = owned
                ? Objects.requireNonNull(payload, "payload")
                : Objects.requireNonNull(payload, "payload").clone();
    }

    public long id() {
        return id;
    }

    public String sender() {
        return sender;
    }

    /** UTF-8 size of the sender id; part of the message's retained metadata. */
    public int senderBytes() {
        return senderBytes;
    }

    /**
     * Bytes this message retains in a mailbox or replica: the payload plus its sender metadata.
     * Mailbox budgets use this so a hostile sender cannot bypass the byte cap.
     */
    public int retainedBytes() {
        return payload.length + senderBytes;
    }

    private static int utf8Length(String value) {
        int length = 0;
        for (int i = 0; i < value.length(); ) {
            int codePoint = value.codePointAt(i);
            length += codePoint < 0x80 ? 1 : codePoint < 0x800 ? 2 : codePoint < 0x10000 ? 3 : 4;
            i += Character.charCount(codePoint);
        }
        return length;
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
