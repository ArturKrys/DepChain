package depchain.simulator;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Controllable network simulator for intrusive tests.
 * Allows dropping or delaying messages by (senderId, receiverId).
 */
public class NetworkSimulator {

    /** Drop all messages from this node (e.g. simulate crash/silent Byzantine). */
    private final Map<Integer, Boolean> dropAllFrom = new ConcurrentHashMap<>();

    /** Drop rate 0.0..1.0 for (from, to). */
    private final Map<String, Double> dropRateByKey = new ConcurrentHashMap<>();

    /** Delay in ms for (from, to). */
    private final Map<String, Long> delayMsByKey = new ConcurrentHashMap<>();

    private final AtomicInteger dropCounter = new AtomicInteger(0);

    /** All messages from this node are dropped (simulate silent/crashed node). */
    public void setDropAllFrom(int nodeId) {
        dropAllFrom.put(nodeId, true);
    }

    public void clearDropAllFrom(int nodeId) {
        dropAllFrom.remove(nodeId);
    }

    /** Set drop probability 0.0 (none) to 1.0 (all) for messages from -> to. */
    public void setDropRate(int fromId, int toId, double rate) {
        dropRateByKey.put(key(fromId, toId), Math.max(0, Math.min(1, rate)));
    }

    /** Set delay in ms for messages from -> to. */
    public void setDelay(int fromId, int toId, long delayMs) {
        delayMsByKey.put(key(fromId, toId), Math.max(0, delayMs));
    }

    /** Whether to deliver this message (false = drop). */
    public boolean shouldDeliver(int fromId, int toId) {
        if (Boolean.TRUE.equals(dropAllFrom.get(fromId))) {
            dropCounter.incrementAndGet();
            return false;
        }
        Double rate = dropRateByKey.get(key(fromId, toId));
        if (rate != null && rate > 0 && (rate >= 1.0 || Math.random() < rate)) {
            dropCounter.incrementAndGet();
            return false;
        }
        return true;
    }

    /** Delay to apply in ms (0 = no delay). */
    public long getDelayMs(int fromId, int toId) {
        Long d = delayMsByKey.get(key(fromId, toId));
        return d != null ? d : 0;
    }

    public void clear() {
        dropAllFrom.clear();
        dropRateByKey.clear();
        delayMsByKey.clear();
        dropCounter.set(0);
    }

    public int getDroppedCount() {
        return dropCounter.get();
    }

    private static String key(int from, int to) {
        return from + ":" + to;
    }
}
