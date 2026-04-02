// TODO
// package depchain.demo;

// import depchain.config.SystemConfig;
// import depchain.crypto.JavaCryptoProvider;
// import depchain.server.NodeServer;
// import depchain.simulator.ByzantineBehavior;
// import depchain.simulator.NetworkSimulator;

// import java.util.ArrayList;
// import java.util.List;
// import java.util.concurrent.CountDownLatch;
// import java.util.concurrent.TimeUnit;

// /**
//  * Demo for submission: one Byzantine (SILENT) node.
//  * Runs 5 nodes in-process; node 4's messages are dropped by the simulator.
//  * Shows that consensus still decides (quorum 2f+1 from nodes 0,1,2,3) and that
//  * the failure detector suspects node 4 (no heartbeats received from it).
//  */
// public class DemoByzantineSilent {

//     private static final int NODES = 5;
//     private static final int BASE_PORT = 13000;
//     private static final int AWAIT_SECONDS = 25;

//     public static void main(String[] args) throws Exception {
//         System.out.println("=== DepChain Demo: 1 Byzantine (SILENT) node ===\n");

//         List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(NODES, BASE_PORT);
//         NetworkSimulator simulator = new NetworkSimulator();
//         ByzantineBehavior.SILENT.apply(simulator, 4);

//         List<NodeServer> servers = new ArrayList<>();
//         for (int i = 0; i < NODES; i++) {
//             NodeServer server = new NodeServer(configs.get(i));
//             server.setNetworkSimulator(simulator);
//             server.start();
//             servers.add(server);
//         }

//         System.out.println("Started " + NODES + " nodes (ports " + BASE_PORT + ".." + (BASE_PORT + NODES - 1) + ").");
//         System.out.println("Node 4 is Byzantine (SILENT): all its messages are dropped.\n");

//         servers.get(0).getHotStuffNode().propose("hello");
//         System.out.println("Leader (node 0) proposed \"hello\". Waiting for decision (max " + AWAIT_SECONDS + "s)...");

//         CountDownLatch done = new CountDownLatch(servers.size());
//         for (NodeServer s : servers) {
//             new Thread(() -> {
//                 try {
//                     while (!s.getBlockchainService().getAll().contains("hello")) {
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

//         System.out.println("All " + NODES + " nodes decided \"hello\".\n");

//         Thread.sleep(2500); // allow FD timeout (2s) so node 4 is suspected
//         System.out.println("--- Failure detector (suspected nodes) ---");
//         for (int i = 0; i < servers.size(); i++) {
//             var suspected = servers.get(i).getFailureDetector().getSuspected();
//             if (!suspected.isEmpty()) {
//                 System.out.println("  Node " + i + " suspects: " + suspected);
//             }
//         }
//         System.out.println("(Node 4 is expected to be suspected: it sends no heartbeats.)\n");

//         System.out.println("--- Blockchain log (each node) ---");
//         for (int i = 0; i < servers.size(); i++) {
//             System.out.println("  Node " + i + ": " + servers.get(i).getBlockchainService().getAll());
//         }

//         System.out.println("\nSimulator dropped " + simulator.getDroppedCount() + " messages from node 4.");
//         System.out.println("=== Demo finished successfully ===\n");

//         shutdown(servers);
//     }

//     private static void shutdown(List<NodeServer> servers) {
//         for (NodeServer s : servers) {
//             s.shutdown();
//         }
//     }
// }
