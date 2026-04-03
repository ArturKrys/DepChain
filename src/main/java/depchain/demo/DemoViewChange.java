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
 * Demo 3: view change when the leader is suspected.
 * <p>
 * Node 1 is the view-1 leader (Math.floorMod(1, 5) = 1) and is made SILENT
 * (all its outgoing messages are dropped). The failure detector suspects node 1;
 * nodes 0, 2, 3, 4 advance to view 2 (leader: node 2) and decide.
 */
public class DemoViewChange {

    private static final int NODES = 5;
    private static final int BASE_PORT = 13200;
    /** FD checkTimeouts runs every 5 s; sleep a bit longer to be safe. */
    private static final int FD_WAIT_MS = 6500;
    private static final int AWAIT_SECONDS = 30;

    public static void main(String[] args) throws Exception {
        System.out.println("=== DepChain Demo: View change (leader suspected) ===\n");

        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(NODES, BASE_PORT);
        NetworkController controller = new NetworkController();
        // Node 1 is the view-1 leader — silence it so the FD suspects it.
        ByzantineBehavior.SILENT.apply(controller, 1);

        List<NodeServer> servers = new ArrayList<>();
        for (int i = 0; i < NODES; i++) {
            NodeServer server = new NodeServer(configs.get(i));
            server.setNetworkSimulator(controller);
            server.start();
            servers.add(server);
        }

        System.out.println("Started " + NODES + " nodes (ports " + BASE_PORT + ".." + (BASE_PORT + NODES - 1) + ").");
        System.out.println("Node 1 (view-1 leader) is Byzantine (SILENT). It will not send proposals or heartbeats.\n");

        System.out.println("Waiting " + (FD_WAIT_MS / 1000.0) + "s for FD timeout so nodes 0,2,3,4 suspect node 1 and advance to view 2...");
        Thread.sleep(FD_WAIT_MS);

        // View-2 leader: Math.floorMod(2, 5) = node 2
        int view2Leader = Math.floorMod(2, NODES);
        System.out.println("Node " + view2Leader + " (view-2 leader) proposes \"after-view-change\".");
        servers.get(view2Leader).getHotStuffNode().propose("after-view-change");
        System.out.println("Waiting for decision (max " + AWAIT_SECONDS + "s)...");

        // Check correct nodes (all except the silent node 1)
        List<NodeServer> correctNodes = new ArrayList<>();
        for (int i = 0; i < NODES; i++) {
            if (i != 1) correctNodes.add(servers.get(i));
        }

        CountDownLatch done = new CountDownLatch(correctNodes.size());
        for (NodeServer s : correctNodes) {
            new Thread(() -> {
                try {
                    while (!s.getBlockchainService().getAll().contains("after-view-change")) {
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

        System.out.println("Nodes 0,2,3,4 decided \"after-view-change\" (node 1 is the silent faulty node).\n");

        System.out.println("--- Current view (each node) ---");
        for (int i = 0; i < servers.size(); i++) {
            int view = servers.get(i).getHotStuffNode().getCurrentView();
            System.out.println("  Node " + i + ": view " + view);
        }

        System.out.println("\n--- Failure detector (suspected) ---");
        for (int i = 0; i < servers.size(); i++) {
            var suspected = servers.get(i).getFailureDetector().getSuspected();
            if (!suspected.isEmpty()) {
                System.out.println("  Node " + i + " suspects: " + suspected);
            }
        }

        System.out.println("\n--- Blockchain log (each node) ---");
        for (int i = 0; i < servers.size(); i++) {
            System.out.println("  Node " + i + ": " + servers.get(i).getBlockchainService().getAll());
        }

        System.out.println("\nController dropped " + controller.getDroppedCount() + " messages from node 1.");
        System.out.println("=== Demo finished successfully (FD + view change demonstrated) ===\n");
        shutdown(servers);
    }

    private static void shutdown(List<NodeServer> servers) {
        for (NodeServer s : servers) {
            s.shutdown();
        }
    }
}
