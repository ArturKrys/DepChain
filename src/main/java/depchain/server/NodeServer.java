package depchain.server;

import java.io.IOException;

import java.net.SocketException;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import depchain.blockchain.BlockchainService;
import depchain.blockchain.InMemoryBlockchainService;
import depchain.config.SystemConfig;

import depchain.hotstuff.ClientRequest;
import depchain.hotstuff.HotStuffNode;

import depchain.failure.SimpleTimeoutFailureDetector;

import depchain.network.authenticated.AuthenticatedPerfectLink;
import depchain.network.authenticated.AuthenticatedPerfectLinkMultiplexer;
import depchain.network.ConsensusNetwork;
import depchain.network.NetworkController;

import depchain.util.Log;

public class NodeServer {
    private static final Log log = new Log(NodeServer.class, true);

    private static final long FD_HEARTBEAT_MS = 500;
    private static final long FD_TIMEOUT_MS = 2000;

    private final SystemConfig config;
    private NetworkController controller;
    private BlockchainService blockchainService;
    private HotStuffNode hotStuffNode;
    private AuthenticatedPerfectLink authenticatedPerfectLink;
    private SimpleTimeoutFailureDetector failureDetector;
    private ClientRequestHandler clientRequestHandler;
    private Thread hotStuffThread;
    private final AtomicInteger requestCounter = new AtomicInteger(0);

    public NodeServer(SystemConfig config) {
        this.config = config;
    }

    /** Optional. When set, the server uses a simulated fair-loss link (drop/delay) for tests. */
    public void setNetworkSimulator(NetworkController controller) {
        this.controller = controller;
    }

    public void start() throws SocketException, IOException {
        if (this.controller != null) {
            log.warn("NetworkController simulation is currently ignored in NodeServer startup; using normal network stack.");
        }

        this.blockchainService = new InMemoryBlockchainService();

        AtomicReference<AuthenticatedPerfectLinkMultiplexer> muxRef = new AtomicReference<>();
        AtomicReference<HotStuffNode> hotStuffRef = new AtomicReference<>();
        AtomicReference<SimpleTimeoutFailureDetector> fdRef = new AtomicReference<>();

        ConsensusNetwork consensusNetwork = new ConsensusNetwork() {
            @Override
            public void deliver(depchain.config.NodeInfo src, byte[] payload) {
                // log.debug(config.getId(), "RECEIVED");
                if (payload == null || payload.length == 0) {
                    return;
                }
                
                if (payload[0] == AuthenticatedPerfectLinkMultiplexer.HEARTBEAT) {
                    SimpleTimeoutFailureDetector fd = fdRef.get();
                    if (fd != null) {
                        fd.onHeartbeatFrom(src.getId());
                    }
                    return;
                }
                
                HotStuffNode hs = hotStuffRef.get();
                log.debug(config.getId(), "RECEIVED");
                if (hs != null) {
                    hs.deliver(src, payload);
                }
            }

            @Override
            public void send(int destId, byte[] data) {
                AuthenticatedPerfectLinkMultiplexer mux = muxRef.get();
                if (mux != null) {
                    mux.send(destId, data);
                }
            }
        };

        this.authenticatedPerfectLink = new AuthenticatedPerfectLink(
                config.getId(),
                config.getNode().getAddress(),
                config,
                consensusNetwork);

        AuthenticatedPerfectLinkMultiplexer multiplexer = this.authenticatedPerfectLink.getMultiplexer();
        muxRef.set(multiplexer);

        this.failureDetector = new SimpleTimeoutFailureDetector(config, multiplexer, FD_HEARTBEAT_MS, FD_TIMEOUT_MS);
        fdRef.set(this.failureDetector);

        this.hotStuffNode = new HotStuffNode(config, consensusNetwork, decided -> {
            if (decided instanceof ClientRequest decidedReq) {
                String decidedValue = decidedReq.value;
                this.blockchainService.onDecide(decidedValue);
                if (this.clientRequestHandler != null) {
                    this.clientRequestHandler.onDecide(decidedValue);
                }
            }
        }, this.failureDetector);
        hotStuffRef.set(this.hotStuffNode);

        ((InMemoryBlockchainService) this.blockchainService).setProposer(value -> {
            try {
                int reqId = requestCounter.incrementAndGet();
                ClientRequest req = new ClientRequest(config.getId(), reqId, value, new byte[0]);
                this.hotStuffNode.deliverClientRequest(config.getNode(), req.serialize());
            } catch (Exception e) {
                log.error(config.getId(), "Failed to enqueue client request", e);
            }
        });

        int clientPort = config.getNode().getAddress().getPort() + ClientRequestHandler.CLIENT_PORT_OFFSET;
        this.clientRequestHandler = new ClientRequestHandler(clientPort, this.blockchainService);
        this.clientRequestHandler.start();

        this.failureDetector.start();

        this.hotStuffThread = new Thread(this.hotStuffNode::run, "hotstuff-node-" + config.getId());
        this.hotStuffThread.setDaemon(true);
        this.hotStuffThread.start();

    }

    public HotStuffNode getHotStuffNode() {
        return hotStuffNode;
    }

    public BlockchainService getBlockchainService() {
        return blockchainService;
    }

    public SimpleTimeoutFailureDetector getFailureDetector() {
        return failureDetector;
    }

    public void shutdown() {
        if (clientRequestHandler != null) {
            clientRequestHandler.stop();
        }
        if (failureDetector != null) {
            failureDetector.stop();
        }
        if (authenticatedPerfectLink != null) {
            authenticatedPerfectLink.shutdown();
        }
    }
}
