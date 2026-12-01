package org.openmesh.vm.store;

/**
 * Thrown when a collection write would exceed the fixed per-bucket index cap.
 *
 * <p>The collection index is a fixed set of OR-Set buckets; a collection that grows beyond the
 * configured per-bucket cap is rejected with this exception rather than degrading. Adaptive
 * bucket splitting is a later version.</p>
 */
public final class CollectionTooLargeException extends StoreException {

    /**
     * Creates a collection-size failure with the given message.
     *
     * @param message a clear, bounded description of the failure
     */
    public CollectionTooLargeException(String message) {
        super(message);
    }

    /**
     * Creates a collection-size failure with the given message and cause.
     *
     * @param message a clear, bounded description of the failure
     * @param cause the underlying failure, or {@code null}
     */
    public CollectionTooLargeException(String message, Throwable cause) {
        super(message, cause);
    }
}
