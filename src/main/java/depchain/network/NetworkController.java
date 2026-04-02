package depchain.network;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import depchain.util.Log;

public class NetworkController {
    private static final long DROP = -1;
    private static final long NO_DELAY = 0;

    private final Log log = new Log(NetworkController.class, false);

    /** drop all messages from this node */
    private final Map<Integer, Boolean> dropAllFrom = new ConcurrentHashMap<>();
    /** drop all messages to this node */
    private final Map<Integer, Boolean> dropAllTo = new ConcurrentHashMap<>();
    /** drop rate 0.0..1.0 for from:to */
    private final Map<String, Double> dropRateByKey = new ConcurrentHashMap<>();
    /** delay in ms for from:to */
    private final Map<String, Long> delayMsByKey = new ConcurrentHashMap<>();

    private final AtomicInteger dropCounter = new AtomicInteger(0);

    /** all messages from this node are dropped */
    public void setDropAllFrom(int nodeId) {
        dropAllFrom.put(nodeId, true);
    }

    public void clearDropAllFrom(int nodeId) {
        dropAllFrom.remove(nodeId);
    }

    /** all messages to this node are dropped */
    public void setDropAllTo(int nodeId) {
        dropAllTo.put(nodeId, true);
    }

    public void clearDropAllTo(int nodeId) {
        dropAllTo.remove(nodeId);
    }

    /** set drop probability 0.0 (none) to 1.0 (all) for messages from srcId to destId */
    public void setDropRate(int srcId, int destId, double rate) {
        dropRateByKey.put(key(srcId, destId), Math.max(0, Math.min(1, rate)));
    }

    /** set delay in ms for messages from srcId to destId */
    public void setDelay(int srcId, int destId, long delayMs) {
        delayMsByKey.put(key(srcId, destId), Math.max(0, delayMs));
    }

    /** whether to send this message (false = drop) */
    public long shouldSend(int srcId, int destId) {
        if (Boolean.TRUE.equals(dropAllFrom.get(srcId)) || Boolean.TRUE.equals(dropAllTo.get(destId))) {
            log.debug("Dropping message directed to " + destId + " from " + srcId);
            dropCounter.incrementAndGet();
            return DROP;
        }

        String key = key(srcId, destId);
        Double rate = dropRateByKey.get(key);
        if (rate != null && rate > 0 && (rate >= 1.0 || Math.random() < rate)) {
            log.debug("Dropping message directed to " + destId + " from " + srcId);
            dropCounter.incrementAndGet();
            return DROP;
        }

        Long delay = delayMsByKey.get(key);
        if (delay != null) {
            return delay;
        } else {
            return NO_DELAY;
        }
    }

    /** whether to deliver this message (false = drop) */
    public long shouldDeliver(int srcId, int destId) {
        if (Boolean.TRUE.equals(dropAllFrom.get(srcId)) || Boolean.TRUE.equals(dropAllTo.get(destId))) {
            log.debug("Dropping message sent from " + srcId + " to " + destId);
            dropCounter.incrementAndGet();
            return DROP;
        }

        String key = key(srcId, destId);
        Double rate = dropRateByKey.get(key);
        log.debug("rate:" + rate);
        if (rate != null && rate > 0 && (rate >= 1.0 || Math.random() < rate)) {
            log.debug("Dropping message sent from " + srcId + " to " + destId);
            dropCounter.incrementAndGet();
            return DROP;
        }

        Long delay = delayMsByKey.get(key);
        if (delay != null) {
            return delay;
        } else {
            return NO_DELAY;
        }
    }

    /** delay to apply in ms (0 = no delay) */
    public long getDelayMs(int srcId, int destId) {
        Long d = delayMsByKey.get(key(srcId, destId));
        return d != null ? d : 0;
    }

    public void clear() {
        dropAllFrom.clear();
        dropAllTo.clear();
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
