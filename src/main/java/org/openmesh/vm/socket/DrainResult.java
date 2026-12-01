package org.openmesh.vm.socket;

/**
 * Outcome of {@link SocketServer#stop(java.time.Duration)}.
 *
 * @param finished     true when every connection ended before the deadline
 * @param cut          connections closed at the deadline
 * @param stuckThreads handler threads that were still alive when {@code stop} returned
 */
public record DrainResult(boolean finished, int cut, int stuckThreads) {
}
