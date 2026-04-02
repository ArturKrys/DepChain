package depchain.hotstuff;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

public class Message {
    public byte type;
    public int viewNumber;
    public byte[] nodeHash;
    public QuorumCertificate justify = null;
    public byte[] partialSig = null;

    public Message(byte type, int curView, byte[] nodeHash) {
        this.type = type;
        this.viewNumber = curView;
        this.nodeHash = nodeHash;
    }

    public Message(byte type, int curView, byte[] nodeHash, QuorumCertificate justify) {
        this.type = type;
        this.viewNumber = curView;
        this.nodeHash = nodeHash;
        this.justify = justify;
    }

    public Message(byte type, int curView, byte[] nodeHash, QuorumCertificate justify, byte[] partialSig) {
        this.type = type;
        this.viewNumber = curView;
        this.nodeHash = nodeHash;
        this.justify = justify;
        this.partialSig = partialSig;
    }

    public void setPartialSig() {
        // this.partialSig = tsign(this.type, this.viewNumber, this.node);
    }

    public Message voteMessage(byte type, int curView, byte[] nodeHash, QuorumCertificate justify) {
        Message voteMessage = new Message(type, curView, nodeHash, justify);
        voteMessage.setPartialSig();
        return voteMessage;
    }

    public byte[] serialize() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeByte(HotStuffNode.NORMAL);
            serializeCore(out);
        }
        return baos.toByteArray();
    }

    public void serializeCore(DataOutputStream out) throws Exception {
        out.writeByte(this.type);
        out.writeInt(this.viewNumber);
        if (nodeHash == null) {
            out.writeByte(0);
        } else {
            out.writeByte(1);
            out.writeInt(nodeHash.length);
            out.write(nodeHash);
        }
        if (justify == null) {
            out.writeByte(0);
        } else {
            out.writeByte(1);
            byte[] j = justify.serialize();
            out.writeInt(j.length);
            out.write(j);
        }
        if (partialSig == null) {
            out.writeByte(0);
        } else {
            out.writeByte(1);
            out.writeInt(partialSig.length);
            out.write(partialSig);
        }
    }

    public static Message deserialize(byte[] payload) throws Exception {
        if (payload == null || payload.length < 1) {
            throw new IOException("Empty payload");
        }

        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            byte kind = in.readByte();
            byte type = in.readByte();
            int viewNumber = in.readInt();
            byte[] nodeHash = null;
            if (in.readByte() == 1) {
                nodeHash = in.readNBytes(in.readInt());
            }
            QuorumCertificate justify = null;
            if (in.readByte() == (byte) 1) {
                justify = QuorumCertificate.deserialize(in.readNBytes(in.readInt()));
            }
            byte[] partialSig = null;
            if (in.readByte() == (byte) 1) {
                partialSig = in.readNBytes(in.readInt());
            }
            if (kind == HotStuffNode.NORMAL) {
                return new Message(type, viewNumber, nodeHash, justify, partialSig);
            } else if (kind == HotStuffNode.PROPOSAL) {
                byte[] nodeBytes = in.readNBytes(in.readInt());
                return new ProposalMessage(type, viewNumber, nodeHash, justify, nodeBytes);
            } else {
                throw new IOException("Unknown message kind");
            }
        }
    }
}
