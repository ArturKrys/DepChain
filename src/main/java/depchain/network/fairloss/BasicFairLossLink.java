package depchain.network.fairloss;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;
import depchain.network.udp.UdpEndpoint;
import depchain.util.Log;

import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Basic implementation of a fair-loss link on top of UDP (Fair Loss Links).
 * FLL1 Fair-loss, FLL2 Finite duplication, FLL3 No creation.
 * Basic communication using UDP; build abstractions on top.
 */
public class BasicFairLossLink implements FairLossLink {

    private static final Log log = Log.forClass(BasicFairLossLink.class);

    private final SystemConfig config;
    private final NodeInfo localNode;
    private volatile Listener listener;
    private final Map<InetSocketAddress, NodeInfo> nodeByAddress = new HashMap<>();
    private final UdpEndpoint udpEndpoint;

    public BasicFairLossLink(SystemConfig config,
                             Listener listener) throws SocketException {
        this.config = config;
        this.listener = listener;

        this.localNode = config.getLocalNode();

        List<NodeInfo> members = config.getMembers();
        for (NodeInfo node : members) {
            nodeByAddress.put(node.getAddress(), node);
        }

        this.udpEndpoint = new UdpEndpoint(localNode.getAddress());

        // Start listening immediately (same socket used for send/receive).
        this.udpEndpoint.start((data, sourceAddress) -> {
            NodeInfo sourceNode = nodeByAddress.get(sourceAddress);
            Listener l = this.listener;
            if (sourceNode != null && l != null) {
                //log.debug("received from node {}: from {}:{} payload: {}", sourceNode.getId(), sourceAddress.getHostString(), sourceAddress.getPort(), payload);
                l.onReceive(sourceNode, data);
            }
            // If source is unknown, we silently drop the message.
        });
    }

    @Override
    public void send(NodeInfo destination, byte[] payload) {
        try {
            //log.debug("sending to node {}: to {}:{} payload: {}", destination.getId(), destination.getAddress().getHostString(), destination.getAddress().getPort(), payload);
            udpEndpoint.send(payload, destination.getAddress());
        } catch (Exception e) {
            // For now we do not escalate, but a real implementation should log/handle this.
        }
    }

    /**
     * Allows rewiring the upper-layer listener without reconstructing the UDP stack.
     */
    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void shutdown() {
        udpEndpoint.stop();
    }
}

