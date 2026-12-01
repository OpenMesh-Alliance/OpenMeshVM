package org.openmesh.vm.store;

/**
 * The CRDT type stored in an entry's type envelope. The numeric id is the stable wire value and
 * must not change once assigned.
 */
enum CrdtType {

    BYTES(1),
    COUNTER(2),
    SET(3),
    MAP(4),
    LIST(5);

    private final int id;

    CrdtType(int id) {
        this.id = id;
    }

    /** Returns the stable wire id of this type. */
    int id() {
        return id;
    }

    /** Resolves a wire id, rejecting ids this version does not know. */
    static CrdtType of(int id) {
        for (CrdtType type : values()) {
            if (type.id == id) {
                return type;
            }
        }
        throw new IllegalArgumentException("unknown CRDT type id: " + id);
    }
}
