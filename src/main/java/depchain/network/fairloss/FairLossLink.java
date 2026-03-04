package depchain.network.fairloss;

import depchain.config.NodeInfo;

/**
 * Fair-loss link abstraction built on top of UDP.
 *
 * This layer may drop, delay, or reorder messages, but does not create
 * or alter them.
 */
public interface FairLossLink {

    void send(NodeInfo destination, byte[] payload);

    interface Listener {
        void onReceive(NodeInfo source, byte[] payload);
    }
}

