package depchain.failure;

import java.util.Set;

/**
 * Failure detector for crash faults (Step 4). L02: indication &lt;crash, p&gt;.
 * project_details: "a simple timeout-based failure detector is sufficient."
 */
public interface FailureDetector {

    void start();

    void stop();

    /** Returns true if this process currently suspects the given node (crashed). */
    boolean isSuspected(int nodeId);

    /** Current set of suspected process ids. */
    Set<Integer> getSuspected();

    /** Register a listener notified when the suspected set changes. */
    void addListener(Listener listener);

    interface Listener {
        void onSuspectedChanged(Set<Integer> suspected);
    }
}
