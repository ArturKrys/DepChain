package depchain.network.authenticated;

import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.net.SocketException;

import java.util.LinkedList;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;

import depchain.crypto.Crypto;

import depchain.network.Ack;
import depchain.network.ConsensusNetwork;
import depchain.network.Listener;
import depchain.network.Message;
import depchain.network.fairloss.FairLossLink;
import depchain.network.stubborn.StubbornLink;

import depchain.util.Log;

/*
 * APL1: reliable delivery
 * APL2: no duplication
 * APL3: authenticity
 */
public class AuthenticatedPerfectLinkControlled implements Listener {
    private static final int WINDOW_SIZE = 128;

    private final Log log = new Log(AuthenticatedPerfectLinkControlled.class, true);

    private final int nodeId;
    private final InetSocketAddress nodeAddress;
    private final StubbornLink stubbornLink;
    private final FairLossLink fairLossLink;
    private final SystemConfig config;
    private final SecretManager secretManager;
    private final AuthenticatedPerfectLinkMultiplexerControlled multiplexer;
    private final ConsensusNetwork listener;

    private final Map<Integer, Integer> lastDelivered = new ConcurrentHashMap<>();
    private final Map<Integer, Map<Integer, Message>> window = new ConcurrentHashMap<>();

    private final Map<Integer, Integer> nextSeq = new ConcurrentHashMap<>();
    private final Map<Integer, Queue<byte[]>> pendingKey = new ConcurrentHashMap<>();
    private final Map<Integer, Map<Integer, ScheduledFuture<?>>> pendingAck = new ConcurrentHashMap<>();

    private boolean forgePacket = false;
    private boolean tamperMac = false;
    private boolean saveForReplay = false;
    private byte[] replay;

    public AuthenticatedPerfectLinkControlled(int nodeId, InetSocketAddress nodeAddress, SystemConfig config, ConsensusNetwork listener) throws SocketException {
        this.nodeId = nodeId;
        this.nodeAddress = nodeAddress;
        this.multiplexer = new AuthenticatedPerfectLinkMultiplexerControlled(this, nodeId);
        this.stubbornLink = new StubbornLink(nodeId, nodeAddress, multiplexer);
        this.fairLossLink = stubbornLink.getFairLossLink();
        this.config = config;
        this.secretManager = new SecretManager(nodeId, config.getPrivateKey());
        this.listener = listener;
    }

    public void forgePacket(boolean forgePacket) {
        this.forgePacket = forgePacket;
    }

    public void tamperMac(boolean tamperMac) {
        this.tamperMac = tamperMac;
    }

    public void saveForReplay(boolean saveForReplay) {
        this.saveForReplay = saveForReplay;
    }

    public void replay(InetSocketAddress addr) {
        this.stubbornLink.send(this.replay, addr);
    }

    public synchronized void send(int destId, byte[] payload) throws Exception {
        NodeInfo destNode = this.config.getById(destId);
        if (destNode == null) {
            log.debug(this.nodeId, "No node with id " + destId);
            return;
        }

        byte[] sharedSecret = this.secretManager.getSecret(destId);
        if (sharedSecret == null) {
            if (!this.secretManager.isPending(destId)) {
                int seqNumber = this.nextSeq.getOrDefault(destId, 1);
                byte[] toSend = this.secretManager.startHandshake(destId, seqNumber);
                log.debug(this.nodeId, "Sending START to node " + destId + " with seqNum " + seqNumber);
                ScheduledFuture<?> sendHandle = this.stubbornLink.send(toSend, destNode.getAddress());
                this.pendingAck.computeIfAbsent(destId, k -> new ConcurrentHashMap<>()).put(seqNumber, sendHandle);
                this.nextSeq.put(destId, seqNumber + 1);
            }
            this.pendingKey.computeIfAbsent(destId, k -> new LinkedList<>()).add(payload);
            return;
        }

        int seqNumber = this.nextSeq.getOrDefault(destId, 1);
        Message msg = new Message(forgePacket ? (this.nodeId+1)%this.config.getN() : this.nodeId, seqNumber, payload);
        byte[] toSend = msg.serialize(sharedSecret);
        byte[] framed = new byte[1 + toSend.length];
        framed[0] = AuthenticatedPerfectLinkMultiplexer.CONSENSUS;
        System.arraycopy(toSend, 0, framed, 1, toSend.length);
        if (this.saveForReplay) {
            this.replay = framed;
        }
        if (this.tamperMac) {
            byte[] tmp = new byte[framed.length - 1];
            System.arraycopy(framed, 0, tmp, 0, tmp.length);
            framed = tmp;
        }
        log.debug(this.nodeId, "Sending MESSAGE to node " + destId + " with seqNum " + seqNumber);
        // log.debug(this.nodeId, "Sending MESSAGE (" + msg.toString() + ") to node " + destId + " with seqNum " + seqNumber);
        ScheduledFuture<?> sendHandle = this.stubbornLink.send(framed, destNode.getAddress());
        this.pendingAck.computeIfAbsent(destId, k -> new ConcurrentHashMap<>()).put(seqNumber, sendHandle);
        this.nextSeq.put(destId, seqNumber + 1);
    }

