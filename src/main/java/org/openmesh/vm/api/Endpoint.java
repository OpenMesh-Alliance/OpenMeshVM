package org.openmesh.vm.api;

/** A node-local push sink. Returning false means the sink refused the payload. */
@FunctionalInterface
public interface Endpoint {

    boolean deliver(byte[] payload);
}
