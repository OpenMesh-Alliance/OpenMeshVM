package org.openmesh.vm.store;

/**
 * How a read is satisfied.
 *
 * <ul>
 *   <li>{@link #LOCAL} — serve from the local ready replica (the default).</li>
 *   <li>{@link #ONE} — forward to the first ready replica in hash order.</li>
 *   <li>{@link #MERGED} — query every reachable ready replica and merge their states.</li>
 * </ul>
 *
 * <p>The single-node backend has no forwarding or merging, so all three modes behave like
 * {@code LOCAL} there; the distinction matters once a key has more than one replica.</p>
 */
public enum ReadMode {
    LOCAL,
    ONE,
    MERGED,
}
