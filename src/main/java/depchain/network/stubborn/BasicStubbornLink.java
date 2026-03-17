package depchain.network.stubborn;

import depchain.config.NodeInfo;
import depchain.network.fairloss.FairLossLink;
import depchain.util.Log;

import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Basic stubborn link on top of Fair Loss (Stubborn Links using FLL).
 * SL1 Stubborn delivery, SL2 No creation; resends to improve delivery.
 */
public class BasicStubbornLink implements StubbornLink, FairLossLink.Listener {

    private static final Log log = Log.forClass(BasicStubbornLink.class);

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
        //log.debug("sending to node {}", destination.getId());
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
        //log.debug("received from node {}", source.getId());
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

