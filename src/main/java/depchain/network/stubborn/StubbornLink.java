package depchain.network.stubborn;

import java.io.IOException;

import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.net.SocketException;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import depchain.network.Listener;
import depchain.network.fairloss.FairLossLink;

import depchain.util.Log;

/*
 * SL1: stubborn delivery
 * SL2: no creation
 */
public class StubbornLink implements Listener {
    private static final int POOL_SIZE = 4;
    private long RESEND_INTERVAL = 500;

    private final Log log = new Log(StubbornLink.class, false);

    private final int nodeId;
    private final InetSocketAddress nodeAddress;
    private final FairLossLink fairLossLink;
    private final Listener listener;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(POOL_SIZE);

    public StubbornLink(int nodeId, InetSocketAddress nodeAddress, Listener listener) throws SocketException {
        this.nodeId = nodeId;
        this.nodeAddress = nodeAddress;
        this.listener = listener;
        this.fairLossLink = new FairLossLink(nodeId, nodeAddress, this);
    }

    public FairLossLink getFairLossLink() {
        return this.fairLossLink;
    }

    public void setResendInterval(long interval) {
        this.RESEND_INTERVAL = interval;
    }

    public ScheduledFuture<?> send(byte[] msg, InetSocketAddress destAddress) {
        log.debug(nodeId, "Sending a message to " + destAddress.getHostName() + ":" + destAddress.getPort());
        Runnable send = () -> {
            try {
                this.fairLossLink.send(msg, destAddress);
            } catch (Exception e) {
                log.error(e.getMessage());
            }
        };
        return this.scheduler.scheduleAtFixedRate(send, 0, RESEND_INTERVAL, TimeUnit.MILLISECONDS);
    }

    public void sendAck(byte[] ack, InetSocketAddress destAddress) throws IOException {
        log.debug(nodeId, "Sending an ACK to " + destAddress.getHostName() + ":" + destAddress.getPort());
        this.fairLossLink.send(ack, destAddress);
    }

    public void deliver(DatagramPacket packet) {
        log.debug(nodeId, "Received a message from " + packet.getAddress().getHostName() + ":" + packet.getPort());
        if (this.listener != null) {
            this.listener.deliver(packet);
        }
    }

    public void shutdown() {
        log.debug(nodeId, "Shutting down the stubborn link with address " + this.nodeAddress.getHostName() + ":" + this.nodeAddress.getPort());
        this.scheduler.shutdown();
        this.fairLossLink.shutdown();
    }
}
