package org.openmesh.vm.store;

/**
 * Thrown when a store operation cannot reach the required number of replicas.
 *
 * <p>On the single-node backend, {@code awaitReplication} with more than one replica fails this
 * way immediately; on a cluster (a later task) it is thrown when no ready replica is reachable
 * for a required key.</p>
 */
public final class StoreUnavailableException extends StoreException {

    /**
     * Creates an unavailable failure with the given message.
     *
     * @param message a clear, bounded description of the failure
     */
    public StoreUnavailableException(String message) {
        super(message);
    }

    /**
     * Creates an unavailable failure with the given message and cause.
     *
     * @param message a clear, bounded description of the failure
     * @param cause the underlying failure, or {@code null}
     */
    public StoreUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
