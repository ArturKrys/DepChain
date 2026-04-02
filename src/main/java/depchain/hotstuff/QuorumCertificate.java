package depchain.hotstuff;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

import java.util.List;

public class QuorumCertificate {
    public byte type;
    public int viewNumber;
    public byte[] nodeHash;
    public byte[] signature;

    public QuorumCertificate(byte type, int viewNumber, byte[] nodeHash, byte[] signature) {
        this.type = type;
        this.viewNumber = viewNumber;
        this.nodeHash = nodeHash;
        this.signature = signature;
    }

    public QuorumCertificate(byte type, int viewNumber, byte[] nodeHash, List<byte[]> partialSigs) {
        this.type = type;
        this.viewNumber = viewNumber;
        this.nodeHash = nodeHash;
        // TODO
        // this.signature = tcombine(partialSigs);
    }

    public byte[] serialize() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.write(type);
            out.writeInt(viewNumber);
            out.writeInt(nodeHash.length);
            out.write(nodeHash);
            out.writeInt(signature.length);
            out.write(signature);
        }
        return baos.toByteArray();
    }

    public static QuorumCertificate deserialize(byte[] payload) throws Exception {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            byte type = in.readByte();
            int viewNumber = in.readInt();
            byte[] nodeHash = in.readNBytes(in.readInt());
            byte[] signature = in.readNBytes(in.readInt());
            return new QuorumCertificate(type, viewNumber, nodeHash, signature);
        }
    }
}
