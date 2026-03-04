package depchain.failure;

/**
 * Placeholder for a timeout-based failure detector (Step 4).
 *
 * In stage 1 this can be as simple as monitoring heartbeat timeouts.
 */
public interface FailureDetector {
    void start();
    void stop();
}

