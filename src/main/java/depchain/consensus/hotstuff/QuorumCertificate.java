package depchain.consensus.hotstuff;

import java.io.*;
import java.util.*;

/**
 * Quorum certificate: (view, phase, blockHash) plus the set of voter ids.
 * Step 3: no aggregated signature; quorum is evidenced by 2f+1 voter ids.
 */
public class QuorumCertificate {

    private final int viewNumber;
    private final Phase phase;
    private final long blockHash;
    private final Set<Integer> voterIds;

    public QuorumCertificate(int viewNumber, Phase phase, long blockHash, Set<Integer> voterIds) {
        this.viewNumber = viewNumber;
        this.phase = Objects.requireNonNull(phase);
        this.blockHash = blockHash;
        this.voterIds = Set.copyOf(Objects.requireNonNull(voterIds));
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

    public Set<Integer> getVoterIds() {
        return voterIds;
    }

    public byte[] toBytes() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(viewNumber);
            out.writeUTF(phase.name());
            out.writeLong(blockHash);
            out.writeInt(voterIds.size());
            for (Integer id : voterIds) {
                out.writeInt(id);
            }
        }
        return baos.toByteArray();
    }

    public static QuorumCertificate fromBytes(byte[] data) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            int view = in.readInt();
            Phase phase = Phase.valueOf(in.readUTF());
            long blockHash = in.readLong();
            int n = in.readInt();
            Set<Integer> ids = new HashSet<>();
            for (int i = 0; i < n; i++) {
                ids.add(in.readInt());
            }
            return new QuorumCertificate(view, phase, blockHash, ids);
        }
    }
}