    public synchronized boolean validHandshake(DatagramPacket packet) throws Exception {
        InetSocketAddress srcAddress = (InetSocketAddress) packet.getSocketAddress();
        NodeInfo srcNode = this.config.getByAddress(srcAddress);
        if (srcNode == null) {
            log.debug(this.nodeId, "No node associated with the address " + packet.getAddress().getHostName() + ":" + packet.getPort()); // TODO byzantine
            return false;
        }

        Message keyExchange;
        try {
            keyExchange = Message.deserialize(packet.getData());
        } catch (Exception e) {
            log.debug(this.nodeId, "Handshake has an incorrect format"); // TODO byzantine
            return false;
        }

        int srcId = keyExchange.srcId;
        if (srcId != srcNode.getId()) {
            log.debug(this.nodeId, "The srcId in the message does not match the source node id"); // TODO byzantine
            return false;
        }

        int seqNumber = keyExchange.seqNumber;
        int last = this.lastDelivered.getOrDefault(srcId, 0);

        if (seqNumber <= last) {  // duplicate or seqNum <= 0
            log.debug(this.nodeId, "Message is a duplicate");
            // log.debug(this.nodeId, "Message is a duplicate - seqNum=" + seqNumber + ", last=" + last + " 1");
            sendAck(srcId, seqNumber);
            return false;
        }

        if (seqNumber > last + WINDOW_SIZE) { // outside window
            log.debug(this.nodeId, "Message sequence number is outside the receiving window");
            return false;
        }

        if (this.secretManager.secretEstablished(srcId)) {
            log.debug(this.nodeId, "There is already a shared secret with node " + srcId);
            sendAck(srcId, keyExchange.seqNumber);
            return false;
        }

        return true;
    }

    public synchronized void handleStartHandshake(DatagramPacket packet) throws Exception {
        if (!validHandshake(packet)) {
            return;
        }

        NodeInfo srcNode = this.config.getByAddress((InetSocketAddress) packet.getSocketAddress());
        int srcId = srcNode.getId();
        if (this.secretManager.isPending(srcId) && this.nodeId < srcId) {
            log.debug(this.nodeId, "Ignoring handshake since our id is lower than the source one");
            return;
        } else {
            try {
                int seqNumber = this.nextSeq.getOrDefault(srcId, 1);
                Message keyExchange = Message.deserialize(packet.getData());
                byte[] toSend = this.secretManager.middleHandshake(keyExchange, seqNumber, srcNode.getPublicKey());
                log.debug(this.nodeId, "Sending FINISH to node " + srcId + " with seqNum " + seqNumber);
                ScheduledFuture<?> sendHandle = this.stubbornLink.send(toSend, srcNode.getAddress());
                this.nextSeq.put(srcId, seqNumber + 1);
                this.pendingAck.computeIfAbsent(srcId, k -> new ConcurrentHashMap<>()).put(seqNumber, sendHandle);

                Queue<byte[]> queue = this.pendingKey.get(srcId);
                if (queue != null) {
                    for (byte[] payload : queue) {
                        send(srcId, payload);
                    }
                }
                this.pendingKey.remove(srcId);

                int seqNum = keyExchange.seqNumber;
                int last = lastDelivered.getOrDefault(keyExchange.srcId, 0);

                if (seqNum <= last) {  // duplicate or seqNum <= 0
                    // log.debug(this.nodeId, "Message is a duplicate - seqNum=" + seqNumber + ", last=" + last + " 2");
                    log.debug(this.nodeId, "Message is a duplicate");
                    sendAck(srcId, seqNum);
                    return;
                }

                if (seqNum > last + WINDOW_SIZE) { // outside window
                    log.debug(this.nodeId, "Message sequence number is outside the receiving window");
                    return;
                }

                Map<Integer, Message> buffer = this.window.computeIfAbsent(keyExchange.srcId, k -> new ConcurrentHashMap<>());

                Message stored = buffer.get(seqNum);
                if (stored != null) {
                    if (!stored.equals(keyExchange)) {
                        log.debug(this.nodeId, "Stored message does not match the received one"); // TODO byzantine
                        // log.debug(this.nodeId, "Stored message (" + stored.toString() + ") does not match the received one (" + keyExchange.toString() + ")"); // TODO byzantine
                    }
                } else {
                    buffer.put(seqNum, keyExchange);
                }

                int next = last + 1;
                while (buffer.containsKey(next)) {
                    Message m = buffer.remove(next);

                    if (this.listener != null && m != null && !m.isHandshake) {
                        this.listener.deliver(srcNode, m.payload);
                    }
                    sendAck(srcId, next);

                    last = next;
                    next++;
                }


                this.lastDelivered.put(keyExchange.srcId, last);

                if (buffer.isEmpty()) {
                    this.window.remove(keyExchange.srcId);
                }
            } catch (Exception e) {
                log.error(e.getMessage());
                log.debug(this.nodeId, "An error occurred while handling a handshake start");
                return;
            }
        }
    }

