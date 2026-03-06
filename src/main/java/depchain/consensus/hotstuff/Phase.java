package depchain.consensus.hotstuff;

/**
 * Phase of the Basic HotStuff three-phase commit.
 */
public enum Phase {
    PREPARE,
    PRE_COMMIT,
    COMMIT
}
