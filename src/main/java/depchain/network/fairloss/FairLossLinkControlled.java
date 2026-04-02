package depchain.network.fairloss;

import java.io.IOException;

import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.net.SocketException;

import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import depchain.network.Listener;
import depchain.network.NetworkController;

import depchain.util.Log;

/*
 * FLL1: fair loss
 * FLL2: finite duplication
 * FLL3: no creation
 */
public class FairLossLinkControlled implements Listener {
    private static final int POOL_SIZE = 4;

    private final Log log = new Log(FairLossLinkControlled.class, false);

    private final int nodeId;
    private final InetSocketAddress nodeAddress;
    private final FairLossLink fairLossLink;
    private final Listener listener;

    private final NetworkController controller;
    private Map<InetSocketAddress, Integer> addressToIdMap;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(POOL_SIZE);

    public FairLossLinkControlled(int nodeId, InetSocketAddress nodeAddress, Listener listener, NetworkController controller) throws SocketException {
        this.nodeId = nodeId;
        this.nodeAddress = nodeAddress;
        this.listener = listener;
        this.controller = controller;
        fairLossLink = new FairLossLink(nodeId, nodeAddress, this);
    }

    public void setAddrToIdMap(Map<InetSocketAddress, Integer> addressToIdMap) {
        this.addressToIdMap = addressToIdMap;
    }

    public void send(byte[] msg, InetSocketAddress destAddress) throws IOException {
        int destId = addressToIdMap.getOrDefault(destAddress, -1);
        if (destId == -1) {
            log.debug(nodeId, "No id associated with the address " + destAddress.getHostName() + ":" + destAddress.getPort());
            return;
        }

        long delay = controller.shouldSend(nodeId, destId);
        if (delay < 0) {
            log.debug(nodeId, "Dropped a message directed to " + destAddress.getHostName() + ":" + destAddress.getPort());
        } else if (delay == 0) {
            log.debug(nodeId, "Sending a message to " + destAddress.getHostName() + ":" + destAddress.getPort());
            fairLossLink.send(msg, destAddress);
        } else {
            log.debug(nodeId, "Sending a message to " + destAddress.getHostName() + ":" + destAddress.getPort() + " with " + delay + " ms of delay");
            scheduler.schedule(() -> {
                try{
                    fairLossLink.send(msg, destAddress);
                } catch(Exception e) {
                    log.error(e.getMessage());
                }
            }, delay, TimeUnit.MILLISECONDS);
        }
    }

    public void deliver(DatagramPacket packet) {
        InetSocketAddress srcAddress = (InetSocketAddress) packet.getSocketAddress();
        int srcId = addressToIdMap.getOrDefault(srcAddress, -1);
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
        log.debug(nodeId, "Shutting down the controlled fair loss link with address " + nodeAddress.getHostName() + ":" + nodeAddress.getPort());
        scheduler.shutdown();
        fairLossLink.shutdown();
    }
}
