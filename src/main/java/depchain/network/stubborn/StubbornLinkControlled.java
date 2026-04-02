package depchain.network.stubborn;

import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.net.SocketException;

import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import depchain.network.Listener;
import depchain.network.NetworkController;

import depchain.util.Log;

/*
 * SL1: stubborn delivery
 * SL2: no creation
 */
public class StubbornLinkControlled implements Listener {
    private static final int POOL_SIZE = 4;

    private final Log log = new Log(StubbornLinkControlled.class, false);

    private final int nodeId;
    private final InetSocketAddress nodeAddress;
    private final StubbornLink stubbornLink;
    private final Listener listener;

    private final NetworkController controller;
    private Map<InetSocketAddress, Integer> addrToIdMap;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(POOL_SIZE);

    public StubbornLinkControlled(int nodeId, InetSocketAddress nodeAddress, Listener listener, NetworkController controller) throws SocketException {
        this.nodeId = nodeId;
        this.nodeAddress = nodeAddress;
        this.listener = listener;
        this.controller = controller;
        stubbornLink = new StubbornLink(nodeId, nodeAddress, this);
    }

    public void setAddrToIdMap(Map<InetSocketAddress, Integer> addrToIdMap) {
        this.addrToIdMap = addrToIdMap;
    }

    public void setResendInterval(long resendInterval) {
        stubbornLink.setResendInterval(resendInterval);
    }

    public ScheduledFuture<?> send(byte[] msg, InetSocketAddress destAddress) {
        int destId = addrToIdMap.getOrDefault(destAddress, -1);
        if (destId == -1) {
            log.debug(nodeId, "No id associated with the address " + destAddress.getHostName() + ":" + destAddress.getPort());
            return null;
        }

        long delay = controller.shouldSend(nodeId, destId);
        if (delay <= 0) {
            log.debug(nodeId, "Sending a message to " + destAddress.getHostName() + ":" + destAddress.getPort());
            return stubbornLink.send(msg, destAddress);
        } else {
            log.debug(nodeId, "Sending a message to " + destAddress.getHostName() + ":" + destAddress.getPort() + " with " + delay + " ms of delay");
            return scheduler.schedule(() -> stubbornLink.send(msg, destAddress), delay, TimeUnit.MILLISECONDS);
        }
    }

    public void deliver(DatagramPacket packet) {
        InetSocketAddress srcAddress = (InetSocketAddress) packet.getSocketAddress();
        int srcId = addrToIdMap.getOrDefault(srcAddress, -1);
        if (srcId == -1) {
            log.debug(nodeId, "No id associated with the address " + srcAddress.getHostName() + ":" + srcAddress.getPort());
            return;
        }

        long delay = controller.shouldDeliver(srcId, nodeId);
        if (delay < 0) {
            log.debug(nodeId, "Dropped a message received from " + srcAddress.getHostName() + ":" + srcAddress.getPort());
        } else if (delay == 0) {
            log.debug(nodeId, "Received a message from " + srcAddress.getHostName() + ":" + srcAddress.getPort());
            if (listener != null) {
                listener.deliver(packet);
            }
        } else {
            log.debug(nodeId, "Received a message from " + srcAddress.getHostName() + ":" + srcAddress.getPort() + " with " + delay + " ms of delay");
            if (listener != null) {
                scheduler.schedule(() -> listener.deliver(packet), delay, TimeUnit.MILLISECONDS);
            }
        }
    }

    public void shutdown() {
        log.debug("Shutting down the controlled stubborn link with address " + nodeAddress.getHostName() + ":" + nodeAddress.getPort());
        scheduler.shutdown();
        stubbornLink.shutdown();
    }
}
