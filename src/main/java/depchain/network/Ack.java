package depchain.network;

import java.nio.ByteBuffer;

import depchain.crypto.Crypto;

public class Ack {
    public int srcId = -1;
    public int seqNum = -1;
    public byte[] mac = null;

    public Ack(int srcId, int seqNum) {
        this.srcId = srcId;
        this.seqNum = seqNum;
    }
   
    public Ack(int srcId, int seqNum, byte[] mac) {
        this.srcId = srcId;
        this.seqNum = seqNum;
        this.mac = mac;
    }

    public byte[] serializeWithoutMac() {
        ByteBuffer buf = ByteBuffer.allocate(Integer.BYTES * 2);
        buf.putInt(srcId);
        buf.putInt(seqNum);
        return buf.array();
    }
    
    public byte[] serialize(byte[] secret) throws Exception {
        byte[] core = serializeWithoutMac();
        byte[] mac = Crypto.computeHmac(core, secret);
        ByteBuffer buf = ByteBuffer.allocate(core.length + Integer.BYTES + mac.length);
        buf.put(core);
        buf.putInt(mac.length);
        buf.put(mac);
        return buf.array();
    }
    
    public static Ack deserialize(byte[] data) throws Exception {
        ByteBuffer buf = ByteBuffer.wrap(data);
        int srcId = buf.getInt();
        int seqNum = buf.getInt();
        int macLen = buf.getInt();
        byte[] mac = new byte[macLen];
        buf.get(mac);
        return new Ack(srcId, seqNum, mac);
    }
}
