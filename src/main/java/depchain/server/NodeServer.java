package depchain.server;

import depchain.blockchain.BlockchainService;
import depchain.consensus.hotstuff.HotStuffNode;

/**
 * Bootstrap class for a blockchain member node.
 *
 * Responsible for wiring:
 * - configuration
 * - network stack
 * - consensus (HotStuffNode)
 * - blockchain service
 */
public class NodeServer {

    private final HotStuffNode hotStuffNode;
    private final BlockchainService blockchainService;

    public NodeServer(HotStuffNode hotStuffNode, BlockchainService blockchainService) {
        this.hotStuffNode = hotStuffNode;
        this.blockchainService = blockchainService;
    }

    public void start() {
        // TODO: bootstrap configuration, network, failure detector, consensus, and service.
        hotStuffNode.init();
    }
}

