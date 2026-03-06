package depchain.consensus.hotstuff;

import java.util.Objects;

/**
 * Leader's proposal: a block and optionally the high QC from the previous view.
 */
public class Proposal {

    private final Block block;
    private final QuorumCertificate highQc; // optional; null for first view

    public Proposal(Block block, QuorumCertificate highQc) {
        this.block = Objects.requireNonNull(block);
        this.highQc = highQc;
    }

    public Block getBlock() {
        return block;
    }

    public QuorumCertificate getHighQc() {
        return highQc;
    }
}
