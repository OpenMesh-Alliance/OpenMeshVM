package org.openmesh.vm.store;

/**
 * Thrown when an operation targets a key whose CRDT type does not match the operation.
 *
 * <p>Each key has an immutable type while live: {@code put}/{@code get}/{@code delete} operate
 * on {@code BYTES}, {@code incr} on {@code COUNTER}, and {@code add}/{@code removeMember}/
 * {@code members} on {@code SET}. Using the wrong operation on a live key of another type throws
 * this exception. A tombstoned key may be recreated with a new type, which is an LWW type
 * change, not a conflict.</p>
 */
public final class TypeMismatchException extends StoreException {

    /**
     * Creates a type-mismatch failure with the given message.
     *
     * @param message a clear, bounded description of the failure
     */
    public TypeMismatchException(String message) {
        super(message);
    }

    /**
     * Creates a type-mismatch failure with the given message and cause.
     *
     * @param message a clear, bounded description of the failure
     * @param cause the underlying failure, or {@code null}
     */
    public TypeMismatchException(String message, Throwable cause) {
        super(message, cause);
    }
}
