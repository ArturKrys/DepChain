package depchain.network.fairloss;

import depchain.config.NodeInfo;
import depchain.simulator.NetworkSimulator;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Fair-loss link that consults a NetworkSimulator on send (drop/delay).
 * Used for intrusive tests (e.g. one node silent).
 */
public class SimulatedFairLossLink implements FairLossLink {

    private final BasicFairLossLink delegate;
    private final NetworkSimulator simulator;
    private final int localNodeId;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "sim-fairloss-scheduler");
        t.setDaemon(true);
        return t;
    });

    public SimulatedFairLossLink(BasicFairLossLink delegate, NetworkSimulator simulator, int localNodeId) {
        this.delegate = delegate;
        this.simulator = simulator;
        this.localNodeId = localNodeId;
    }

    @Override
    public void send(NodeInfo destination, byte[] payload) {
        if (!simulator.shouldDeliver(localNodeId, destination.getId())) {
            return;
        }
        long delayMs = simulator.getDelayMs(localNodeId, destination.getId());
        if (delayMs > 0) {
            scheduler.schedule(() -> delegate.send(destination, payload), delayMs, TimeUnit.MILLISECONDS);
        } else {
            delegate.send(destination, payload);
        }
    }

    /** Stops scheduler and the underlying link. */
    public void shutdown() {
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(2, TimeUnit.SECONDS)) {
                scheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            scheduler.shutdownNow();
        }
        delegate.shutdown();
    }
}
