package org.openmesh.vm.api;

/** A successful ask reply together with the owner that produced it. */
public record AskResult(byte[] payload, String ownerNode, long epoch) {
}
