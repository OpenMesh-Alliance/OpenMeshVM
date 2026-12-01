package org.openmesh.vm.store;

import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import org.openmesh.vm.transport.WireMessage;

/**
 * Internal seam between the store collaborator and the node that owns it.
 *
 * <p>This interface is <strong>internal</strong>: it exists so {@link Store} can be constructed
 * and tested without reaching into {@code OpenMeshNode} (which lives in
 * {@code org.openmesh.vm.runtime}) and without the node depending on store internals. The only
 * production implementation is the anonymous adapter {@code OpenMeshNode} builds over its own
 * {@code peerIds}/{@code alive}/{@code dead}/{@code send}/{@code storeTimer}; no other
 * implementation should exist.</p>
 *
 * <p>The store never polls membership itself. It reads the live/dead views through
 * {@link #alivePeers()} and {@link #deadPeers()} when the node feeds it a membership event
 * ({@link Store#onHeartbeat(String)}, {@link Store#onLeave(String)},
 * {@link Store#onPeerDisconnected(String)}), and it sends through {@link #send(String, WireMessage)}.
 * Its maintenance task (the hello deadline in Task 11; anti-entropy and hint replay later) runs on
 * the node-owned {@link #maintenanceScheduler()}, which the store must never shut down.</p>
 */
public interface NodeServices {

    /** Stable id of the node that owns the store. */
    String selfId();

    /** The statically configured peer ids (the node's full peer list). */
    Set<String> configuredPeers();

    /** The node's current live peer set (heartbeats inside the failure timeout). */
    Set<String> alivePeers();

    /** The node's current dead peer set, which the store must not contradict. */
    Set<String> deadPeers();

    /** Sends one frame to {@code peer} through the node's shared transport. */
    boolean send(String peer, WireMessage message);

    /** The node-owned daemon scheduler for store maintenance tasks. Never shut this down. */
    ScheduledExecutorService maintenanceScheduler();
}
