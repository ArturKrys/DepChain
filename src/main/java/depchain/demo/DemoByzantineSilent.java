package depchain.demo;

import depchain.config.SystemConfig;
import depchain.network.NetworkController;
import depchain.server.NodeServer;
import depchain.simulator.ByzantineBehavior;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Demo 1: one Byzantine (SILENT) node.
 * Runs 5 nodes in-process; node 4's messages are dropped by the controller.
 * Shows that consensus still decides (quorum 2f+1 from nodes 0,1,2,3) and that
 * the failure detector suspects node 4 (no heartbeats received from it).
 */
public class DemoByzantineSilent {

    private static final int NODES = 5;
    private static final int BASE_PORT = 13000;
    private static final int AWAIT_SECONDS = 25;

    public static void main(String[] args) throws Exception {
        System.out.println("=== DepChain Demo: 1 Byzantine (SILENT) node ===\n");

        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(NODES, BASE_PORT);
        NetworkController controller = new NetworkController();
        // Node 4 is Byzantine (SILENT): all outgoing messages are dropped.
        ByzantineBehavior.SILENT.apply(controller, 4);

        List<NodeServer> servers = new ArrayList<>();
        for (int i = 0; i < NODES; i++) {
            NodeServer server = new NodeServer(configs.get(i));
            server.setNetworkSimulator(controller);
            server.start();
            servers.add(server);
        }

        System.out.println("Started " + NODES + " nodes (ports " + BASE_PORT + ".." + (BASE_PORT + NODES - 1) + ").");
        System.out.println("Node 4 is Byzantine (SILENT): all its messages are dropped.\n");

        // View-1 leader: Math.floorMod(1, 5) = node 1
        int leaderId = Math.floorMod(1, NODES);
        servers.get(leaderId).getHotStuffNode().propose("hello");
        System.out.println("Leader (node " + leaderId + ") proposed \"hello\". Waiting for decision (max " + AWAIT_SECONDS + "s)...");

        // The SILENT node (node 4) cannot complete the APL handshake (all its outgoing
        // messages are dropped), so the leader's DECIDE never reaches it via APL.
        // Only the NODES-1 correct nodes (0..3) are expected to decide.
        int byzantineNode = NODES - 1; // node 4
        List<NodeServer> correctServers = new ArrayList<>();
        for (int i = 0; i < NODES; i++) {
            if (i != byzantineNode) correctServers.add(servers.get(i));
        }

        CountDownLatch done = new CountDownLatch(correctServers.size());
        for (NodeServer s : correctServers) {
            new Thread(() -> {
                try {
                    while (!s.getBlockchainService().getAll().contains("hello")) {
                        Thread.sleep(50);
                    }
                    done.countDown();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }).start();
        }

        if (!done.await(AWAIT_SECONDS, TimeUnit.SECONDS)) {
            System.err.println("Timeout: not all correct nodes decided.");
            shutdown(servers);
            System.exit(1);
        }

        System.out.println("Nodes 0–" + (NODES - 2) + " (correct nodes) decided \"hello\".\n");

        Thread.sleep(6000); // wait for FD checkTimeouts interval (~5 s) so node 4 is suspected
        System.out.println("--- Failure detector (suspected nodes) ---");
        for (int i = 0; i < servers.size(); i++) {
            var suspected = servers.get(i).getFailureDetector().getSuspected();
            if (!suspected.isEmpty()) {
                System.out.println("  Node " + i + " suspects: " + suspected);
            }
        }
        System.out.println("(Node 4 is expected to be suspected: it sends no heartbeats.)\n");

        System.out.println("--- Blockchain log (correct nodes) ---");
        for (int i = 0; i < NODES; i++) {
            if (i == byzantineNode) {
                System.out.println("  Node " + i + ": [SILENT — expected to have no decided values]");
            } else {
                System.out.println("  Node " + i + ": " + servers.get(i).getBlockchainService().getAll());
            }
        }

        System.out.println("\nController dropped " + controller.getDroppedCount() + " messages from node 4.");
        System.out.println("=== Demo finished successfully (quorum of " + correctServers.size() + " correct nodes decided) ===\n");

        shutdown(servers);
    }

    private static void shutdown(List<NodeServer> servers) {
        for (NodeServer s : servers) {
            s.shutdown();
        }
    }
}
