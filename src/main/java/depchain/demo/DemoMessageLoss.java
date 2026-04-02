// TODO
// package depchain.demo;

// import depchain.config.SystemConfig;
// import depchain.crypto.JavaCryptoProvider;
// import depchain.server.NodeServer;
// import depchain.simulator.NetworkSimulator;

// import java.util.ArrayList;
// import java.util.List;
// import java.util.concurrent.CountDownLatch;
// import java.util.concurrent.TimeUnit;

// /**
//  * Demo for submission: message loss on the network.
//  * Runs 4 nodes with a simulator that drops 40% of messages from node 2 to the leader (node 0).
//  * Shows that consensus still decides thanks to the Stubborn Link (retries) and quorum 2f+1.
//  */
// public class DemoMessageLoss {

//     private static final int NODES = 4;
//     private static final int BASE_PORT = 13100;
//     private static final int AWAIT_SECONDS = 20;

//     public static void main(String[] args) throws Exception {
//         System.out.println("=== DepChain Demo: Message loss (Stubborn Link resilience) ===\n");

//         List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(NODES, BASE_PORT);
//         JavaCryptoProvider crypto = new JavaCryptoProvider();
//         NetworkSimulator simulator = new NetworkSimulator();
//         simulator.setDropRate(2, 0, 0.4); // 40% of messages from node 2 to node 0 are dropped

//         List<NodeServer> servers = new ArrayList<>();
//         for (int i = 0; i < NODES; i++) {
//             NodeServer server = new NodeServer(configs.get(i), crypto);
//             server.setNetworkSimulator(simulator);
//             server.start();
//             servers.add(server);
//         }

//         System.out.println("Started " + NODES + " nodes (ports " + BASE_PORT + ".." + (BASE_PORT + NODES - 1) + ").");
//         System.out.println("Simulator: 40% of messages from node 2 to node 0 are dropped.\n");

//         servers.get(0).getHotStuffNode().propose("demo-value");
//         System.out.println("Leader (node 0) proposed \"demo-value\". Waiting for decision (max " + AWAIT_SECONDS + "s)...");

//         CountDownLatch done = new CountDownLatch(servers.size());
//         for (NodeServer s : servers) {
//             new Thread(() -> {
//                 try {
//                     while (!s.getBlockchainService().getAll().contains("demo-value")) {
//                         Thread.sleep(50);
//                     }
//                     done.countDown();
//                 } catch (InterruptedException e) {
//                     Thread.currentThread().interrupt();
//                 }
//             }).start();
//         }

//         if (!done.await(AWAIT_SECONDS, TimeUnit.SECONDS)) {
//             System.err.println("Timeout: not all nodes decided.");
//             shutdown(servers);
//             System.exit(1);
//         }

//         System.out.println("All " + NODES + " nodes decided \"demo-value\" despite message loss.\n");

//         System.out.println("--- Blockchain log (each node) ---");
//         for (int i = 0; i < servers.size(); i++) {
//             System.out.println("  Node " + i + ": " + servers.get(i).getBlockchainService().getAll());
//         }

//         System.out.println("\nSimulator dropped " + simulator.getDroppedCount() + " messages.");
//         System.out.println("=== Demo finished successfully ===\n");

//         shutdown(servers);
//     }

//     private static void shutdown(List<NodeServer> servers) {
//         for (NodeServer s : servers) {
//             s.shutdown();
//         }
//     }
// }
