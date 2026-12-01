package org.openmesh.vm.socket;

import java.net.InetSocketAddress;

/** Where a server is listening. */
public record ListenerInfo(InetSocketAddress address) {
}
