package depchain.demo;

import depchain.config.SystemConfig;
import depchain.network.NetworkController;
import depchain.server.NodeServer;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Demo 2: message loss on the network.
 * Runs 4 nodes with a controller that randomly drops traffic from node 2 to the
 * view-1 leader (node 1) on both send and deliver paths. Shows that consensus
 * still decides thanks to the Stubborn Link (retries) and quorum 2f+1.
 */
public class DemoMessageLoss {

    private static final int NODES = 4;
    private static final int BASE_PORT = 13100;
    private static final int AWAIT_SECONDS = 20;

    public static void main(String[] args) throws Exception {
        System.out.println("=== DepChain Demo: Message loss (Stubborn Link resilience) ===\n");

        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(NODES, BASE_PORT);
        NetworkController controller = new NetworkController();
        // Moderate per-direction drop rate (send + deliver both consult the controller)
        controller.setDropRate(2, 1, 0.22);

        List<NodeServer> servers = new ArrayList<>();
        for (int i = 0; i < NODES; i++) {
            NodeServer server = new NodeServer(configs.get(i));
            server.setNetworkSimulator(controller);
            server.start();
            servers.add(server);
        }

        System.out.println("Started " + NODES + " nodes (ports " + BASE_PORT + ".." + (BASE_PORT + NODES - 1) + ").");
        System.out.println("Controller: random drops on traffic from node 2 to node 1 (see NetworkController).\n");

        // View-1 leader: Math.floorMod(1, 4) = node 1
        int leaderId = Math.floorMod(1, NODES);
        servers.get(leaderId).getHotStuffNode().propose("demo-value");
        System.out.println("Leader (node " + leaderId + ") proposed \"demo-value\". Waiting for decision (max " + AWAIT_SECONDS + "s)...");

        CountDownLatch done = new CountDownLatch(servers.size());
        for (NodeServer s : servers) {
            new Thread(() -> {
                try {
                    while (!s.getBlockchainService().getAll().contains("demo-value")) {
                        Thread.sleep(50);
                    }
                    done.countDown();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }).start();
        }

        if (!done.await(AWAIT_SECONDS, TimeUnit.SECONDS)) {
            System.err.println("Timeout: not all nodes decided.");
            shutdown(servers);
            System.exit(1);
        }

        System.out.println("All " + NODES + " nodes decided \"demo-value\" despite message loss.\n");

        System.out.println("--- Blockchain log (each node) ---");
        for (int i = 0; i < servers.size(); i++) {
            System.out.println("  Node " + i + ": " + servers.get(i).getBlockchainService().getAll());
        }

        System.out.println("\nController dropped " + controller.getDroppedCount() + " messages.");
        System.out.println("=== Demo finished successfully ===\n");

        shutdown(servers);
    }

    private static void shutdown(List<NodeServer> servers) {
        for (NodeServer s : servers) {
            s.shutdown();
        }
    }
}