    public synchronized void handleFinishHandshake(DatagramPacket packet) throws Exception {
        if (!validHandshake(packet)) {
            log.debug(this.nodeId, "Handshake is not valid");
            return;
        }

        NodeInfo srcNode = this.config.getByAddress((InetSocketAddress) packet.getSocketAddress());
        int srcId = srcNode.getId();
        if (this.secretManager.isPending(srcId)) {
            try {
                log.debug(this.nodeId, "Finishing handshake with node " + srcId);
                Message keyExchange = Message.deserialize(packet.getData());
                int seqNumber = this.secretManager.finishHandshake(keyExchange, srcNode.getPublicKey());
                sendAck(srcId, seqNumber);

                Queue<byte[]> queue = this.pendingKey.get(srcId);
                if (queue != null) {
                    for (byte[] payload : queue) {
                        send(srcId, payload);
                    }
                }
                this.pendingKey.remove(srcId);

                // handle as if deliver
                int seqNum = keyExchange.seqNumber;
                int last = lastDelivered.getOrDefault(keyExchange.srcId, 0);

                if (seqNum <= last) {  // duplicate or seqNum <= 0
                    log.debug(this.nodeId, "Message is a duplicate");
                    // log.debug(this.nodeId, "Message is a duplicate - seqNum=" + seqNumber + ", last=" + last + " 3");
                    sendAck(srcId, seqNum);
                    return;
                }

                if (seqNum > last + WINDOW_SIZE) { // outside window
                    log.debug(this.nodeId, "Message sequence number is outside the receiving window");
                    return;
                }

                Map<Integer, Message> buffer = this.window.computeIfAbsent(keyExchange.srcId, k -> new ConcurrentHashMap<>());

                Message stored = buffer.get(seqNum);
                if (stored != null) {
                    if (!stored.equals(keyExchange)) {
                        log.debug(this.nodeId, "Stored message does not match the received one"); // TODO byzantine
                        // log.debug(this.nodeId, "Stored message (" + stored.toString() + ") does not match the received one (" + keyExchange.toString() + ")"); // TODO byzantine
                    }
                } else {
                    buffer.put(seqNum, keyExchange);
                }

                int next = last + 1;
                while (buffer.containsKey(next)) {
                    Message m = buffer.remove(next);

                    if (this.listener != null && m != null && !m.isHandshake) {
                        this.listener.deliver(srcNode, m.payload);
                    }
                    sendAck(srcId, next);

                    last = next;
                    next++;
                }


                this.lastDelivered.put(keyExchange.srcId, last);

                if (buffer.isEmpty()) {
                    this.window.remove(keyExchange.srcId);
                }
            } catch (Exception e) {
                log.error(e.getMessage());
                log.debug(this.nodeId, "An error occurred while handling a handshake finish");
                return;
            }
        } else {
            log.debug(this.nodeId, "We have not initiated a handshake");
            try {
                int seqNumber = Message.deserialize(packet.getData()).seqNumber;
                sendAck(srcId, seqNumber);
            } catch (Exception e) {
                log.error(e.getMessage());
            }
            return;
        }
    }

    public synchronized void sendAck(int destId, int seqNumber) throws Exception {
        NodeInfo dest = this.config.getById(destId);
        if (dest == null) {
            log.debug(this.nodeId, "No node with id " + destId);
            return;
        }

        if (seqNumber <= 0) {
            log.debug(this.nodeId, "Sequence number <= 0");
            return;
        }

        Ack ack = new Ack(this.nodeId, seqNumber);
        byte[] secret = this.secretManager.getSecret(destId);
        if (secret == null) {
            log.debug(this.nodeId, "There is no established secret with node " + destId);
            return;
        }

        if (seqNumber == lastDelivered.getOrDefault(destId, 0) + 1) {
            this.lastDelivered.put(destId, seqNumber);
        }

        byte[] serialized = ack.serialize(secret);
        byte[] toSend = new byte[1 + serialized.length];
        toSend[0] = AuthenticatedPerfectLinkMultiplexer.ACK;
        System.arraycopy(serialized, 0, toSend, 1, serialized.length);
        log.debug(this.nodeId, "Sending ACK to " + destId + " with seqNum " + seqNumber);
        fairLossLink.send(toSend, dest.getAddress());
    }

