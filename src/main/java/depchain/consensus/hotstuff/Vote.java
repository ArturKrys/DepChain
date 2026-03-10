package depchain.consensus.hotstuff;

import java.io.*;
import java.util.Objects;

/**
 * HotStuff vote: replica attests (view, phase, blockHash). May be used without crypto.
 */
public class Vote {

    private final int viewNumber;
    private final Phase phase;
    private final long blockHash;
    private final int voterId;

    public Vote(int viewNumber, Phase phase, long blockHash, int voterId) {
        this.viewNumber = viewNumber;
        this.phase = Objects.requireNonNull(phase);
        this.blockHash = blockHash;
        this.voterId = voterId;
    }

    public int getViewNumber() {
        return viewNumber;
    }

    public Phase getPhase() {
        return phase;
    }

    public long getBlockHash() {
        return blockHash;
    }

    public int getVoterId() {
        return voterId;
    }

    public byte[] toBytes() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(viewNumber);
            out.writeUTF(phase.name());
            out.writeLong(blockHash);
            out.writeInt(voterId);
        }
        return baos.toByteArray();
    }

    public static Vote fromBytes(byte[] data) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            int view = in.readInt();
            Phase phase = Phase.valueOf(in.readUTF());
            long blockHash = in.readLong();
            int voterId = in.readInt();
            return new Vote(view, phase, blockHash, voterId);
        }
    }
}
