package depchain.simulator;

import depchain.network.NetworkController;

/**
 * Configurable Byzantine behaviors for intrusive tests and demos.
 * Use with {@link NetworkController} to simulate faulty nodes.
 */
public enum ByzantineBehavior {

    /** Node sends nothing (all messages dropped) — simulates crash or silent Byzantine. */
    SILENT,

    // Future: CONFLICTING_VOTES, INVALID_PROPOSAL, etc.
    ;

    /** Applies this behavior for the given node to the controller. */
    public void apply(NetworkController controller, int nodeId) {
        switch (this) {
            case SILENT:
                controller.setDropAllFrom(nodeId);
                break;
            default:
                break;
        }
    }
}
