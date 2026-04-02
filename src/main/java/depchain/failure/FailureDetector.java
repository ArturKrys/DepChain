package depchain.failure;

import java.util.Set;

public interface FailureDetector {
    void start();

    void stop();

    boolean isSuspected(int nodeId);

    Set<Integer> getSuspected();

    void addListener(Listener listener);

    interface Listener {
        void onSuspectedChanged(Set<Integer> suspected);
    }
}
