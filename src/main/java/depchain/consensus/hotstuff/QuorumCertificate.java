package depchain.consensus.hotstuff;

import java.io.*;
import java.util.*;

/**
 * Quorum certificate: (view, phase, blockHash) plus voter ids and, for Step 5, their signatures.
 * With signatures, receivers verify 2f+1 valid signatures to tolerate Byzantine leaders.
 */
public class QuorumCertificate {

    private final int viewNumber;
    private final Phase phase;
    private final long blockHash;
    private final Set<Integer> voterIds;
    /** Step 5: voterId -> signature over (view, phase, blockHash, voterId); null if legacy. */
    private final Map<Integer, byte[]> signatures;

    public QuorumCertificate(int viewNumber, Phase phase, long blockHash, Set<Integer> voterIds) {
        this(viewNumber, phase, blockHash, voterIds, null);
    }

    public QuorumCertificate(int viewNumber, Phase phase, long blockHash,
                             Set<Integer> voterIds, Map<Integer, byte[]> signatures) {
        this.viewNumber = viewNumber;
        this.phase = Objects.requireNonNull(phase);
        this.blockHash = blockHash;
        this.voterIds = Set.copyOf(Objects.requireNonNull(voterIds));
        this.signatures = signatures == null ? null : Map.copyOf(signatures);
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

    public Map<Integer, byte[]> getSignatures() {
        return signatures == null ? Map.of() : signatures;
    }

    public byte[] toBytes() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(viewNumber);
            out.writeUTF(phase.name());
            out.writeLong(blockHash);
            out.writeInt(voterIds.size());
            List<Integer> ordered = new ArrayList<>(voterIds);
            Collections.sort(ordered);
            for (Integer id : ordered) {
                out.writeInt(id);
                if (signatures != null && signatures.containsKey(id)) {
                    byte[] sig = signatures.get(id);
                    out.writeInt(sig.length);
                    out.write(sig);
                } else {
                    out.writeInt(0);
                }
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
            Map<Integer, byte[]> sigs = new HashMap<>();
            for (int i = 0; i < n; i++) {
                int id = in.readInt();
                ids.add(id);
                int sigLen = in.readInt();
                if (sigLen > 0) {
                    byte[] sig = new byte[sigLen];
                    in.readFully(sig);
                    sigs.put(id, sig);
                }
            }
            return new QuorumCertificate(view, phase, blockHash, ids, sigs.isEmpty() ? null : sigs);
        }
    }
}
