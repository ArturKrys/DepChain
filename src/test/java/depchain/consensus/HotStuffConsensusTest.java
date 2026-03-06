package depchain.consensus;

import depchain.config.SystemConfig;
import depchain.crypto.JavaCryptoProvider;
import depchain.server.NodeServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Step 3: Basic HotStuff consensus test — no faults, all nodes correct.
 * Starts 4 nodes, leader proposes a value, all must decide the same.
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
        JavaCryptoProvider crypto = new JavaCryptoProvider();

        for (int i = 0; i < NODES; i++) {
            NodeServer server = new NodeServer(configs.get(i), crypto);
            server.start();
            servers.add(server);
        }

        // View 0 leader is node 0; propose from leader
        servers.get(0).getHotStuffNode().propose("hello");

        // Wait for decision (three phases + network)
        awaitDecided(servers, "hello", 10);

        for (NodeServer s : servers) {
            assertEquals(1, s.getBlockchainService().getAll().size());
            assertEquals("hello", s.getBlockchainService().getAll().get(0));
        }
    }

    @Test
    void twoProposalsTwoDecisions() throws Exception {
        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(NODES, BASE_PORT + 10);
        JavaCryptoProvider crypto = new JavaCryptoProvider();

        for (int i = 0; i < NODES; i++) {
            NodeServer server = new NodeServer(configs.get(i), crypto);
            server.start();
            servers.add(server);
        }

        servers.get(0).getHotStuffNode().propose("first");
        awaitDecided(servers, "first", 10);

        servers.get(1).getHotStuffNode().propose("second"); // view 1 leader is node 1
        awaitDecided(servers, "second", 10);

        for (NodeServer s : servers) {
            List<String> log = s.getBlockchainService().getAll();
            assertEquals(2, log.size());
            assertEquals("first", log.get(0));
            assertEquals("second", log.get(1));
        }
    }

    private static void awaitDecided(List<NodeServer> servers, String value, int timeoutSeconds) throws InterruptedException {
        CountDownLatch done = new CountDownLatch(servers.size());
        for (NodeServer s : servers) {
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
        assertTrue(done.await(timeoutSeconds, TimeUnit.SECONDS), "All nodes should decide " + value);
    }
}
