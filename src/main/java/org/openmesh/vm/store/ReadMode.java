package org.openmesh.vm.store;

/**
 * How a read is satisfied.
 *
 * <ul>
 *   <li>{@link #LOCAL} — serve from the local ready replica; a non-replica falls back to
 *       {@link #ONE} (the default).</li>
 *   <li>{@link #ONE} — forward to the first ready replica in hash order.</li>
 *   <li>{@link #MERGED} — query every reachable ready replica and merge their states.</li>
 * </ul>
 *
 * <p>The single-node backend has no forwarding or merging, so all three modes behave like
 * {@code LOCAL} there; the distinction matters once a key has more than one replica.</p>
 *
 * <p>The numeric {@link #id()} is the stable wire value carried by {@code StoreRead} and
 * {@code StoreReadBatch} frames and must not change once assigned.</p>
 */
public enum ReadMode {

    LOCAL(1),
    ONE(2),
    MERGED(3);

    private final int id;

    ReadMode(int id) {
        this.id = id;
    }

    /** Returns the stable wire id of this read mode. */
    public int id() {
        return id;
    }

    /** Resolves a wire id, rejecting ids this version does not know. */
    public static ReadMode of(int id) {
        for (ReadMode mode : values()) {
            if (mode.id == id) {
                return mode;
            }
        }
        throw new IllegalArgumentException("unknown read mode id: " + id);
    }
}
