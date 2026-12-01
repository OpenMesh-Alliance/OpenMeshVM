package org.openmesh.vm.store;

/**
 * Encodes a key of type {@code K} to an opaque byte array and decodes it back.
 *
 * <p>A codec must round-trip: {@code decode(encode(k))} equals {@code k}. The encoded bytes are
 * the key's stable identity in the store; the caller is responsible for enforcing
 * {@code maxValueBytes}. Implementations reject {@code null} inputs.</p>
 *
 * @param <K> the key type
 */
public interface KeyCodec<K> {

    /**
     * Encodes {@code key} to an opaque byte array.
     *
     * @param key the key to encode
     * @return the encoded bytes
     * @throws NullPointerException if {@code key} is {@code null}
     */
    byte[] encode(K key);

    /**
     * Decodes bytes previously produced by {@link #encode} back into a key.
     *
     * @param bytes the encoded bytes
     * @return the decoded key
     * @throws NullPointerException if {@code bytes} is {@code null}
     * @throws IllegalArgumentException if {@code bytes} is not a valid encoding
     */
    K decode(byte[] bytes);
}
