package depchain.network;

import depchain.config.NodeInfo;

/**
 * Abstraction for sending consensus messages. Used by HotStuffNode so that
 * a multiplexer (heartbeat vs consensus) can prefix message types on the wire.
 */
public interface ConsensusNetwork {

    void send(NodeInfo destination, byte[] payload);
}
