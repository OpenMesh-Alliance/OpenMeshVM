package org.openmesh.vm.api;

/** The actor rejected or failed the ask. The code is bounded and safe to log. */
public final class ActorFailedException extends RuntimeException {

    private final String code;

    public ActorFailedException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
