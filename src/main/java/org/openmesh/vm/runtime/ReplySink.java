package org.openmesh.vm.runtime;

/** Delivers one ask answer back to its requester. */
@FunctionalInterface
interface ReplySink {

    void deliver(long messageId, String sender, byte[] payload, String error);
}
