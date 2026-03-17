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
    public static final byte TYPE_NEW_VIEW = 6;

    private ConsensusWire() {}

    public static byte[] encodeProposal(Block block, QuorumCertificate highQc, byte[] leaderSignature) throws IOException {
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
            out.writeInt(leaderSignature != null ? leaderSignature.length : 0);
            if (leaderSignature != null && leaderSignature.length > 0) {
                out.write(leaderSignature);
            }
        }
        return baos.toByteArray();
    }

    public static byte[] encodeVote(Vote vote, byte[] signature) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeByte(TYPE_VOTE);
            byte[] voteBytes = vote.toBytes();
            out.writeInt(voteBytes.length);
            out.write(voteBytes);
            out.writeInt(signature != null ? signature.length : 0);
            if (signature != null && signature.length > 0) {
                out.write(signature);
            }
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

    public static byte[] encodeNewView(QuorumCertificate highestPrepareQc) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeByte(TYPE_NEW_VIEW);
            boolean hasQc = highestPrepareQc != null;
            out.writeBoolean(hasQc);
            if (hasQc) {
                byte[] qcBytes = highestPrepareQc.toBytes();
                out.writeInt(qcBytes.length);
                out.write(qcBytes);
            }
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
                    int sigLen = in.readInt();
                    byte[] proposalSignature = sigLen > 0 ? readBytes(in, sigLen) : null;
                    return new Message(type, block, highQc, null, null, proposalSignature, null);
                }
                case TYPE_VOTE: {
                    int voteLen = in.readInt();
                    byte[] voteBytes = new byte[voteLen];
                    in.readFully(voteBytes);
                    Vote vote = Vote.fromBytes(voteBytes);
                    int sigLen = in.readInt();
                    byte[] voteSignature = sigLen > 0 ? readBytes(in, sigLen) : null;
                    return new Message(type, null, null, vote, null, null, voteSignature);
                }
                case TYPE_PREPARE_QC:
                case TYPE_PRECOMMIT_QC:
                case TYPE_COMMIT_QC: {
                    int qcLen = in.readInt();
                    byte[] qcBytes = new byte[qcLen];
                    in.readFully(qcBytes);
                    QuorumCertificate qc = QuorumCertificate.fromBytes(qcBytes);
                    return new Message(type, null, null, null, qc, null, null);
                }
                case TYPE_NEW_VIEW: {
                    boolean hasQc = in.readBoolean();
                    QuorumCertificate qc = null;
                    if (hasQc) {
                        int qcLen = in.readInt();
                        byte[] qcBytes = new byte[qcLen];
                        in.readFully(qcBytes);
                        qc = QuorumCertificate.fromBytes(qcBytes);
                    }
                    return new Message(type, null, null, null, qc, null, null);
                }
                default:
                    throw new IOException("Unknown message type: " + type);
            }
        }
    }

    private static byte[] readBytes(DataInputStream in, int len) throws IOException {
        byte[] b = new byte[len];
        in.readFully(b);
        return b;
    }

    /** Decoded consensus message: at most one of block/proposal, vote, or qc is non-null. */
    public static class Message {
        public final byte type;
        public final Block block;
        public final QuorumCertificate highQc;
        public final Vote vote;
        public final QuorumCertificate qc;
        public final byte[] proposalSignature;
        public final byte[] voteSignature;

        Message(byte type,
                Block block,
                QuorumCertificate highQc,
                Vote vote,
                QuorumCertificate qc,
                byte[] proposalSignature, byte[] voteSignature) {
            this.type = type;
            this.block = block;
            this.highQc = highQc;
            this.vote = vote;
            this.qc = qc;
            this.proposalSignature = proposalSignature;
            this.voteSignature = voteSignature;
        }
    }
}