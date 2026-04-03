package depchain.network.fairloss;

import java.io.IOException;

import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.net.SocketException;

import java.util.Map;

import depchain.network.Link;
import depchain.network.Listener;
import depchain.network.NetworkController;

import depchain.util.Log;

/*
 * FLL1: fair loss
 * FLL2: finite duplication
 * FLL3: no creation
 */
public class FairLossLink implements Listener {
    private final Log log = new Log(FairLossLink.class, false);

    private final int nodeId;
    private final InetSocketAddress nodeAddress;
    private final Link link;
    private final Listener listener;

    private volatile NetworkController controller;
    private volatile Map<InetSocketAddress, Integer> addrToIdMap;

    public FairLossLink(int nodeId, InetSocketAddress nodeAddress, Listener listener) throws SocketException {
        this.nodeId = nodeId;
        this.nodeAddress = nodeAddress;
        this.listener = listener;
        this.link = new Link(nodeId, nodeAddress);
        this.link.start(this);
    }

    /**
     * Optionally attach a NetworkController that applies drop/delay rules on send.
     * Call this after construction (before any traffic) when intrusive tests or demos
     * need simulated network faults.
     */
    public void setController(NetworkController controller, Map<InetSocketAddress, Integer> addrToIdMap) {
        this.controller = controller;
        this.addrToIdMap = addrToIdMap;
    }

    public void send(byte[] msg, InetSocketAddress destAddress) throws IOException {
        if (controller != null && addrToIdMap != null) {
            int destId = addrToIdMap.getOrDefault(destAddress, -1);
            if (destId != -1) {
                long result = controller.shouldSend(nodeId, destId);
                if (result < 0) {
                    log.debug(nodeId, "Controller dropped outgoing message to node " + destId);
                    return;
                }
            }
        }
        log.debug(nodeId, "Sending a message to " + destAddress.getHostName() + ":" + destAddress.getPort());
        this.link.send(msg, destAddress);
    }

    public void deliver(DatagramPacket packet) {
        log.debug(nodeId, "Received a message from " + packet.getAddress().getHostName() + ":" + packet.getPort());
        if (this.listener != null) {
            this.listener.deliver(packet);
        }
    }

    public void shutdown() {
        log.debug(nodeId, "Shutting down the fair loss link with address " + this.nodeAddress.getHostName() + ":" + this.nodeAddress.getPort());
        this.link.shutdown();
    }
}
