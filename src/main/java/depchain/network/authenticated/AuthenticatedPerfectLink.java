package depchain.network.authenticated;

import depchain.config.NodeInfo;

/**
 * Abstraction for Authenticated Perfect Links (Step 2).
 *
 * This should:
 * - build on top of Stubborn Links,
 * - verify signatures and sender identities,
 * - avoid delivering duplicates.
 *
 * Only the interface is defined here; implementation is left for later.
 */
public interface AuthenticatedPerfectLink {

    void send(NodeInfo destination, byte[] payload);

    interface Listener {
        void onReceive(NodeInfo source, byte[] payload);
    }
}

