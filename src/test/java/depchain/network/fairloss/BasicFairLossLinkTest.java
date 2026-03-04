package depchain.network.fairloss;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BasicFairLossLinkTest {

    private BasicFairLossLink link0;
    private BasicFairLossLink link1;

    @AfterEach
    void tearDown() {
        if (link0 != null) link0.shutdown();
        if (link1 != null) link1.shutdown();
    }

    @Test
    void deliversBetweenTwoLocalNodes() throws Exception {
        NodeInfo n0 = new NodeInfo(0, new InetSocketAddress("127.0.0.1", 11000), null);
        NodeInfo n1 = new NodeInfo(1, new InetSocketAddress("127.0.0.1", 11001), null);
        List<NodeInfo> members = List.of(n0, n1);

        SystemConfig cfg0 = new SystemConfig(2, 0, members, 0, null);
        SystemConfig cfg1 = new SystemConfig(2, 0, members, 1, null);

        CountDownLatch received = new CountDownLatch(1);
        AtomicReference<byte[]> got = new AtomicReference<>();

        link1 = new BasicFairLossLink(cfg1, (src, payload) -> {
            got.set(payload);
            received.countDown();
        });
        link0 = new BasicFairLossLink(cfg0, (src, payload) -> {
            // not used in this test
        });

        byte[] msg = "hello".getBytes();
        link0.send(n1, msg);

        assertTrue(received.await(2, TimeUnit.SECONDS), "message should be delivered");
        assertArrayEquals(msg, got.get());
    }
}

