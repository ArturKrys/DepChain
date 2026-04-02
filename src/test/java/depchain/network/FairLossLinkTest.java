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
        
        int srcId = 0;
        InetSocketAddress srcAddress = new InetSocketAddress("127.0.0.1", 12001);
        FairLossLinkControlled srcLink = new FairLossLinkControlled(srcId, srcAddress, null, controller);
        
        int destId = 1;
        InetSocketAddress destAddress = new InetSocketAddress("127.0.0.1", 12002);
        FairLossLinkControlled destLink = new FairLossLinkControlled(destId, destAddress, received::add, controller);

        controller.setDropRate(srcId, destId, 0.2);

        Map<InetSocketAddress, Integer> addrToIdMap = new HashMap<>();
        addrToIdMap.put(srcAddress, srcId);
        addrToIdMap.put(destAddress, destId);
        srcLink.setAddrToIdMap(addrToIdMap);
        destLink.setAddrToIdMap(addrToIdMap);

        long deadline = System.currentTimeMillis() + TIMEOUT;

        int sent = 0;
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
        assertTrue(received.size() > 0, "Violation of property FLL1: fair loss (see line 60 of FairLossLinkTest.java)");

        assertTrue(received.size() <= sent, "Violation of property FLL2: finite duplication");

        for (DatagramPacket packet : received) {
            byte[] data = new byte[packet.getLength()];
            System.arraycopy(packet.getData(), 0, data, 0, packet.getLength());
            assertArrayEquals(msg, data, "Violation of property FLL3: no creation");

            InetSocketAddress receivedFrom = new InetSocketAddress(packet.getAddress(), packet.getPort());
            assertEquals(srcAddress, receivedFrom, "Violation of property FLL3: no creation");   
        }

        srcLink.shutdown();
        destLink.shutdown();
    }
}
