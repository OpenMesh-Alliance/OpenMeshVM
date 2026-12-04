package org.openmesh.vm.api;

/** The one-shot answer to an ask. A second call throws {@link IllegalStateException}. */
public interface Reply {

    /** Sends the successful reply payload. */
    void send(byte[] payload);

    /** Fails the ask with a bounded error code (for example {@code invalid}). */
    void fail(String code);
}
