package depchain.failure;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;

import depchain.network.authenticated.AuthenticatedPerfectLinkMultiplexer;

import depchain.util.Log;

public class SimpleTimeoutFailureDetector implements FailureDetector, AuthenticatedPerfectLinkMultiplexer.HeartbeatReceiver {
    private final Log log = new Log(SimpleTimeoutFailureDetector.class, false);

    private final SystemConfig config;
    private final AuthenticatedPerfectLinkMultiplexer multiplexer;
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

    public SimpleTimeoutFailureDetector(SystemConfig config, AuthenticatedPerfectLinkMultiplexer multiplexer, long heartbeatIntervalMs, long timeoutMs) {
        this.config = Objects.requireNonNull(config);
        this.multiplexer = Objects.requireNonNull(multiplexer);
        this.heartbeatIntervalMs = heartbeatIntervalMs;
        this.timeoutMs = timeoutMs;
    }

    public void start() {
        if (!running.compareAndSet(false, true)) return;
        long now = System.currentTimeMillis();
        for (NodeInfo m : config.getMembers()) {
            if (m.getId() != config.getId()) {
                lastReceivedTime.put(m.getId(), now); // assume alive initially
            }
        }
        heartbeatTask = scheduler.scheduleAtFixedRate(() ->
            {
                try {
                    this.sendHeartbeats();
                } catch (Exception e) {
                    
                }
            }, heartbeatIntervalMs, heartbeatIntervalMs, TimeUnit.MILLISECONDS);
        checkTask = scheduler.scheduleAtFixedRate(this::checkTimeouts, 5000, 5000, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) return;
        if (heartbeatTask != null) heartbeatTask.cancel(false);
        if (checkTask != null) checkTask.cancel(false);
    }

    public void onHeartbeatFrom(int nodeId) {
        if (nodeId == config.getId()) return;
        long now = System.currentTimeMillis();
        boolean wasSuspected = suspected.remove(nodeId);
        lastReceivedTime.put(nodeId, now);
        if (wasSuspected) {
            notifyListeners();
        }
    }

    public boolean isSuspected(int nodeId) {
        return suspected.contains(nodeId);
    }

    public Set<Integer> getSuspected() {
        return Set.copyOf(suspected);
    }

    public void addListener(Listener listener) {
        listeners.add(Objects.requireNonNull(listener));
    }

    private void sendHeartbeats() throws Exception {
        if (!running.get()) return;
        multiplexer.sendHeartbeatToAll();
    }

    private void checkTimeouts() {
        if (!running.get()) return;
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (NodeInfo m : config.getMembers()) {
            int id = m.getId();
            if (id == config.getId()) continue;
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
