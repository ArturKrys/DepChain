package depchain.hotstuff;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

public class ProposalMessage extends Message {
    public byte[] nodeBytes;

    public ProposalMessage(byte type, int curView, byte[] nodeHash, QuorumCertificate justify, byte[] nodeBytes) {
        super(type, curView, nodeHash, justify);
        this.nodeBytes = nodeBytes;
    }

    public byte[] serialize() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeByte(HotStuffNode.PROPOSAL);
            serializeCore(out);
            out.writeInt(nodeBytes.length);
            out.write(nodeBytes);
        }
        return baos.toByteArray();
    }

    public static ProposalMessage deserialize(byte[] payload) throws Exception {
        if (payload == null || payload.length < 1) {
            throw new IOException("Empty payload");
        }

        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            Message msg = Message.deserialize(in.readNBytes(in.readInt()));
            byte[] nodeBytes = in.readNBytes(in.readInt());
            return new ProposalMessage(msg.type, msg.viewNumber, msg.nodeHash, msg.justify, nodeBytes);
        }
    }
}
