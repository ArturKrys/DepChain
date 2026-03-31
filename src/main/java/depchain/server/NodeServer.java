package depchain.server;

import depchain.blockchain.BlockchainService;
import depchain.blockchain.EvmBlockchainService;
import depchain.blockchain.GenesisLoader;
import depchain.blockchain.GenesisState;
import depchain.blockchain.InMemoryBlockchainService;
import depchain.config.ClusterConfigLoader;
import depchain.config.NodeInfo;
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
import depchain.tx.TransactionValidator;
import depchain.util.Log;

import java.io.IOException;
import java.net.SocketException;
import java.nio.file.Path;
import java.security.PublicKey;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Bootstrap for a DepChain node.
 *
 * <p>Wires the full stack: FairLoss → Stubborn → APL → Multiplexer → HotStuff + FD.
 *
 * <p>If {@code config/genesis.json} exists, the node starts in <b>Stage 2 mode</b>
 * using {@link EvmBlockchainService} with full EVM execution and transaction validation.
 * Otherwise, it falls back to Stage 1 {@link InMemoryBlockchainService}.
 */
public class NodeServer {

    private static final Log log = Log.forClass(NodeServer.class);

    private static final long FD_HEARTBEAT_MS = 500;
    private static final long FD_TIMEOUT_MS   = 2_000;

    private static final String GENESIS_PATH      = "config/genesis.json";
    private static final String CLUSTER_CFG_PATH  = "config/cluster-config.json";

    // -------------------------------------------------------------------------
    // Fields
    // -------------------------------------------------------------------------

    private final SystemConfig    config;
    private final CryptoProvider  cryptoProvider;
    private NetworkSimulator      networkSimulator;
    private BlockchainService     blockchainService;
    private HotStuffNode          hotStuffNode;
    private Object                linkToShutdown;
    private FailureDetector       failureDetector;
    private ClientRequestHandler  clientRequestHandler;

    // -------------------------------------------------------------------------
    // Constructor
    // -------------------------------------------------------------------------

    public NodeServer(SystemConfig config, CryptoProvider cryptoProvider) {
        this.config         = config;
        this.cryptoProvider = cryptoProvider;
    }

    /** Optional: use a simulated fair-loss link (for network tests). */
    public void setNetworkSimulator(NetworkSimulator networkSimulator) {
        this.networkSimulator = networkSimulator;
    }

    // -------------------------------------------------------------------------
    // Start
    // -------------------------------------------------------------------------

    public void start() throws SocketException, IOException {
        // ---- decide service mode ----
        BlockchainService service = buildBlockchainService();

        int clientPort = config.getLocalNode().getAddress().getPort() + ClientRequestHandler.CLIENT_PORT_OFFSET;
        clientRequestHandler = new ClientRequestHandler(clientPort, service);

        // ---- network stack ----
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
            linkToShutdown  = simulated;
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
        BasicAuthenticatedPerfectLink apl =
                new BasicAuthenticatedPerfectLink(config, cryptoProvider, stubbornLink, multiplexer);
        multiplexer.setApl(apl);
        stubListenerRef.set(apl);

        // ---- HotStuff node ----
        SimpleTimeoutFailureDetector fd = new SimpleTimeoutFailureDetector(
                config, multiplexer, FD_HEARTBEAT_MS, FD_TIMEOUT_MS);
        failureDetector = fd;

        final BlockchainService svc = service;
        hotStuffNode = new HotStuffNode(config, multiplexer, cryptoProvider,
                v -> {
                    String val = v != null ? v.toString() : "";
                    svc.onDecide(val);
                    clientRequestHandler.onDecide(val);
                }, fd);

        multiplexer.setConsensusListener(hotStuffNode);
        multiplexer.setHeartbeatReceiver(fd);

        // ---- wire proposer & receipt callback ----
        if (service instanceof EvmBlockchainService evmService) {
            evmService.setProposer(hotStuffNode::propose);
            evmService.setReceiptCallback(clientRequestHandler::onReceiptDecided);
        } else {
            // Stage 1 compatibility
            ((InMemoryBlockchainService) service).setProposer(hotStuffNode::propose);
        }

        this.blockchainService = service;

        hotStuffNode.init();
        failureDetector.start();
        clientRequestHandler.start();

        log.info("NodeServer started (node {}, port {})", config.getLocalId(),
                config.getLocalNode().getAddress().getPort());
    }

    // -------------------------------------------------------------------------
    // Service factory
    // -------------------------------------------------------------------------

    /**
     * Creates either {@link EvmBlockchainService} (Stage 2, if genesis.json found)
     * or {@link InMemoryBlockchainService} (Stage 1 fallback).
     */
    private BlockchainService buildBlockchainService() throws IOException {
        Path genesisPath = Path.of(GENESIS_PATH);
        if (!genesisPath.toFile().exists()) {
            log.info("genesis.json not found — starting in Stage 1 mode (InMemoryBlockchainService)");
            return new InMemoryBlockchainService();
        }

        log.info("genesis.json found — starting in Stage 2 mode (EvmBlockchainService)");
        EvmBlockchainService evmService = new EvmBlockchainService();

        // Load genesis and initialise world state
        GenesisState genesis = GenesisLoader.load(genesisPath);
        evmService.initFromGenesis(genesis);

        // Build address → PublicKey lookup (servers + clients)
        Map<String, PublicKey> keyMap = buildPublicKeyMap();
        TransactionValidator validator = new TransactionValidator(
                cryptoProvider, keyMap::get, evmService);
        evmService.setValidator(validator);

        log.info("TransactionValidator configured with {} known addresses", keyMap.size());
        return evmService;
    }

    /**
     * Builds an address → PublicKey map from node members (SystemConfig)
     * and, if available, from the cluster-config.json (to include clients).
     */
    private Map<String, PublicKey> buildPublicKeyMap() {
        Map<String, PublicKey> keyMap = new HashMap<>();

        // Add server node keys (derived from their public keys)
        for (NodeInfo node : config.getMembers()) {
            if (node.getPublicKey() != null) {
                String addr = GenesisLoader.deriveAddress(node.getPublicKey());
                keyMap.put(addr, node.getPublicKey());
            }
        }

        // Try to load client keys from cluster-config.json
        Path cfgPath = Path.of(CLUSTER_CFG_PATH);
        if (cfgPath.toFile().exists()) {
            try {
                Map<String, PublicKey> clientKeys =
                        new ClusterConfigLoader(cfgPath).loadAllPublicKeysByAddress();
                keyMap.putAll(clientKeys);
                log.info("Loaded {} total addresses (servers + clients)", keyMap.size());
            } catch (IOException e) {
                log.warn("Could not load client keys from {}: {}", cfgPath, e.getMessage());
            }
        }

        return keyMap;
    }

    // -------------------------------------------------------------------------
    // Shutdown
    // -------------------------------------------------------------------------

    public void shutdown() {
        if (clientRequestHandler != null) clientRequestHandler.stop();
        if (failureDetector       != null) failureDetector.stop();
        if (linkToShutdown != null) {
            if (linkToShutdown instanceof SimulatedFairLossLink s) s.shutdown();
            else if (linkToShutdown instanceof BasicFairLossLink b) b.shutdown();
        }
    }

    // -------------------------------------------------------------------------
    // Getters
    // -------------------------------------------------------------------------

    public HotStuffNode     getHotStuffNode()      { return hotStuffNode; }
    public BlockchainService getBlockchainService() { return blockchainService; }
    public FailureDetector   getFailureDetector()   { return failureDetector; }
}
