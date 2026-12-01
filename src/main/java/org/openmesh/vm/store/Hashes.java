package org.openmesh.vm.store;

import java.util.Objects;

/**
 * Stable 64-bit hashing used for shard selection and rendezvous placement.
 *
 * <p>FNV-1a 64 over the bytes, followed by a final avalanche mix, so small inputs and inputs
 * with common prefixes spread well. The result is an ordinary (possibly negative) {@code long};
 * callers map it onto a non-negative range with {@link Math#floorMod(long, int)} or an
 * equivalent unsigned modulo.</p>
 */
final class Hashes {

    private static final long FNV_OFFSET_BASIS = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    private Hashes() {
    }

    static long hash64(byte[] data) {
        Objects.requireNonNull(data, "data");
        long hash = FNV_OFFSET_BASIS;
        for (byte value : data) {
            hash ^= value & 0xffL;
            hash *= FNV_PRIME;
        }
        hash ^= hash >>> 33;
        hash *= 0xff51afd7ed558ccdL;
        hash ^= hash >>> 33;
        hash *= 0xc4ceb9fe1a85ec53L;
        hash ^= hash >>> 33;
        return hash;
    }
}
