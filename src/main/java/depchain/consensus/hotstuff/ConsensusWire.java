package depchain.consensus.hotstuff;

import java.io.*;
import java.util.HashSet;
import java.util.Set;

/**
 * Wire format for consensus messages: type byte + payload.
 * Types: PROPOSAL(1), VOTE(2), PREPARE_QC(3), PRECOMMIT_QC(4), COMMIT_QC(5).
 */
public final class ConsensusWire {

    public static final byte TYPE_PROPOSAL = 1;
    public static final byte TYPE_VOTE = 2;
    public static final byte TYPE_PREPARE_QC = 3;
    public static final byte TYPE_PRECOMMIT_QC = 4;
    public static final byte TYPE_COMMIT_QC = 5;

    private ConsensusWire() {}

    public static byte[] encodeProposal(Block block, QuorumCertificate highQc) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeByte(TYPE_PROPOSAL);
            byte[] blockBytes = block.toBytes();
            out.writeInt(blockBytes.length);
            out.write(blockBytes);
            if (highQc != null) {
                out.writeBoolean(true);
                byte[] qcBytes = highQc.toBytes();
                out.writeInt(qcBytes.length);
                out.write(qcBytes);
            } else {
                out.writeBoolean(false);
            }
        }
        return baos.toByteArray();
    }

    public static byte[] encodeVote(Vote vote) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeByte(TYPE_VOTE);
            byte[] voteBytes = vote.toBytes();
            out.writeInt(voteBytes.length);
            out.write(voteBytes);
        }
        return baos.toByteArray();
    }

    public static byte[] encodeQc(Phase phase, QuorumCertificate qc) throws IOException {
        byte type = phase == Phase.PREPARE ? TYPE_PREPARE_QC
                : phase == Phase.PRE_COMMIT ? TYPE_PRECOMMIT_QC
                : TYPE_COMMIT_QC;
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeByte(type);
            byte[] qcBytes = qc.toBytes();
            out.writeInt(qcBytes.length);
            out.write(qcBytes);
        }
        return baos.toByteArray();
    }

    public static Message decode(byte[] payload) throws IOException {
        if (payload == null || payload.length < 1) {
            throw new IOException("Empty payload");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            byte type = in.readByte();
            switch (type) {
                case TYPE_PROPOSAL: {
                    int blockLen = in.readInt();
                    byte[] blockBytes = new byte[blockLen];
                    in.readFully(blockBytes);
                    Block block = Block.fromBytes(blockBytes);
                    QuorumCertificate highQc = null;
                    if (in.readBoolean()) {
                        int qcLen = in.readInt();
                        byte[] qcBytes = new byte[qcLen];
                        in.readFully(qcBytes);
                        highQc = QuorumCertificate.fromBytes(qcBytes);
                    }
                    return new Message(block, highQc, null, null);
                }
                case TYPE_VOTE: {
                    int voteLen = in.readInt();
                    byte[] voteBytes = new byte[voteLen];
                    in.readFully(voteBytes);
                    Vote vote = Vote.fromBytes(voteBytes);
                    return new Message(null, null, vote, null);
                }
                case TYPE_PREPARE_QC:
                case TYPE_PRECOMMIT_QC:
                case TYPE_COMMIT_QC: {
                    int qcLen = in.readInt();
                    byte[] qcBytes = new byte[qcLen];
                    in.readFully(qcBytes);
                    QuorumCertificate qc = QuorumCertificate.fromBytes(qcBytes);
                    return new Message(null, null, null, qc);
                }
                default:
                    throw new IOException("Unknown message type: " + type);
            }
        }
    }

    /** Decoded consensus message: at most one of block/proposal, vote, or qc is non-null. */
    public static class Message {
        public final Block block;
        public final QuorumCertificate highQc;
        public final Vote vote;
        public final QuorumCertificate qc;

        Message(Block block, QuorumCertificate highQc, Vote vote, QuorumCertificate qc) {
            this.block = block;
            this.highQc = highQc;
            this.vote = vote;
            this.qc = qc;
        }
    }
}
