package org.openmesh.vm.api;

import java.util.Objects;

/**
 * Cluster-wide actor identity. Must be unique and stable across nodes.
 *
 * <p>Ids are 1-255 characters and may contain ASCII letters, digits, {@code -}, {@code _},
 * {@code .}, and {@code :}. Unsupported characters are rejected at construction.</p>
 */
public record ActorId(String value) implements Comparable<ActorId> {

    public ActorId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("actor id must not be blank");
        }
        if (value.length() > 255) {
            throw new IllegalArgumentException("actor id must be at most 255 characters");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == ':';
            if (!allowed) {
                throw new IllegalArgumentException(
                        "actor id contains unsupported character: '" + c + "'");
            }
        }
    }

    public static ActorId of(String value) {
        return new ActorId(value);
    }

    @Override
    public int compareTo(ActorId other) {
        return value.compareTo(other.value);
    }

    @Override
    public String toString() {
        return value;
    }
}
