package depchain.network;

import java.nio.ByteBuffer;
import java.security.PrivateKey;
import java.util.Arrays;

import depchain.crypto.Crypto;

public class Message {
    public int srcId = -1;
    public int seqNumber = -1;
    public boolean isHandshake = false;
    public byte[] payload = null;
    public byte[] authenticity = null;
    
    public Message(int srcId, int seqNumber, byte[] payload) {
        this.srcId = srcId;
        this.seqNumber = seqNumber;
        this.payload = payload;
    }

    public Message(int srcId, int seqNumber, boolean isHandshake, byte[] payload, byte[] authenticity) {
        this.srcId = srcId;
        this.seqNumber = seqNumber;
        this.isHandshake = isHandshake;
        this.payload = payload;
        this.authenticity = authenticity;
    }
    
    public byte[] serializeWithoutAuthenticity() {
        ByteBuffer buf = ByteBuffer.allocate(Integer.BYTES * 4  + payload.length);
        buf.putInt(srcId);
        buf.putInt(seqNumber);
        buf.putInt(isHandshake ? 1 : 0);
        buf.putInt(payload.length);
        buf.put(payload);
        return buf.array();
    }
    
    public byte[] serialize(byte[] secret) throws Exception {
        byte[] core = serializeWithoutAuthenticity();
        byte[] mac = Crypto.computeHmac(core, secret);
        ByteBuffer buf = ByteBuffer.allocate(core.length + Integer.BYTES + mac.length);
        buf.put(core);
        buf.putInt(mac.length);
        buf.put(mac);
        return buf.array();
    }

    public byte[] serialize(PrivateKey priv) throws Exception {
        byte[] core = serializeWithoutAuthenticity();
        byte[] ds = Crypto.sign(core, priv);
        ByteBuffer buf = ByteBuffer.allocate(core.length + Integer.BYTES + ds.length);
        buf.put(core);
        buf.putInt(ds.length);
        buf.put(ds);
        return buf.array();
    }

    public static Message deserialize(byte[] data) throws Exception {
        ByteBuffer buf = ByteBuffer.wrap(data);
        int srcId = buf.getInt();
        int seqNum = buf.getInt();
        boolean isHandshake = buf.getInt() == 0 ? false : true;
        int payloadLen = buf.getInt();
        byte[] payload = new byte[payloadLen];
        buf.get(payload);
        int macLen = buf.getInt();
        byte[] mac = new byte[macLen];
        buf.get(mac);
        return new Message(srcId, seqNum, isHandshake, payload, mac);
    }

    public String toString() {
        return isHandshake ? "handshake message" : ("srcId=" + srcId + ", seqNum=" + seqNumber + ", payload=" + new String(payload) + ", authenticity=" + (authenticity != null ? authenticity.hashCode() : ""));
    }

    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Message)) return false;
        Message m = (Message) o;
        return srcId == m.srcId && seqNumber == m.seqNumber && Arrays.equals(payload, m.payload) && Arrays.equals(authenticity, m.authenticity);
    }
}
