package depchain.network.stubborn;

import depchain.config.NodeInfo;
import depchain.network.fairloss.FairLossLink;

import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Basic stubborn link implementation that resends messages a fixed number
 * of times with a fixed delay.
 *
 * This is intentionally simple; more advanced logic (e.g., stopping on ACKs)
 * can be added later.
 */
public class BasicStubbornLink implements StubbornLink, FairLossLink.Listener {

    private final FairLossLink fairLossLink;
    private volatile Listener listener;
    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "StubbornLink-resender");
                t.setDaemon(true);
                return t;
            });

    private final int resendCount;
    private final long resendIntervalMillis;

    public BasicStubbornLink(FairLossLink fairLossLink,
                             Listener listener,
                             int resendCount,
                             long resendIntervalMillis) {
        this.fairLossLink = Objects.requireNonNull(fairLossLink);
        this.listener = Objects.requireNonNull(listener);
        this.resendCount = resendCount;
        this.resendIntervalMillis = resendIntervalMillis;
    }

    @Override
    public void send(NodeInfo destination, byte[] payload) {
        // Initial send.
        fairLossLink.send(destination, payload);

        // Schedule additional resends.
        for (int i = 1; i < resendCount; i++) {
            int attempt = i;
            scheduler.schedule(() -> fairLossLink.send(destination, payload),
                    attempt * resendIntervalMillis,
                    TimeUnit.MILLISECONDS);
        }
    }

    @Override
    public void onReceive(NodeInfo source, byte[] payload) {
        Listener l = listener;
        if (l != null) {
            l.onReceive(source, payload);
        }
    }

    /**
     * Allows rewiring the upper-layer listener without reconstructing this link.
     */
    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }
}

