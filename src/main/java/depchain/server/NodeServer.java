package depchain.server;

import depchain.blockchain.BlockchainService;
import depchain.blockchain.InMemoryBlockchainService;
import depchain.config.SystemConfig;
import depchain.consensus.hotstuff.HotStuffNode;
import depchain.crypto.CryptoProvider;
import depchain.failure.FailureDetector;
import depchain.failure.SimpleTimeoutFailureDetector;
import depchain.network.AplMultiplexer;
import depchain.network.authenticated.BasicAuthenticatedPerfectLink;
import depchain.network.fairloss.BasicFairLossLink;
import depchain.network.stubborn.BasicStubbornLink;
import depchain.network.stubborn.StubbornLink;

import java.net.SocketException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Bootstrap for a blockchain member: FairLoss → Stubborn → APL → Multiplexer (consensus + heartbeat) → HotStuff + FD.
 * Step 4: SimpleTimeoutFailureDetector integrated; when leader is suspected, HotStuff advances view.
 */
public class NodeServer {

    private static final long FD_HEARTBEAT_MS = 500;
    private static final long FD_TIMEOUT_MS = 2_000;

    private final SystemConfig config;
    private final CryptoProvider cryptoProvider;
    private BlockchainService blockchainService;
    private HotStuffNode hotStuffNode;
    private BasicFairLossLink fairLossLink;
    private FailureDetector failureDetector;
    private final int test;

    public NodeServer(SystemConfig config, CryptoProvider cryptoProvider, int test) {
        this.config = config;
        this.cryptoProvider = cryptoProvider;
        this.test = test;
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

        AplMultiplexer multiplexer = new AplMultiplexer(config);
        BasicAuthenticatedPerfectLink apl = new BasicAuthenticatedPerfectLink(config, cryptoProvider, stubbornLink, multiplexer);
        multiplexer.setApl(apl);
        stubListenerRef.set(apl);

        AtomicReference<HotStuffNode> nodeRef = new AtomicReference<>();
        SimpleTimeoutFailureDetector fd = new SimpleTimeoutFailureDetector(config, multiplexer, FD_HEARTBEAT_MS, FD_TIMEOUT_MS);
        failureDetector = fd;
        hotStuffNode = new HotStuffNode(config, multiplexer, cryptoProvider,
                v -> service.onDecide(v != null ? v.toString() : ""), fd, test);
        nodeRef.set(hotStuffNode);
        multiplexer.setConsensusListener(hotStuffNode);
        multiplexer.setHeartbeatReceiver(fd);

        service.setProposer(hotStuffNode::propose);
        this.blockchainService = service;

        hotStuffNode.init();
        failureDetector.start();
    }

    public HotStuffNode getHotStuffNode() {
        return hotStuffNode;
    }

    public BlockchainService getBlockchainService() {
        return blockchainService;
    }

    public FailureDetector getFailureDetector() {
        return failureDetector;
    }

    public void shutdown() {
        if (failureDetector != null) {
            failureDetector.stop();
        }
        if (fairLossLink != null) {
            fairLossLink.shutdown();
        }
    }
}
