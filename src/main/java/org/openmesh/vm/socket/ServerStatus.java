package org.openmesh.vm.socket;

/** Lifecycle state of a {@link SocketServer}. */
public enum ServerStatus {
    NEW,
    RUNNING,
    SUSPENDED,
    STOPPING,
    STOPPED
}
