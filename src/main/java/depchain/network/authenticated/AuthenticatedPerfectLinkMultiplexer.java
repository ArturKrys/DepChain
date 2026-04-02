package depchain.network.authenticated;

import java.net.DatagramPacket;
import java.net.InetSocketAddress;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;
import depchain.network.Listener;

import depchain.util.Log;

public class AuthenticatedPerfectLinkMultiplexer implements Listener {
    public static final byte HEARTBEAT = 0;
    public static final byte START_HANDSHAKE = 1;
    public static final byte FINISH_HANDSHAKE = 2;
    public static final byte ACK = 3;
    public static final byte CONSENSUS = 4;
    public static final byte REQUEST = 5;

    private final Log log = new Log(AuthenticatedPerfectLinkMultiplexer.class, true);

    private final SystemConfig config;
    private AuthenticatedPerfectLink authenticatedPerfectLink;
    private HeartbeatReceiver heartbeatReceiver;

    public AuthenticatedPerfectLinkMultiplexer(AuthenticatedPerfectLink authenticatedPerfectLink, SystemConfig config) {
        this.config = config;
        this.authenticatedPerfectLink = authenticatedPerfectLink;
    }

    public void setAuthenticatedPerfectLink(AuthenticatedPerfectLink authenticatedPerfectLink) {
        this.authenticatedPerfectLink = authenticatedPerfectLink;
    }

    public void setHeartbeatReceiver(HeartbeatReceiver heartbeatReceiver) {
        this.heartbeatReceiver = heartbeatReceiver;
    }

    public void send(int destId, byte[] payload) {
        try {
            authenticatedPerfectLink.send(destId, payload);
        } catch (Exception e) {
            log.error(e.getMessage());
        }
    }

    public void deliver(DatagramPacket packet) {
        byte[] payload = packet.getData();
        if (payload == null || payload.length == 0) {
            log.debug(config.getId(), "Received packet has no data");
            return;
        }

        byte type = payload[0];
        if (type == HEARTBEAT) {
            // log.debug(config.getId(), "Received HEARTBEAT");
            HeartbeatReceiver r = heartbeatReceiver;
            if (r != null) {
                InetSocketAddress srcAddress = (InetSocketAddress) packet.getSocketAddress();
                NodeInfo src = this.config.getByAddress(srcAddress);
                if (src == null) {
                    log.debug(config.getId(), "No node with address " + srcAddress.getHostName() + ":" + srcAddress.getPort());
                } else {
                    r.onHeartbeatFrom(src.getId());
                }
            }
        } else if (type == START_HANDSHAKE) {
            // log.debug(config.getId(), "Received START");
            byte[] data = new byte[packet.getLength() - 1];
            System.arraycopy(packet.getData(), 1, data, 0, data.length);
            packet.setData(data);
            try {
                authenticatedPerfectLink.handleStartHandshake(packet);
            } catch (Exception e) {
                log.error(e.getMessage());
            }
        } else if (type == FINISH_HANDSHAKE) {
            // log.debug(config.getId(), "Received FINISH");
            byte[] data = new byte[packet.getLength() - 1];
            System.arraycopy(packet.getData(), 1, data, 0, data.length);
            packet.setData(data);
            try {
                authenticatedPerfectLink.handleFinishHandshake(packet);
            } catch (Exception e) {
                log.error(e.getMessage());
            }
        } else if (type == ACK) {
            // log.debug(config.getId(), "Received ACK");
            byte[] data = new byte[packet.getLength() - 1];
            System.arraycopy(packet.getData(), 1, data, 0, data.length);
            packet.setData(data);
            try {
                authenticatedPerfectLink.deliverAck(packet);
            } catch (Exception e) {
                log.error(e.getMessage());
            }
        } else if (type == CONSENSUS) {
            // log.debug(config.getId(), "Received MESSAGE");
            byte[] data = new byte[packet.getLength() - 1];
            System.arraycopy(packet.getData(), 1, data, 0, data.length);
            packet.setData(data);
            try {
                authenticatedPerfectLink.deliver(packet);
            } catch (Exception e) {
                log.error(e.getMessage());
            }
        } else if (type == REQUEST) {
            // log.debug(config.getId(), "Received REQUEST");
            byte[] data = new byte[packet.getLength() - 1];
            System.arraycopy(packet.getData(), 1, data, 0, data.length);
            packet.setData(data);
            try {
                authenticatedPerfectLink.deliver(packet);
            } catch (Exception e) {
                log.error(e.getMessage());
            }
        } else {
            log.debug(config.getId(), "Format of received message not recognized");
        }
    }

    public void sendHeartbeatToAll() throws Exception {
        // log.debug(config.getId(), "Sending HEARTBEAT");
        byte[] payload = new byte[] { HEARTBEAT };
        for (NodeInfo member : config.getMembers()) {
            if (member.getId() == config.getId()) continue;
            authenticatedPerfectLink.fairLossLink.send(payload, member.getAddress());
        }
    }

    public interface HeartbeatReceiver {
        void onHeartbeatFrom(int nodeId);
    }
}
