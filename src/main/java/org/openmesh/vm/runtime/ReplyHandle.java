package org.openmesh.vm.runtime;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.openmesh.vm.api.Reply;

/** One-shot reply for a single ask; a second answer is a programming error. */
final class ReplyHandle implements Reply {

    private final ReplySink sink;
    private final long messageId;
    private final String sender;
    private final AtomicBoolean answered = new AtomicBoolean();
    private final AtomicBoolean flushed = new AtomicBoolean();
    private volatile byte[] payload;
    private volatile String error;

    ReplyHandle(ReplySink sink, long messageId, String sender) {
        this.sink = Objects.requireNonNull(sink, "sink");
        this.messageId = messageId;
        this.sender = Objects.requireNonNull(sender, "sender");
    }

    @Override
    public void send(byte[] payload) {
        answer(Objects.requireNonNull(payload, "payload"), null);
    }

    @Override
    public void fail(String code) {
        answer(new byte[0], bounded(code));
    }

    private void answer(byte[] payload, String error) {
        if (!answered.compareAndSet(false, true)) {
            throw new IllegalStateException("ask " + messageId + " was already answered");
        }
        this.payload = payload;
        this.error = error;
    }

    /** Delivers the buffered answer after the actor's state lock has been released. */
    void flush() {
        if (answered.get() && flushed.compareAndSet(false, true)) {
            sink.deliver(messageId, sender, payload, error);
        }
    }

    private static String bounded(String code) {
        if (code == null || code.isBlank()) {
            return "failed";
        }
        StringBuilder safe = new StringBuilder(Math.min(32, code.length()));
        for (int i = 0; i < code.length() && safe.length() < 32; i++) {
            char c = code.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_';
            safe.append(allowed ? c : '_');
        }
        return safe.isEmpty() ? "failed" : safe.toString();
    }
}
