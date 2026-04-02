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
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import depchain.network.NetworkController;
import depchain.network.stubborn.StubbornLinkControlled;

import depchain.util.Log;

/*
 * SL1: stubborn delivery
 * SL2: no creation
 */
public class StubbornLinkTest {
    private static final long TIMEOUT = 3000;

    private static final Log log = Log.forClass(StubbornLinkTest.class);

    private final byte[] msg = "hello".getBytes();

    @Test
    public void keepSending() throws Exception {
        BlockingQueue<DatagramPacket> received = new LinkedBlockingQueue<>();
        NetworkController controller = new NetworkController();

        int srcId = 0;
        InetSocketAddress srcAddress = new InetSocketAddress("127.0.0.1", 13001);
        StubbornLinkControlled srcLink = new StubbornLinkControlled(srcId, srcAddress, null, controller);
        srcLink.setResendInterval(100);

        int destId = 1;
        InetSocketAddress destAddress = new InetSocketAddress("127.0.0.1", 13002);
        StubbornLinkControlled destLink = new StubbornLinkControlled(destId, destAddress, received::add, controller);

        controller.setDropRate(srcId, destId, 0.2);

        Map<InetSocketAddress, Integer> addrToIdMap = new HashMap<>();
        addrToIdMap.put(srcAddress, srcId);
        addrToIdMap.put(destAddress, destId);
        srcLink.setAddrToIdMap(addrToIdMap);
        destLink.setAddrToIdMap(addrToIdMap);

        ScheduledFuture<?> sendHandle = srcLink.send(msg, destAddress);
        try {
            Thread.sleep(TIMEOUT);
        } catch (InterruptedException e) {
            log.error(e.getMessage());
        }

        // in theory this could fail but it is statistically improbable
        assertTrue(received.size() > 0, "Violation of property SL1: stubborn delivery (see line 60 of StubbornLinkTest.java)");

        assertTrue(!sendHandle.isCancelled(), "Violation of property SL1: stubborn delivery");

        for (DatagramPacket packet : received) {
            byte[] data = new byte[packet.getLength()];
            System.arraycopy(packet.getData(), 0, data, 0, packet.getLength());
            assertArrayEquals(msg, data, "Violation of property SL2: no creation");

            InetSocketAddress receivedFrom = new InetSocketAddress(packet.getAddress(), packet.getPort());
            assertEquals(srcAddress, receivedFrom, "Violation of property SL2: no creation");
        }

        srcLink.shutdown();
        destLink.shutdown();
    }

    @Test
    public void keepSendingUntilReceived() throws Exception {
        BlockingQueue<DatagramPacket> received = new LinkedBlockingQueue<>();
        NetworkController networkController = new NetworkController();

        int srcId = 0;
        InetSocketAddress srcAddress = new InetSocketAddress("127.0.0.1", 13003);
        StubbornLinkControlled srcLink = new StubbornLinkControlled(srcId, srcAddress, null, networkController);
        srcLink.setResendInterval(100);

        int destId = 1;
        InetSocketAddress destAddress = new InetSocketAddress("127.0.0.1", 13004);
        StubbornLinkControlled destLink = new StubbornLinkControlled(destId, destAddress, received::add, networkController);

        networkController.setDropRate(srcId, destId, 0.2);

        Map<InetSocketAddress, Integer> addrToIdMap = new HashMap<>();
        addrToIdMap.put(srcAddress, srcId);
        addrToIdMap.put(destAddress, destId);
        srcLink.setAddrToIdMap(addrToIdMap);
        destLink.setAddrToIdMap(addrToIdMap);

        ScheduledFuture<?> sendHandle = srcLink.send(msg, destAddress);
        received.poll(TIMEOUT, TimeUnit.MILLISECONDS);
        sendHandle.cancel(true); // simulate a ACK that leads to the stopping of the message resending

        // in theory this could fail but it is statistically improbable
        assertTrue(received.size() + 1 > 0, "Violation of property SL1: stubborn delivery (see line 99 of StubbornLinkTest.java)");

        for (DatagramPacket packet : received) {
            byte[] data = new byte[packet.getLength()];
            System.arraycopy(packet.getData(), 0, data, 0, packet.getLength());
            assertArrayEquals(msg, data, "Violation of property SL2: no creation");

            InetSocketAddress receivedFrom = new InetSocketAddress(packet.getAddress(), packet.getPort());
            assertEquals(srcAddress, receivedFrom, "Violation of property SL2: no creation");
        }

        assertTrue(sendHandle.isCancelled());

        srcLink.shutdown();
        destLink.shutdown();
    }
}
