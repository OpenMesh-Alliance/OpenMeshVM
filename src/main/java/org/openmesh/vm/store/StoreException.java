package org.openmesh.vm.store;

/**
 * Base class for every store failure.
 *
 * <p>A store operation can fail for one of a small set of reasons, each with its own final
 * subclass: {@link StoreUnavailableException}, {@link StoreFullException},
 * {@link TypeMismatchException}, and {@link CollectionTooLargeException}. This base class is
 * public so callers can catch all store failures in one place, but it is not thrown directly;
 * one of the concrete subclasses is.</p>
 *
 * <p>Messages are short, descriptive, and bounded: keys are rendered quoted and truncated and
 * no user bytes are embedded raw.</p>
 */
public class StoreException extends RuntimeException {

    /**
     * Creates a store failure with the given message.
     *
     * @param message a clear, bounded description of the failure
     */
    public StoreException(String message) {
        super(message);
    }

    /**
     * Creates a store failure with the given message and cause.
     *
     * @param message a clear, bounded description of the failure
     * @param cause the underlying failure, or {@code null}
     */
    public StoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
