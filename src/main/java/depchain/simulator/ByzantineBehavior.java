package depchain.simulator;

/**
 * Configurable Byzantine behaviors for intrusive tests.
 * Use with NetworkSimulator to simulate faulty nodes.
 */
public enum ByzantineBehavior {

    /** Node sends nothing (all messages dropped) — simulates crash or silent Byzantine. */
    SILENT,

    // Future: CONFLICTING_VOTES, INVALID_PROPOSAL, etc.
    ;

    /** Applies this behavior for the given node to the simulator. */
    public void apply(NetworkSimulator simulator, int nodeId) {
        switch (this) {
            case SILENT:
                simulator.setDropAllFrom(nodeId);
                break;
            default:
                break;
        }
    }
}
