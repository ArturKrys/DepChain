package depchain.network.authenticated;

import java.nio.ByteBuffer;

import java.security.PrivateKey;

import depchain.crypto.Crypto;

public class KeyExchange {
    public int srcId = -1;
    public int seqNumber = -1;
    public byte[] pubEncoded = null;
    public byte[] ds = null;

    public KeyExchange(int srcId, int seqNumber, byte[] pubEncoded, byte[] ds) {
        this.srcId = srcId;
        this.seqNumber = seqNumber;
        this.pubEncoded = pubEncoded;
        this.ds = ds;
    }

    public KeyExchange(int srcId, int seqNumber, byte[] pubEncoded) {
        this.srcId = srcId;
        this.seqNumber = seqNumber;
        this.pubEncoded = pubEncoded;
    }

    public byte[] serializeWithoutDigitalSignature() {
        ByteBuffer buf = ByteBuffer.allocate(Integer.BYTES * 3 + pubEncoded.length);
        buf.putInt(srcId);
        buf.putInt(seqNumber);
        buf.putInt(pubEncoded.length);
        buf.put(pubEncoded);
        return buf.array();
    }

    public byte[] serialize(PrivateKey priv) throws Exception {
        byte[] core = serializeWithoutDigitalSignature();
        byte[] ds = Crypto.sign(core, priv);
        ByteBuffer buf = ByteBuffer.allocate(core.length + Integer.BYTES + ds.length);
        buf.put(core);
        buf.putInt(ds.length);
        buf.put(ds);
        return buf.array();
    }

    public static KeyExchange deserialize(byte[] data) throws Exception {
        ByteBuffer buf = ByteBuffer.wrap(data);
        int srcId = buf.getInt();
        int seqNum = buf.getInt();
        int payloadLen = buf.getInt();
        byte[] payload = new byte[payloadLen];
        buf.get(payload);
        int dsLen = buf.getInt();
        byte[] ds = new byte[dsLen];
        buf.get(ds);
        return new KeyExchange(srcId, seqNum, payload, ds);
    }
}
