package org.openmesh.vm.runtime;

/**
 * A remote health probe got no answer before the caller's deadline.
 *
 * <p>Unlike an unreachable peer (which yields {@code Optional.empty()}), this exception means the
 * peer was sent the request but stayed silent. The outcome is unknown: it may have observed the
 * probe and failed to reply.</p>
 */
public final class HealthTimeoutException extends RuntimeException {

    public HealthTimeoutException(String message) {
        super(message);
    }

    public HealthTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
