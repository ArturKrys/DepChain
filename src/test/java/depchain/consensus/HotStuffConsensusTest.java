// TODO
// package depchain.consensus;

// import depchain.config.SystemConfig;
// import depchain.crypto.JavaCryptoProvider;
// import depchain.server.NodeServer;
// import depchain.simulator.ByzantineBehavior;
// import depchain.simulator.NetworkSimulator;
// import org.junit.jupiter.api.AfterEach;
// import org.junit.jupiter.api.Test;

// import java.util.ArrayList;
// import java.util.List;
// import java.util.concurrent.CountDownLatch;
// import java.util.concurrent.TimeUnit;

// import static org.junit.jupiter.api.Assertions.assertEquals;
// import static org.junit.jupiter.api.Assertions.assertTrue;

// /**
//  * Basic HotStuff consensus test — no faults, all nodes correct.
//  * Intrusive test: one Byzantine (SILENT) node; quorum 2f+1 still decides.
//  */
// class HotStuffConsensusTest {

//     private static final int BASE_PORT = 12000;
//     private static final int NODES = 4;
//     private final List<NodeServer> servers = new ArrayList<>();

//     @AfterEach
//     void tearDown() {
//         for (NodeServer s : servers) {
//             s.shutdown();
//         }
//         servers.clear();
//     }

//     @Test
//     void allNodesDecideSameValue() throws Exception {
//         List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(NODES, BASE_PORT);

//         for (int i = 0; i < NODES; i++) {
//             NodeServer server = new NodeServer(configs.get(i));
//             server.start();
//             servers.add(server);
//         }

//         // View 0 leader is node 0; propose from leader
//         servers.get(0).getHotStuffNode().propose("hello");

//         // Wait for decision (three phases + network)
//         awaitDecided(servers, "hello", 10);

//         for (NodeServer s : servers) {
//             assertEquals(1, s.getBlockchainService().getAll().size());
//             assertEquals("hello", s.getBlockchainService().getAll().get(0));
//         }
//     }

//     @Test
//     void twoProposalsTwoDecisions() throws Exception {
//         List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(NODES, BASE_PORT + 10);

//         for (int i = 0; i < NODES; i++) {
//             NodeServer server = new NodeServer(configs.get(i));
//             server.start();
//             servers.add(server);
//         }

//         servers.get(0).getHotStuffNode().propose("first");
//         awaitDecided(servers, "first", 10);

//         servers.get(1).getHotStuffNode().propose("second"); // view 1 leader is node 1
//         awaitDecided(servers, "second", 10);

//         for (NodeServer s : servers) {
//             List<String> log = s.getBlockchainService().getAll();
//             assertEquals(2, log.size());
//             assertEquals("first", log.get(0));
//             assertEquals("second", log.get(1));
//         }
//     }

//     /** Intrusive: one node is SILENT (all its messages dropped). With n=5, silence node 4; view 0 leader is node 0, and a quorum still forms so consensus decides. */
//     @Test
//     void consensusWithOneSilentByzantineNode() throws Exception {
//         int n = 5;
//         List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(n, BASE_PORT + 20);
//         NetworkSimulator simulator = new NetworkSimulator();
//         ByzantineBehavior.SILENT.apply(simulator, 4); // node 4 sends nothing; view 0 leader 0 gets votes from 1,2,3

//         for (int i = 0; i < n; i++) {
//             NodeServer server = new NodeServer(configs.get(i));
//             server.setNetworkSimulator(simulator);
//             server.start();
//             servers.add(server);
//         }

//         servers.get(0).getHotStuffNode().propose("hello");
//         awaitDecided(servers, "hello", 20);

//         for (NodeServer s : servers) {
//             assertEquals(1, s.getBlockchainService().getAll().size());
//             assertEquals("hello", s.getBlockchainService().getAll().get(0));
//         }
//         assertTrue(simulator.getDroppedCount() > 0, "Simulator should have dropped some messages from node 4");
//     }

//     /** Intrusive: change message delivery — 40% drop from node 2 to leader 0; Stubborn Link retries ensure quorum. */
//     @Test
//     void consensusWithMessageLoss() throws Exception {
//         List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(NODES, BASE_PORT + 30);
//         NetworkSimulator simulator = new NetworkSimulator();
//         simulator.setDropRate(2, 0, 0.4);

//         for (int i = 0; i < NODES; i++) {
//             NodeServer server = new NodeServer(configs.get(i));
//             server.setNetworkSimulator(simulator);
//             server.start();
//             servers.add(server);
//         }

//         servers.get(0).getHotStuffNode().propose("msg-loss-value");
//         awaitDecided(servers, "msg-loss-value", 20);

//         for (NodeServer s : servers) {
//             assertEquals(1, s.getBlockchainService().getAll().size());
//             assertEquals("msg-loss-value", s.getBlockchainService().getAll().get(0));
//         }
//         assertTrue(simulator.getDroppedCount() > 0, "Simulator should have dropped some messages");
//     }

//     /** Intrusive: leader (node 0) is SILENT; FD suspects, view changes to 1; node 1 proposes; nodes 1,2,3,4 decide (node 0 stays in view 0). */
//     @Test
//     void consensusWithLeaderSilentViewChange() throws Exception {
//         int n = 5;
//         List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(n, BASE_PORT + 40);
//         NetworkSimulator simulator = new NetworkSimulator();
//         ByzantineBehavior.SILENT.apply(simulator, 0);

//         for (int i = 0; i < n; i++) {
//             NodeServer server = new NodeServer(configs.get(i));
//             server.setNetworkSimulator(simulator);
//             server.start();
//             servers.add(server);
//         }

//         Thread.sleep(3500); // FD timeout 2s: nodes 1,2,3,4 suspect 0 and advance to view 1; quorum 3 from 2,3,4
//         servers.get(1).getHotStuffNode().propose("after-view-change");
//         List<NodeServer> correctNodes = servers.subList(1, n); // nodes 1,2,3,4 (node 0 may never leave view 0)
//         awaitDecided(correctNodes, "after-view-change", 25);

//         for (int i = 1; i < n; i++) {
//             NodeServer s = servers.get(i);
//             assertEquals(1, s.getBlockchainService().getAll().size());
//             assertEquals("after-view-change", s.getBlockchainService().getAll().get(0));
//         }
//     }

//     private static void awaitDecided(List<NodeServer> servers, String value, int timeoutSeconds) throws InterruptedException {
//         CountDownLatch done = new CountDownLatch(servers.size());
//         for (NodeServer s : servers) {
//             new Thread(() -> {
//                 try {
//                     while (!s.getBlockchainService().getAll().contains(value)) {
//                         Thread.sleep(50);
//                     }
//                     done.countDown();
//                 } catch (InterruptedException e) {
//                     Thread.currentThread().interrupt();
//                 }
//             }).start();
//         }
//         assertTrue(done.await(timeoutSeconds, TimeUnit.SECONDS), "All nodes should decide " + value);
//     }
// }
