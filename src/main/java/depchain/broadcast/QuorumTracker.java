package depchain.broadcast;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Tracks votes and checks if a quorum has been reached for a given key
 * (e.g., block hash + round).
 *
 * Concrete quorum size and vote structure are left to the consensus layer.
 */
public class QuorumTracker<K, V> {

    private final Map<K, Set<V>> votesByKey = new HashMap<>();

    public synchronized void addVote(K key, V vote) {
        votesByKey.computeIfAbsent(key, k -> new HashSet<>()).add(vote);
    }

    public synchronized boolean hasAtLeast(K key, int quorumSize) {
        return votesByKey.getOrDefault(key, Set.of()).size() >= quorumSize;
    }

    public synchronized Set<V> getVotes(K key) {
        return Set.copyOf(votesByKey.getOrDefault(key, Set.of()));
    }
}

