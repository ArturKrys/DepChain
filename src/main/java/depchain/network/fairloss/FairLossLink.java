package depchain.network.fairloss;

import java.io.IOException;

import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.net.SocketException;

import depchain.network.Link;
import depchain.network.Listener;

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

    public FairLossLink(int nodeId, InetSocketAddress nodeAddress, Listener listener) throws SocketException {
        this.nodeId = nodeId;
        this.nodeAddress = nodeAddress;
        this.listener = listener;
        this.link = new Link(nodeId, nodeAddress);
        this.link.start(this);
    }

    public void send(byte[] msg, InetSocketAddress destAddress) throws IOException {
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
