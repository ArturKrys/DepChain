package depchain.consensus.hotstuff;

/**
 * High-level placeholder for a Basic HotStuff node (Algorithm 2, no chaining).
 *
 * Responsibilities:
 * - Expose Init / Propose / Decide primitives to upper layers.
 * - Interact with the network layer to exchange consensus messages.
 *
 * The concrete state machine and message handlers are intentionally omitted here.
 */
public class HotStuffNode {

    public void init() {
        // TODO: initialize local HotStuff state
    }

    public void propose(Object value) {
        // TODO: implement Propose primitive for Basic HotStuff
    }

    /**
     * Upcall target: should be invoked when a value is DECIDED.
     * Upper layer (blockchain service) should register a handler for this.
     */
    protected void onDecide(Object decidedValue) {
        // TODO: integrate with blockchain service
    }
}

