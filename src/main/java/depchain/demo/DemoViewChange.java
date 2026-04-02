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
//  * Demo for submission: view change when the leader is suspected.
//  * Node 0 is the view-0 leader but is SILENT (all messages dropped). The failure
//  * detector suspects node 0; nodes advance to view 1. Node 1 (new leader) then
//  * proposes and all decide.
//  */
// public class DemoViewChange {

//     private static final int NODES = 5;
//     private static final int BASE_PORT = 13200;
//     private static final int FD_WAIT_MS = 3500;
//     private static final int AWAIT_SECONDS = 25;

//     public static void main(String[] args) throws Exception {
//         System.out.println("=== DepChain Demo: View change (leader suspected) ===\n");

//         List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(NODES, BASE_PORT);
//         JavaCryptoProvider crypto = new JavaCryptoProvider();
//         NetworkSimulator simulator = new NetworkSimulator();
//         ByzantineBehavior.SILENT.apply(simulator, 0);

//         List<NodeServer> servers = new ArrayList<>();
//         for (int i = 0; i < NODES; i++) {
//             NodeServer server = new NodeServer(configs.get(i), crypto);
//             server.setNetworkSimulator(simulator);
//             server.start();
//             servers.add(server);
//         }

//         System.out.println("Started " + NODES + " nodes (ports " + BASE_PORT + ".." + (BASE_PORT + NODES - 1) + ").");
//         System.out.println("Node 0 (view 0 leader) is Byzantine (SILENT). It will not send proposals or heartbeats.\n");

//         System.out.println("Waiting " + (FD_WAIT_MS / 1000) + "s for FD timeout so nodes 1,2,3,4 suspect node 0 and advance to view 1...");
//         Thread.sleep(FD_WAIT_MS);

//         System.out.println("Node 1 (view 1 leader) proposes \"after-view-change\".");
//         servers.get(1).getHotStuffNode().propose("after-view-change");
//         System.out.println("Waiting for decision (max " + AWAIT_SECONDS + "s)...");

//         CountDownLatch done = new CountDownLatch(NODES - 1); // nodes 1..4 (node 0 may stay in view 0)
//         for (int i = 1; i < servers.size(); i++) {
//             NodeServer s = servers.get(i);
//             new Thread(() -> {
//                 try {
//                     while (!s.getBlockchainService().getAll().contains("after-view-change")) {
//                         Thread.sleep(50);
//                     }
//                     done.countDown();
//                 } catch (InterruptedException e) {
//                     Thread.currentThread().interrupt();
//                 }
//             }).start();
//         }

//         if (!done.await(AWAIT_SECONDS, TimeUnit.SECONDS)) {
//             System.err.println("Timeout: not all correct nodes decided.");
//             shutdown(servers);
//             System.exit(1);
//         }

//         System.out.println("Nodes 1..4 decided \"after-view-change\" (node 0 may remain in view 0).\n");

//         System.out.println("--- Current view (each node) ---");
//         for (int i = 0; i < servers.size(); i++) {
//             int view = servers.get(i).getHotStuffNode().getCurrentView();
//             System.out.println("  Node " + i + ": view " + view);
//         }

//         System.out.println("\n--- Failure detector (suspected) ---");
//         for (int i = 0; i < servers.size(); i++) {
//             var suspected = servers.get(i).getFailureDetector().getSuspected();
//             if (!suspected.isEmpty()) {
//                 System.out.println("  Node " + i + " suspects: " + suspected);
//             }
//         }

//         System.out.println("\n--- Blockchain log (each node) ---");
//         for (int i = 0; i < servers.size(); i++) {
//             System.out.println("  Node " + i + ": " + servers.get(i).getBlockchainService().getAll());
//         }

//         System.out.println("\n=== Demo finished successfully (FD + view change demonstrated) ===\n");
//         shutdown(servers);
//     }

//     private static void shutdown(List<NodeServer> servers) {
//         for (NodeServer s : servers) {
//             s.shutdown();
//         }
//     }
// }
