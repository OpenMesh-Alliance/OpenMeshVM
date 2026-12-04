package org.openmesh.vm.api;

/** Local backpressure signal for a tell; it is not a delivery guarantee. */
public enum TellOutcome {
    /** Accepted for local enqueue or cross-node routing. */
    QUEUED,
    /** Rejected because the actor's mailbox or the pending-tell queue is full. */
    MAILBOX_FULL,
    /** The directory does not know the actor. */
    UNKNOWN_ACTOR
}
