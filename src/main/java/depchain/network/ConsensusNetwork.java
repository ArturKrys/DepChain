package depchain.network;

import depchain.config.NodeInfo;

public interface ConsensusNetwork {
    public void deliver(NodeInfo src, byte[] payload);
    public void send(int srcId, byte[] data);
}
