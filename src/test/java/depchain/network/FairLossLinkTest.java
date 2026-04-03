package depchain.network;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.DatagramPacket;
import java.net.InetSocketAddress;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import org.junit.jupiter.api.Test;

import depchain.network.NetworkController;
import depchain.network.fairloss.FairLossLinkControlled;

/*
 * FLL1: fair loss
 * FLL2: finite duplication
 * FLL3: no creation
 */
public class FairLossLinkTest {
    private static final long TIMEOUT = 3000;
    private static final long RESEND_INTERVAL = 100;

    private byte[] msg = "hello".getBytes();

    @Test
    public void messagesCanBeLost() throws Exception {
        BlockingQueue<DatagramPacket> received = new LinkedBlockingQueue<>();
        NetworkController controller = new NetworkController();
        
        // Ports 15001/15002 — chosen to avoid conflicts with other test classes:
        //   HotStuffConsensusTest uses 12000–12044
        //   StubbornLinkTest uses 13001–13004
        //   AuthenticatedPerfectLinkTest uses 14000–14012
        int srcId = 0;
        InetSocketAddress srcAddress = new InetSocketAddress("127.0.0.1", 15001);
        FairLossLinkControlled srcLink = new FairLossLinkControlled(srcId, srcAddress, null, controller);
        
        int destId = 1;
        InetSocketAddress destAddress = new InetSocketAddress("127.0.0.1", 15002);
        FairLossLinkControlled destLink = new FairLossLinkControlled(destId, destAddress, received::add, controller);

        controller.setDropRate(srcId, destId, 0.2);

        Map<InetSocketAddress, Integer> addrToIdMap = new HashMap<>();
        addrToIdMap.put(srcAddress, srcId);
        addrToIdMap.put(destAddress, destId);
        srcLink.setAddrToIdMap(addrToIdMap);
        destLink.setAddrToIdMap(addrToIdMap);

        long deadline = System.currentTimeMillis() + TIMEOUT;

        int sent = 0;
        // Always shut down both links, even if assertions throw
        try {
            while (System.currentTimeMillis() < deadline) {
                srcLink.send(msg, destAddress);
                sent++;
                try {
                    Thread.sleep(RESEND_INTERVAL);
                } catch (InterruptedException e) {
                    break;
                }
            }

            // in theory this could fail but it is statistically improbable
            assertTrue(received.size() > 0, "Violation of property FLL1: fair loss");

            assertTrue(received.size() <= sent, "Violation of property FLL2: finite duplication");

            for (DatagramPacket packet : received) {
                byte[] data = new byte[packet.getLength()];
                System.arraycopy(packet.getData(), 0, data, 0, packet.getLength());
                assertArrayEquals(msg, data, "Violation of property FLL3: no creation");

                InetSocketAddress receivedFrom = new InetSocketAddress(packet.getAddress(), packet.getPort());
                assertEquals(srcAddress, receivedFrom, "Violation of property FLL3: no creation");
            }
        } finally {
            srcLink.shutdown();
            destLink.shutdown();
        }
    }
}
