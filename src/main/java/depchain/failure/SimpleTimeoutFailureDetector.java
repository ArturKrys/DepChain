package depchain.failure;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;
import depchain.network.AplMultiplexer;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Simple timeout-based failure detector (Step 4). L02: heartbeats + timeout → suspect.
 * project_details: "a simple timeout-based failure detector is sufficient" for crash faults.
 */
public class SimpleTimeoutFailureDetector implements FailureDetector, AplMultiplexer.HeartbeatReceiver {

    private final SystemConfig config;
    private final AplMultiplexer multiplexer;
    private final long heartbeatIntervalMs;
    private final long timeoutMs;

    private final Map<Integer, Long> lastReceivedTime = new ConcurrentHashMap<>();
    private final Set<Integer> suspected = ConcurrentHashMap.newKeySet();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "FD-heartbeat");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ScheduledFuture<?> heartbeatTask;
    private ScheduledFuture<?> checkTask;

    public SimpleTimeoutFailureDetector(SystemConfig config,
                                       AplMultiplexer multiplexer,
                                       long heartbeatIntervalMs,
                                       long timeoutMs) {
        this.config = Objects.requireNonNull(config);
        this.multiplexer = Objects.requireNonNull(multiplexer);
        this.heartbeatIntervalMs = heartbeatIntervalMs;
        this.timeoutMs = timeoutMs;
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) return;
        long now = System.currentTimeMillis();
        for (NodeInfo m : config.getMembers()) {
            if (m.getId() != config.getLocalId()) {
                lastReceivedTime.put(m.getId(), now); // assume alive initially
            }
        }
        heartbeatTask = scheduler.scheduleAtFixedRate(
                this::sendHeartbeats,
                heartbeatIntervalMs,
                heartbeatIntervalMs,
                TimeUnit.MILLISECONDS
        );
        checkTask = scheduler.scheduleAtFixedRate(
                this::checkTimeouts,
                500,
                500,
                TimeUnit.MILLISECONDS
        );
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) return;
        if (heartbeatTask != null) heartbeatTask.cancel(false);
        if (checkTask != null) checkTask.cancel(false);
    }

    @Override
    public void onHeartbeatFrom(int nodeId) {
        if (nodeId == config.getLocalId()) return;
        long now = System.currentTimeMillis();
        boolean wasSuspected = suspected.remove(nodeId);
        lastReceivedTime.put(nodeId, now);
        if (wasSuspected) {
            notifyListeners();
        }
    }

    @Override
    public boolean isSuspected(int nodeId) {
        return suspected.contains(nodeId);
    }

    @Override
    public Set<Integer> getSuspected() {
        return Set.copyOf(suspected);
    }

    @Override
    public void addListener(Listener listener) {
        listeners.add(Objects.requireNonNull(listener));
    }

    private void sendHeartbeats() {
        if (!running.get()) return;
        multiplexer.sendHeartbeatToAll();
    }

    private void checkTimeouts() {
        if (!running.get()) return;
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (NodeInfo m : config.getMembers()) {
            int id = m.getId();
            if (id == config.getLocalId()) continue;
            Long last = lastReceivedTime.get(id);
            if (last == null || (now - last) > timeoutMs) {
                if (suspected.add(id)) {
                    changed = true;
                }
            }
        }
        if (changed) {
            notifyListeners();
        }
    }

    private void notifyListeners() {
        Set<Integer> copy = getSuspected();
        for (Listener l : listeners) {
            try {
                l.onSuspectedChanged(copy);
            } catch (Exception ignored) { }
        }
    }
}