    public synchronized void deliver(DatagramPacket packet) {
        NodeInfo src = this.config.getByAddress((InetSocketAddress) packet.getSocketAddress());
        if (src == null) {
            log.debug(this.nodeId, "No node associated with the address " + packet.getAddress().getHostAddress() + ":" + packet.getPort()); // TODO byzantine
            return;
        }

        try {
            Message msg = Message.deserialize(packet.getData());
            int srcId = msg.srcId;

            if (srcId != src.getId()) {
                log.debug(this.nodeId, "The srcId in the message does not match the source node id"); // TODO byzantine
                return;
            }

            byte[] secret = this.secretManager.getSecret(srcId);
            if (secret == null) {
                log.debug(this.nodeId, "No established secret with node " + srcId);
                return;
            }

            if (!Crypto.verifyHmac(msg.serializeWithoutAuthenticity(), secret, msg.authenticity)) {
                log.debug(this.nodeId, "Message MAC does not match the message payload"); // TODO byzantine
                return;
            }

            int seqNum = msg.seqNumber;
            int last = lastDelivered.getOrDefault(msg.srcId, 0);

            if (seqNum <= last) {  // duplicate or seqNum <= 0
                log.debug(this.nodeId, "Message is a duplicate");
                // log.debug(this.nodeId, "Message is a duplicate - seqNum=" + seqNum + ", last=" + last + " 4");
                sendAck(srcId, seqNum);
                return;
            }

            if (seqNum > last + WINDOW_SIZE) { // outside window
                log.debug(this.nodeId, "Message sequence number is outside the receiving window");
                return;
            }

            Map<Integer, Message> buffer = this.window.computeIfAbsent(msg.srcId, k -> new ConcurrentHashMap<>());

            Message stored = buffer.get(seqNum);
            if (stored != null) {
                if (!stored.equals(msg)) {
                    log.debug(this.nodeId, "Stored message does not match the received one"); // TODO byzantine
                    // log.debug(this.nodeId, "Stored message (" + stored.toString() + ") does not match the received one (" + msg.toString() + ")"); // TODO byzantine
                }
            } else {
                buffer.put(seqNum, msg);
            }

            int next = last + 1;
            while (buffer.containsKey(next)) {
                Message m = buffer.remove(next);

                if (this.listener != null && m != null && !m.isHandshake) {
                    this.listener.deliver(src, m.payload);
                }
                sendAck(srcId, next);

                last = next;
                next++;
            }


            this.lastDelivered.put(msg.srcId, last);

            if (buffer.isEmpty()) {
                this.window.remove(msg.srcId);
            }
        } catch (Exception e) {
            log.error(e.getMessage());
        }
    }

    public synchronized void deliverAck(DatagramPacket packet) throws Exception {
        NodeInfo src = this.config.getByAddress((InetSocketAddress) packet.getSocketAddress());
        if (src == null) {
            log.debug(this.nodeId, "No node associated with the address " + packet.getAddress().getHostName() + ":" + packet.getPort()); // TODO byzantine
            return;
        }

        try {
            Ack ack = Ack.deserialize(packet.getData());
            int srcId = ack.srcId;

            if (srcId != src.getId()) {
                log.debug(this.nodeId, "The srcId in the message does not match the source node id"); // TODO byzantine
                return;
            }

            byte[] secret = this.secretManager.getSecret(srcId);
            if (secret == null) {
                log.debug(this.nodeId, "No established secret with node " + srcId);
                return;
            }

            if (!Crypto.verifyHmac(ack.serializeWithoutMac(), secret, ack.mac)) {
                log.debug(this.nodeId, "ACK MAC does not match the ACK payload"); // TODO byzantine
                return;
            }

            int seqNum = ack.seqNum;

            Map<Integer, ScheduledFuture<?>> map = this.pendingAck.get(srcId);
            if (map != null) {
                ScheduledFuture<?> handle = map.remove(seqNum);
                if (handle != null) {
                    handle.cancel(false);
                }
                if (map.isEmpty()) {
                    this.pendingAck.remove(srcId);
                }
            }
        } catch (Exception e) {
            log.error(e.getMessage());
        }
    }

    public synchronized void shutdown() {
        log.debug(this.nodeId, "Shutting down the authenticated perfect link with address " + nodeAddress.getHostName() + ":" + nodeAddress.getPort());
        stubbornLink.shutdown();
    }
}
