package depchain.server;

import depchain.blockchain.BlockchainService;
import depchain.blockchain.InMemoryBlockchainService;
import depchain.config.SystemConfig;
import depchain.consensus.hotstuff.HotStuffNode;
import depchain.crypto.CryptoProvider;
import depchain.network.authenticated.BasicAuthenticatedPerfectLink;
import depchain.network.fairloss.BasicFairLossLink;
import depchain.network.stubborn.BasicStubbornLink;
import depchain.network.stubborn.StubbornLink;

import java.net.SocketException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Bootstrap for a blockchain member: builds config → FairLoss → Stubborn → APL → HotStuff → BlockchainService.
 */
public class NodeServer {

    private final SystemConfig config;
    private final CryptoProvider cryptoProvider;
    private BlockchainService blockchainService;
    private HotStuffNode hotStuffNode;
    private BasicFairLossLink fairLossLink;

    public NodeServer(SystemConfig config, CryptoProvider cryptoProvider) {
        this.config = config;
        this.cryptoProvider = cryptoProvider;
    }

    public void start() throws SocketException {
        InMemoryBlockchainService service = new InMemoryBlockchainService();

        AtomicReference<BasicStubbornLink> stubRef = new AtomicReference<>();
        fairLossLink = new BasicFairLossLink(config, (src, payload) -> {
            BasicStubbornLink s = stubRef.get();
            if (s != null) s.onReceive(src, payload);
        });

        AtomicReference<StubbornLink.Listener> stubListenerRef = new AtomicReference<>();
        BasicStubbornLink stubbornLink = new BasicStubbornLink(fairLossLink, (src, payload) -> {
            StubbornLink.Listener l = stubListenerRef.get();
            if (l != null) l.onReceive(src, payload);
        }, 3, 500);
        stubRef.set(stubbornLink);

        AtomicReference<HotStuffNode> nodeRef = new AtomicReference<>();
        BasicAuthenticatedPerfectLink apl = new BasicAuthenticatedPerfectLink(config, cryptoProvider, stubbornLink,
                (src, payload) -> {
                    HotStuffNode n = nodeRef.get();
                    if (n != null) n.onReceive(src, payload);
                });
        stubListenerRef.set(apl);

        hotStuffNode = new HotStuffNode(config, apl, v -> service.onDecide(v != null ? v.toString() : ""));
        nodeRef.set(hotStuffNode);

        service.setProposer(hotStuffNode::propose);
        this.blockchainService = service;

        hotStuffNode.init();
    }

    public HotStuffNode getHotStuffNode() {
        return hotStuffNode;
    }

    public BlockchainService getBlockchainService() {
        return blockchainService;
    }

    public void shutdown() {
        if (fairLossLink != null) {
            fairLossLink.shutdown();
        }
    }
}
