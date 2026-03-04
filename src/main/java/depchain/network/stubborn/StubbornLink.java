package depchain.network.stubborn;

import depchain.config.NodeInfo;

/**
 * Stubborn link abstraction that repeatedly resends messages until
 * they are acknowledged or a stopping condition is met.
 *
 * Built on top of a FairLossLink.
 */
public interface StubbornLink {

    void send(NodeInfo destination, byte[] payload);

    interface Listener {
        void onReceive(NodeInfo source, byte[] payload);
    }
}

