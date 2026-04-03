package depchain.consensus;

import depchain.config.SystemConfig;
import depchain.network.NetworkController;
import depchain.server.NodeServer;
import depchain.simulator.ByzantineBehavior;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Basic HotStuff consensus tests.
 * Uses real UDP networking on loopback so they require several seconds to complete.
 */
class HotStuffConsensusTest {

    private static final int BASE_PORT = 12000;
    private static final int NODES = 4;
    private final List<NodeServer> servers = new ArrayList<>();

    @AfterEach
    void tearDown() {
        for (NodeServer s : servers) {
            s.shutdown();
        }
        servers.clear();
    }

    @Test
    void allNodesDecideSameValue() throws Exception {
        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(NODES, BASE_PORT);

        for (int i = 0; i < NODES; i++) {
            NodeServer server = new NodeServer(configs.get(i));
            server.start();
            servers.add(server);
        }

        // View 1 leader: Math.floorMod(1, 4) = node 1
        int leaderId = Math.floorMod(1, NODES);
        servers.get(leaderId).getHotStuffNode().propose("hello");

        awaitDecided(servers, "hello", 15);

        for (NodeServer s : servers) {
            assertEquals(1, s.getBlockchainService().getAll().size());
            assertEquals("hello", s.getBlockchainService().getAll().get(0));
        }
    }

    @Test
    void twoProposalsTwoDecisions() throws Exception {
        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(NODES, BASE_PORT + 10);

        for (int i = 0; i < NODES; i++) {
            NodeServer server = new NodeServer(configs.get(i));
            server.start();
            servers.add(server);
        }

        int leader1 = Math.floorMod(1, NODES); // view 1 leader
        int leader2 = Math.floorMod(2, NODES); // view 2 leader

        servers.get(leader1).getHotStuffNode().propose("first");
        awaitDecided(servers, "first", 15);

        servers.get(leader2).getHotStuffNode().propose("second");
        awaitDecided(servers, "second", 15);

        for (NodeServer s : servers) {
            List<String> decided = s.getBlockchainService().getAll();
            assertEquals(2, decided.size());
            assertEquals("first", decided.get(0));
            assertEquals("second", decided.get(1));
        }
    }

    /**
     * One Byzantine (SILENT) node — node 3 sends nothing.
     * With n=4, f=1, quorum=3: nodes 0,1,2 form the quorum.
     * View-1 leader is node 1; it should still decide with votes from 0 and 2.
     */
    @Test
    void consensusWithOneSilentByzantineNode() throws Exception {
        final int N = 4;
        final int PORT = BASE_PORT + 20;
        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(N, PORT);

        NetworkController simulator = new NetworkController();
        ByzantineBehavior.SILENT.apply(simulator, 3); // node 3 is Byzantine (SILENT)

        for (int i = 0; i < N; i++) {
            NodeServer server = new NodeServer(configs.get(i));
            server.setNetworkSimulator(simulator);
            server.start();
            servers.add(server);
        }

        // View-1 leader is node 1: propose there
        int leaderId = Math.floorMod(1, N);
        servers.get(leaderId).getHotStuffNode().propose("byzantine-silent");

        // Only nodes 0,1,2 are expected to decide (node 3 is silent/faulty)
        awaitDecided(servers.subList(0, 3), "byzantine-silent", 20);

        for (int i = 0; i < 3; i++) {
            assertTrue(servers.get(i).getBlockchainService().getAll().contains("byzantine-silent"),
                    "Node " + i + " should have decided");
        }
    }

    /**
     * Simulated loss on the link from node 2 to the view-1 leader (node 1).
     * {@link depchain.network.NetworkController} applies drop on both send and deliver
     * for that pair, so the per-attempt success rate is ~(1-r)^2; keep r moderate so
     * Stubborn Link retransmissions finish within the test budget.
     */
    @Test
    void consensusWithMessageLoss() throws Exception {
        final int N = 4;
        final int PORT = BASE_PORT + 30;
        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(N, PORT);

        NetworkController simulator = new NetworkController();
        simulator.setDropRate(2, 1, 0.22);

        for (int i = 0; i < N; i++) {
            NodeServer server = new NodeServer(configs.get(i));
            server.setNetworkSimulator(simulator);
            server.start();
            servers.add(server);
        }

        // View-1 leader is node 1
        servers.get(Math.floorMod(1, N)).getHotStuffNode().propose("message-loss");

        awaitDecided(servers, "message-loss", 45);

        for (NodeServer s : servers) {
            assertTrue(s.getBlockchainService().getAll().contains("message-loss"),
                    "All nodes should decide despite simulated message loss");
        }

        assertTrue(simulator.getDroppedCount() > 0, "Simulator should have dropped some messages");
    }

    /**
     * View-1 leader (node 1) is SILENT — the failure detector suspects it and
     * nodes advance to view 2 (leader: node 2). Node 2 then proposes and decides.
     *
     * <p>n=5 so f=1, quorum=3. FD checkTimeouts runs every 5 s so we sleep ≥ 6 s
     * to ensure suspicion fires before we propose on the view-2 leader.
     */
    @Test
    void consensusWithLeaderSilentViewChange() throws Exception {
        final int N = 5;
        final int PORT = BASE_PORT + 40;
        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(N, PORT);

        NetworkController simulator = new NetworkController();
        // Silence node 1 (view-1 leader: Math.floorMod(1,5)=1)
        ByzantineBehavior.SILENT.apply(simulator, 1);

        for (int i = 0; i < N; i++) {
            NodeServer server = new NodeServer(configs.get(i));
            server.setNetworkSimulator(simulator);
            server.start();
            servers.add(server);
        }

        // Wait for FD to detect the silent leader (checkTimeouts interval = 5 s)
        Thread.sleep(6500);

        // View-2 leader is node Math.floorMod(2,5)=2 — propose there
        servers.get(Math.floorMod(2, N)).getHotStuffNode().propose("after-view-change");

        // Nodes 0, 2, 3, 4 (correct nodes) should decide; node 1 may not (it is the SILENT node)
        List<NodeServer> correctNodes = new ArrayList<>();
        for (int i = 0; i < N; i++) {
            if (i != 1) correctNodes.add(servers.get(i));
        }
        awaitDecided(correctNodes, "after-view-change", 30);

        for (NodeServer s : correctNodes) {
            assertTrue(s.getBlockchainService().getAll().contains("after-view-change"),
                    "Correct nodes should decide after view change");
        }
    }

    private static void awaitDecided(List<NodeServer> nodes, String value, int timeoutSeconds)
            throws InterruptedException {
        CountDownLatch done = new CountDownLatch(nodes.size());
        for (NodeServer s : nodes) {
            new Thread(() -> {
                try {
                    while (!s.getBlockchainService().getAll().contains(value)) {
                        Thread.sleep(50);
                    }
                    done.countDown();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }).start();
        }
        assertTrue(done.await(timeoutSeconds, TimeUnit.SECONDS),
                "All nodes should decide '" + value + "' within " + timeoutSeconds + "s");
    }
}
