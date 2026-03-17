package depchain.network.authenticated;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;
import depchain.crypto.CryptoProvider;
import depchain.network.stubborn.StubbornLink;
import depchain.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Authenticated Perfect Links (APL using Stubborn Links).
 * APL1 Reliable delivery, APL2 No duplication, APL3 Authenticity.
 * Uses delivered set for no duplication and CryptoProvider for authenticate/verify.
 */
public class BasicAuthenticatedPerfectLink implements AuthenticatedPerfectLink, StubbornLink.Listener {

    private static final Log log = Log.forClass(BasicAuthenticatedPerfectLink.class);

    private final SystemConfig config;
    private final CryptoProvider cryptoProvider;
    private final StubbornLink stubbornLink;
    private final Listener listener;

    private final AtomicLong nextSeqNo = new AtomicLong(1);

    // Duplicate suppression: (senderId, seqNo) pairs.
    private final Set<String> delivered = new HashSet<>();

    public BasicAuthenticatedPerfectLink(SystemConfig config,
                                         CryptoProvider cryptoProvider,
                                         StubbornLink stubbornLink,
                                         Listener listener) {
        this.config = Objects.requireNonNull(config);
        this.cryptoProvider = Objects.requireNonNull(cryptoProvider);
        this.stubbornLink = Objects.requireNonNull(stubbornLink);
        this.listener = Objects.requireNonNull(listener);
    }

    @Override
    public void send(NodeInfo destination, byte[] payload) {
        NodeInfo localNode = config.getLocalNode();
        PrivateKey privateKey = config.getLocalPrivateKey();
        if (privateKey == null) {
            throw new IllegalStateException("Local private key not configured");
        }

        try {
            long seqNo = nextSeqNo.getAndIncrement();

            byte[] toSign = dataToSign(localNode.getId(), destination.getId(), seqNo, payload);
            byte[] signature = cryptoProvider.sign(toSign, privateKey);

            byte[] framed = frameMessage(localNode.getId(), destination.getId(), seqNo, payload, signature);
            //log.debug("sending to node {}, seqNo={}, payload={}, signature={}", destination.getId(), seqNo, payload, signature);
            stubbornLink.send(destination, framed);
        } catch (Exception e) {
            // In a full implementation we would log or throw; for now we fail fast.
            throw new RuntimeException("Failed to send authenticated message", e);
        }
    }

    @Override
    public void onReceive(NodeInfo source, byte[] payload) {
        try {
            Message m = parseMessage(payload);
            if (m.senderId != source.getId()) {
                // Sender id in header does not match transport-level source.
                return;
            }

            if (m.destId != config.getLocalId()) {
                // Not intended for this receiver.
                return;
            }

            Optional<NodeInfo> senderInfoOpt = config.getById(m.senderId);
            if (senderInfoOpt.isEmpty()) {
                return;
            }
            PublicKey publicKey = senderInfoOpt.get().getPublicKey();
            if (publicKey == null) {
                // Cannot verify without a key; drop for now.
                return;
            }

            byte[] toVerify = dataToSign(m.senderId, m.destId, m.seqNo, m.payload);
            boolean ok = cryptoProvider.verify(toVerify, m.signature, publicKey);
            if (!ok) {
                return;
            }

            String dupKey = m.senderId + ":" + m.seqNo;
            synchronized (delivered) {
                if (!delivered.add(dupKey)) {
                    return; // duplicate
                }
            }

            //log.debug("received from node {}: senderId={}, seqNo={}, payload:{}, delivering to listener", source.getId(), m.senderId, m.seqNo, m.payload));
            listener.onReceive(source, m.payload);
        } catch (Exception e) {
            // Malformed message; ignore.
        }
    }

    private static byte[] dataToSign(int senderId, int destId, long seqNo, byte[] payload) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(senderId);
            out.writeInt(destId);
            out.writeLong(seqNo);
            out.write(payload);
        }
        return baos.toByteArray();
    }

    private static byte[] frameMessage(int senderId, int destId, long seqNo, byte[] payload, byte[] signature) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(senderId);
            out.writeInt(destId);
            out.writeLong(seqNo);
            out.writeInt(payload.length);
            out.writeInt(signature.length);
            out.write(payload);
            out.write(signature);
        }
        return baos.toByteArray();
    }

    private static Message parseMessage(byte[] data) throws Exception {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            int senderId = in.readInt();
            int destId = in.readInt();
            long seqNo = in.readLong();
            int payloadLen = in.readInt();
            int sigLen = in.readInt();

            byte[] payload = new byte[payloadLen];
            in.readFully(payload);

            byte[] signature = new byte[sigLen];
            in.readFully(signature);

            return new Message(senderId, destId, seqNo, payload, signature);
        }
    }

    private record Message(int senderId, int destId, long seqNo, byte[] payload, byte[] signature) {
    }
}

