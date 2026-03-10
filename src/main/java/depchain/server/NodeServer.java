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
import depchain.network.fairloss.SimulatedFairLossLink;
import depchain.network.stubborn.BasicStubbornLink;
import depchain.network.stubborn.StubbornLink;
import depchain.simulator.NetworkSimulator;

import java.io.IOException;
import java.net.SocketException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Bootstrap for a blockchain member: FairLoss → Stubborn → APL → Multiplexer (consensus + heartbeat) → HotStuff + FD.
 * SimpleTimeoutFailureDetector integrated; when leader is suspected, HotStuff advances view.
 */
public class NodeServer {

    private static final long FD_HEARTBEAT_MS = 500;
    private static final long FD_TIMEOUT_MS = 2_000;

    private final SystemConfig config;
    private final CryptoProvider cryptoProvider;
    private NetworkSimulator networkSimulator;
    private BlockchainService blockchainService;
    private HotStuffNode hotStuffNode;
    /** Link to shutdown: either BasicFairLossLink or SimulatedFairLossLink. */
    private Object linkToShutdown;
    private FailureDetector failureDetector;
    private ClientRequestHandler clientRequestHandler;

    public NodeServer(SystemConfig config, CryptoProvider cryptoProvider) {
        this.config = config;
        this.cryptoProvider = cryptoProvider;
    }

    /** Optional. When set, the server uses a simulated fair-loss link (drop/delay) for tests. */
    public void setNetworkSimulator(NetworkSimulator networkSimulator) {
        this.networkSimulator = networkSimulator;
    }

    public void start() throws SocketException, IOException {
        InMemoryBlockchainService service = new InMemoryBlockchainService();

        int clientPort = config.getLocalNode().getAddress().getPort() + ClientRequestHandler.CLIENT_PORT_OFFSET;
        clientRequestHandler = new ClientRequestHandler(clientPort, service);

        AtomicReference<BasicStubbornLink> stubRef = new AtomicReference<>();
        BasicFairLossLink basicFairLossLink = new BasicFairLossLink(config, (src, payload) -> {
            BasicStubbornLink s = stubRef.get();
            if (s != null) s.onReceive(src, payload);
        });

        depchain.network.fairloss.FairLossLink linkForStubborn = basicFairLossLink;
        if (networkSimulator != null) {
            SimulatedFairLossLink simulated = new SimulatedFairLossLink(
                    basicFairLossLink, networkSimulator, config.getLocalNode().getId());
            linkForStubborn = simulated;
            linkToShutdown = simulated;
        } else {
            linkToShutdown = basicFairLossLink;
        }

        AtomicReference<StubbornLink.Listener> stubListenerRef = new AtomicReference<>();
        BasicStubbornLink stubbornLink = new BasicStubbornLink(linkForStubborn, (src, payload) -> {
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
                v -> {
                    String val = v != null ? v.toString() : "";
                    service.onDecide(val);
                    clientRequestHandler.onDecide(val);
                }, fd);
        nodeRef.set(hotStuffNode);
        multiplexer.setConsensusListener(hotStuffNode);
        multiplexer.setHeartbeatReceiver(fd);

        service.setProposer(hotStuffNode::propose);
        this.blockchainService = service;

        hotStuffNode.init();
        failureDetector.start();
        clientRequestHandler.start();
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
        if (clientRequestHandler != null) {
            clientRequestHandler.stop();
        }
        if (failureDetector != null) {
            failureDetector.stop();
        }
        if (linkToShutdown != null) {
            if (linkToShutdown instanceof SimulatedFairLossLink) {
                ((SimulatedFairLossLink) linkToShutdown).shutdown();
            } else if (linkToShutdown instanceof BasicFairLossLink) {
                ((BasicFairLossLink) linkToShutdown).shutdown();
            }
        }
    }
}
