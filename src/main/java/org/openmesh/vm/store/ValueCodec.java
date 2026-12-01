package org.openmesh.vm.store;

/**
 * Encodes a value of type {@code V} to an opaque byte array and decodes it back.
 *
 * <p>A codec must round-trip: {@code decode(encode(v))} equals {@code v}. The encoded bytes are
 * opaque to the store, which never inspects them; the caller is responsible for enforcing
 * {@code maxValueBytes}. Implementations reject {@code null} inputs.</p>
 *
 * @param <V> the value type
 */
public interface ValueCodec<V> {

    /**
     * Encodes {@code value} to an opaque byte array.
     *
     * @param value the value to encode
     * @return the encoded bytes
     * @throws NullPointerException if {@code value} is {@code null}
     */
    byte[] encode(V value);

    /**
     * Decodes bytes previously produced by {@link #encode} back into a value.
     *
     * @param bytes the encoded bytes
     * @return the decoded value
     * @throws NullPointerException if {@code bytes} is {@code null}
     * @throws IllegalArgumentException if {@code bytes} is not a valid encoding
     */
    V decode(byte[] bytes);
}
