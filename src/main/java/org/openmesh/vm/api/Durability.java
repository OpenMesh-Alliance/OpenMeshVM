package org.openmesh.vm.api;

/** How long an ask waits before it returns. */
public enum Durability {
    /** Return as soon as the reply is produced. */
    NONE,
    /** Return only after the replica acknowledged the state that produced the reply. */
    REPLICA_ACK
}
