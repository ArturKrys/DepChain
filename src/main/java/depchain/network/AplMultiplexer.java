package depchain.network;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;
import depchain.network.authenticated.AuthenticatedPerfectLink;

import java.util.Arrays;
import java.util.Objects;

/**
 * Multiplexes consensus and heartbeat traffic over one APL. Wire format: first byte 0 = consensus, 1 = heartbeat.
 * Allows a timeout-based failure detector to send/receive heartbeats without affecting consensus payloads.
 */
public class AplMultiplexer implements AuthenticatedPerfectLink.Listener, ConsensusNetwork {

    private static final byte TYPE_CONSENSUS = 0;
    private static final byte TYPE_HEARTBEAT = 1;

    private final SystemConfig config;
    private volatile AuthenticatedPerfectLink apl;

    private volatile AuthenticatedPerfectLink.Listener consensusListener;
    private volatile HeartbeatReceiver heartbeatReceiver;

    public AplMultiplexer(SystemConfig config) {
        this.config = Objects.requireNonNull(config);
    }

    /** Set after APL is created (APL uses this as listener). */
    public void setApl(AuthenticatedPerfectLink apl) {
        this.apl = Objects.requireNonNull(apl);
    }

    public void setConsensusListener(AuthenticatedPerfectLink.Listener consensusListener) {
        this.consensusListener = consensusListener;
    }

    public void setHeartbeatReceiver(HeartbeatReceiver heartbeatReceiver) {
        this.heartbeatReceiver = heartbeatReceiver;
    }

    @Override
    public void onReceive(NodeInfo source, byte[] payload) {
        if (payload == null || payload.length < 1) return;
        byte type = payload[0];
        if (type == TYPE_CONSENSUS) {
            AuthenticatedPerfectLink.Listener l = consensusListener;
            if (l != null && payload.length > 1) {
                l.onReceive(source, Arrays.copyOfRange(payload, 1, payload.length));
            }
        } else if (type == TYPE_HEARTBEAT) {
            HeartbeatReceiver r = heartbeatReceiver;
            if (r != null) {
                r.onHeartbeatFrom(source.getId());
            }
        }
    }

    @Override
    public void send(NodeInfo destination, byte[] payload) {
        AuthenticatedPerfectLink a = apl;
        if (a == null) return;
        byte[] framed = new byte[1 + payload.length];
        framed[0] = TYPE_CONSENSUS;
        System.arraycopy(payload, 0, framed, 1, payload.length);
        a.send(destination, framed);
    }

    /** Sends a heartbeat to all other members (for failure detector). */
    public void sendHeartbeatToAll() {
        AuthenticatedPerfectLink a = apl;
        if (a == null) return;
        byte[] payload = new byte[] { TYPE_HEARTBEAT };
        for (NodeInfo member : config.getMembers()) {
            if (member.getId() == config.getLocalId()) continue;
            a.send(member, payload);
        }
    }

    public interface HeartbeatReceiver {
        void onHeartbeatFrom(int nodeId);
    }
}
