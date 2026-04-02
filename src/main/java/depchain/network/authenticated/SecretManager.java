package depchain.network.authenticated;

import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import depchain.crypto.Crypto;
import depchain.network.Message;

public class SecretManager {
    private int nodeId;
    private final PrivateKey nodePrivateKey;
    private final Map<Integer, byte[]> secrets = new ConcurrentHashMap<>();
    private final Map<Integer, KeyPair> keyPairs = new ConcurrentHashMap<>();

    public SecretManager(int nodeId, PrivateKey nodePrivateKey) {
        this.nodeId = nodeId;
        this.nodePrivateKey = nodePrivateKey;
    }

    public byte[] getSecret(int nodeId) {
        return this.secrets.get(nodeId);
    }

    public boolean secretEstablished(int nodeId) {
        return this.secrets.get(nodeId) != null;
    }

    public boolean isPending(int nodeId) {
        return this.keyPairs.get(nodeId) != null;
    }

    public byte[] startHandshake(int destId, int seqNumber) throws Exception {
        KeyPair keyPair = Crypto.generateKeyPair();
        this.keyPairs.put(destId, keyPair);

        byte[] pubKeyEncoded = keyPair.getPublic().getEncoded();
        Message keyExchange = new Message(this.nodeId, seqNumber, pubKeyEncoded);
        keyExchange.isHandshake = true;
        byte[] serialized = keyExchange.serialize(this.nodePrivateKey);

        byte[] toSend = new byte[1 + serialized.length];
        toSend[0] = AuthenticatedPerfectLinkMultiplexer.START_HANDSHAKE;
        System.arraycopy(serialized, 0, toSend, 1, serialized.length);
        return toSend;
    }

    public byte[] middleHandshake(Message rcvdKeyExchange, int seqNumber, PublicKey destPublicKey) throws Exception {
        int srcId = rcvdKeyExchange.srcId;
        byte[] pubKeyEncoded = rcvdKeyExchange.payload;
        byte[] digitalSignature = rcvdKeyExchange.authenticity;

        if (!Crypto.verify(rcvdKeyExchange.serializeWithoutAuthenticity(), digitalSignature, destPublicKey)) {
            throw new SecurityException("Could not validate the signature");
        }

        KeyPair keyPair = Crypto.generateKeyPair(pubKeyEncoded);
        byte[] secret = Crypto.deriveSecret(pubKeyEncoded, keyPair.getPrivate());
        this.secrets.put(srcId, secret);

        byte[] newPublicKeyEncoded = keyPair.getPublic().getEncoded();
        Message keyExchange = new Message(this.nodeId, seqNumber, newPublicKeyEncoded);
        keyExchange.isHandshake = true;
        byte[] serialized = keyExchange.serialize(this.nodePrivateKey);

        byte[] toSend = new byte[1 + serialized.length];
        toSend[0] = AuthenticatedPerfectLinkMultiplexer.FINISH_HANDSHAKE;
        System.arraycopy(serialized, 0, toSend, 1, serialized.length);
        return toSend;
    }

    public int finishHandshake(Message rcvdKeyExchange, PublicKey srcPublicKey) throws Exception {
        int srcId = rcvdKeyExchange.srcId;
        byte[] pubKeyEncoded = rcvdKeyExchange.payload;
        byte[] digitalSignature = rcvdKeyExchange.authenticity;

        if (!Crypto.verify(rcvdKeyExchange.serializeWithoutAuthenticity(), digitalSignature, srcPublicKey)) {
            throw new SecurityException("Could not validate the signature");
        }

        KeyPair keyPair = this.keyPairs.get(srcId);
        if (keyPair == null) {
            throw new SecurityException("Handshake was not initiated");
        }

        byte[] secret = Crypto.deriveSecret(pubKeyEncoded, keyPair.getPrivate());
        this.secrets.put(srcId, secret);

        return rcvdKeyExchange.seqNumber;
    }
}
