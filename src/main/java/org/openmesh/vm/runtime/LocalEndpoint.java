package org.openmesh.vm.runtime;

import java.util.concurrent.atomic.AtomicBoolean;

/** Handle for one node-local push endpoint. Closing it is idempotent. */
public final class LocalEndpoint implements AutoCloseable {

    private final OpenMeshNode node;
    private final long id;
    private final AtomicBoolean closed = new AtomicBoolean();

    LocalEndpoint(OpenMeshNode node, long id) {
        this.node = node;
        this.id = id;
    }

    public long id() {
        return id;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            node.closeEndpoint(id);
        }
    }
}
