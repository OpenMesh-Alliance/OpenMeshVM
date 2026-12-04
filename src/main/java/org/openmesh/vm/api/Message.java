package org.openmesh.vm.api;

import java.util.Arrays;
import java.util.Objects;

/**
 * An opaque message delivered to an actor.
 *
 * <p>The sender is part of the message identity: two nodes may legitimately use the same numeric
 * id, so deduplication must never key on the id alone. {@link #payload()} returns a defensive
 * copy, so actor code that uses it cannot mutate the copy stored in a replicated mailbox.
 * {@link #payloadDirect()} is an internal fast path for the codec and the runtime: its caller
 * must not mutate or retain the array.</p>
 */
public final class Message {

    /** Longest accepted sender id in characters. */
    public static final int MAX_SENDER_LENGTH = 128;

    /** Upper bound on the UTF-8 bytes of a sender id (four bytes per character). */
    public static final int MAX_SENDER_BYTES = MAX_SENDER_LENGTH * 4;

    private final long id;
    private final String sender;
    private final byte[] payload;
    private final int senderBytes;
    private final boolean expectsReply;

    /**
     * Creates a message, copying the payload. Use this from actor code: the caller keeps its
     * array and the stored copy cannot change.
     */
    public Message(long id, String sender, byte[] payload) {
        this(id, sender, payload, false, false);
    }

    /**
     * Internal fast path: takes ownership of {@code payload} without a defensive copy. Used by
     * the wire codec and the node for arrays that were just allocated for this message. The
     * caller must not retain or mutate the array afterwards.
     */
    public static Message adopt(long id, String sender, byte[] payload) {
        return new Message(id, sender, payload, true, false);
    }

    /** Creates a message that must be answered through {@link RequestActor}. */
    public static Message ask(long id, String sender, byte[] payload) {
        return new Message(id, sender, payload, false, true);
    }

    private Message(long id, String sender, byte[] payload, boolean owned,
                    boolean expectsReply) {
        this.id = id;
        this.sender = Objects.requireNonNull(sender, "sender");
        if (sender.isEmpty() || sender.length() > MAX_SENDER_LENGTH) {
            throw new IllegalArgumentException(
                    "sender must be 1-" + MAX_SENDER_LENGTH + " characters");
        }
        this.senderBytes = Utf8.encodedLength(sender);
        this.payload = owned
                ? Objects.requireNonNull(payload, "payload")
                : Objects.requireNonNull(payload, "payload").clone();
        this.expectsReply = expectsReply;
    }

    public long id() {
        return id;
    }

    /** True for an ask; such a message is never copied into a replicated mailbox. */
    public boolean expectsReply() {
        return expectsReply;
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
