package org.openmesh.vm.store;

/**
 * Thrown when the store rejects a local write because it would exceed its capacity.
 *
 * <p>Capacity covers both the off-heap memory budget and the key-count limit. Expired and
 * old-generation entries may be reclaimed first; once a hard ceiling is reached, new local
 * writes fail this way rather than evicting live data.</p>
 */
public final class StoreFullException extends StoreException {

    /**
     * Creates a capacity failure with the given message.
     *
     * @param message a clear, bounded description of the failure
     */
    public StoreFullException(String message) {
        super(message);
    }

    /**
     * Creates a capacity failure with the given message and cause.
     *
     * @param message a clear, bounded description of the failure
     * @param cause the underlying failure, or {@code null}
     */
    public StoreFullException(String message, Throwable cause) {
        super(message, cause);
    }
}
