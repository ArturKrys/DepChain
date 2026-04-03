package depchain.server;

import java.io.IOException;

import java.net.InetSocketAddress;
import java.net.SocketException;
import java.security.PublicKey;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import depchain.blockchain.BlockchainService;
import depchain.blockchain.EvmBlockchainService;
import depchain.blockchain.GenesisLoader;
import depchain.blockchain.GenesisState;
import depchain.blockchain.InMemoryBlockchainService;
import depchain.config.NodeInfo;
import depchain.config.SystemConfig;
import depchain.crypto.CryptoProvider;
import depchain.crypto.JavaCryptoProvider;
import depchain.tx.TransactionValidator;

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
        final EvmBlockchainService evmServiceRef;
        /*
         * Cluster deployments (cluster-config.json with client keys) use the full Stage 2 EVM service.
         * In-process demos and HotStuff JUnit tests use SystemConfig.createDemoConfigsWithKeys() with no
         * clients — keep the lightweight append-only service so nodes start quickly and consensus tests
         * do not time out while each node runs Besu genesis IST deploy sequentially.
         */
        if (config.getClients().isEmpty()) {
            this.blockchainService = new InMemoryBlockchainService();
            evmServiceRef = null;
            log.info(config.getId(), "Using in-memory blockchain (no registered clients).");
        } else {
            EvmBlockchainService evmService = new EvmBlockchainService();
            try {
                GenesisState genesis = GenesisLoader.loadDefault();
                evmService.initFromGenesis(genesis);
                log.info(config.getId(), "Genesis initialised (blockHeight={})", genesis.getBlockHeight());
            } catch (Exception e) {
                log.warn(config.getId(), "Genesis init failed ({}); node starts without genesis state", e.getMessage());
            }

            Map<String, PublicKey> addrToKey = new HashMap<>();
            for (NodeInfo client : config.getClients()) {
                PublicKey pk = client.getPublicKey();
                if (pk != null) {
                    String addr = GenesisLoader.deriveAddress(pk);
                    addrToKey.put(addr, pk);
                    log.info(config.getId(), "Registered client address: {}", addr);
                }
            }

            CryptoProvider crypto = new JavaCryptoProvider();
            evmService.setValidator(new TransactionValidator(crypto, addrToKey::get, evmService));
            this.blockchainService = evmService;
            evmServiceRef = evmService;
        }

        AtomicReference<AuthenticatedPerfectLinkMultiplexer> muxRef = new AtomicReference<>();
        AtomicReference<HotStuffNode> hotStuffRef = new AtomicReference<>();
        AtomicReference<SimpleTimeoutFailureDetector> fdRef = new AtomicReference<>();

        ConsensusNetwork consensusNetwork = new ConsensusNetwork() {
            @Override
            public void deliver(depchain.config.NodeInfo src, byte[] payload) {
                if (payload == null || payload.length == 0) {
                    return;
                }
                // Note: heartbeat packets are dispatched by the multiplexer directly to
                // SimpleTimeoutFailureDetector.onHeartbeatFrom() and never reach this
                // callback. Do NOT inspect payload[0] for HEARTBEAT here — HotStuff
                // NORMAL messages also start with byte 0 and would be dropped wrongly.
                HotStuffNode hs = hotStuffRef.get();
                log.debug(config.getId(), "RECEIVED consensus msg from node {}", src.getId());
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

        // Wire in the NetworkController (if set) so drop/delay rules apply at the FairLossLink level.
        if (this.controller != null) {
            Map<InetSocketAddress, Integer> addrToIdMap = new HashMap<>();
            for (depchain.config.NodeInfo member : config.getMembers()) {
                addrToIdMap.put(member.getAddress(), member.getId());
            }
            this.authenticatedPerfectLink.fairLossLink.setController(this.controller, addrToIdMap);
            log.warn("NetworkController wired: drop/delay rules are active.");
        }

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

        Consumer<String> proposeToConsensus = value -> {
            try {
                int reqId = requestCounter.incrementAndGet();
                ClientRequest req = new ClientRequest(config.getId(), reqId, value, new byte[0]);
                this.hotStuffNode.deliverClientRequest(config.getNode(), req.serialize());
            } catch (Exception e) {
                log.error(config.getId(), "Failed to enqueue client request", e);
            }
        };
        if (this.blockchainService instanceof InMemoryBlockchainService mem) {
            mem.setProposer(proposeToConsensus);
        } else if (evmServiceRef != null) {
            evmServiceRef.setProposer(proposeToConsensus);
        }

        int clientPort = config.getNode().getAddress().getPort() + ClientRequestHandler.CLIENT_PORT_OFFSET;
        this.clientRequestHandler = new ClientRequestHandler(clientPort, this.blockchainService);
        this.clientRequestHandler.setEvmService(evmServiceRef);

        if (evmServiceRef != null) {
            evmServiceRef.setReceiptCallback(receipt -> {
                if (this.clientRequestHandler != null) {
                    this.clientRequestHandler.onReceipt(receipt);
                }
            });
        }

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
