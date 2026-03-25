package depchain.client;

import depchain.util.Log;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Basic ClientLibrary implementation. Sends APPEND over UDP to a node, waits for DECIDED.
 */
public class DepChainClientLibrary implements ClientLibrary, AutoCloseable {

    private static final Log log = Log.forClass(DepChainClientLibrary.class);

    private static final String CMD_APPEND = "APPEND";
    private static final String CMD_DECIDED = "DECIDED";
    private static final long TIMEOUT_MS = 30_000;
    private static final int MAX_RETRIES = 2;
    private static final long RETRY_INTERVAL_MS = 5_000;

    private final String nodeHost;
    private final int nodeClientPort;
    private final AtomicLong nextRequestId = new AtomicLong(0);
    private final Map<Long, CompletableFuture<Void>> pending = new ConcurrentHashMap<>();
    private volatile DatagramSocket socket;
    private volatile Thread receiverThread;
    private ScheduledExecutorService retryScheduler;

    public DepChainClientLibrary(String nodeHost, int nodeClientPort) {
        this.nodeHost = nodeHost;
        this.nodeClientPort = nodeClientPort;
    }

    public void start() throws IOException {
        socket = new DatagramSocket();
        ScheduledThreadPoolExecutor exec = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "ClientLibrary-scheduler");
            t.setDaemon(true);
            return t;
        });
        exec.setRemoveOnCancelPolicy(true);
        retryScheduler = exec;
        receiverThread = new Thread(this::receiveLoop, "ClientLibrary-receiver");
        receiverThread.setDaemon(true);
        receiverThread.start();
    }

    public void stop() {
        pending.forEach((id, f) -> f.completeExceptionally(new IllegalStateException("Client stopped")));
        pending.clear();
        if (retryScheduler != null) {
            retryScheduler.shutdownNow();
            retryScheduler = null;
        }
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
    }

    @Override
    public void close() {
        stop();
    }

    @Override
    public CompletableFuture<Void> append(String value) {
        long requestId = nextRequestId.incrementAndGet();
        CompletableFuture<Void> future = new CompletableFuture<>();
        pending.put(requestId, future);

        String msg = CMD_APPEND + "\n" + requestId + "\n" + (value != null ? value : "") + "\n";
        byte[] buf = msg.getBytes(StandardCharsets.UTF_8);
        InetSocketAddress target = new InetSocketAddress(nodeHost, nodeClientPort);

        try {
            sendAppend(requestId, value, buf, target);
            if (pending.containsKey(requestId) && retryScheduler != null) {
                for (int i = 1; i <= MAX_RETRIES; i++) {
                    final int attempt = i;
                    retryScheduler.schedule(() -> {
                        if (pending.containsKey(requestId) && socket != null && !socket.isClosed()) {
                            try {
                                log.info("retry {} sending APPEND to {}:{}, requestId={}", attempt, nodeHost, nodeClientPort, requestId);
                                sendAppend(requestId, value, buf, target);
                            } catch (Exception e) {
                                log.debug("retry send failed: {}", e.getMessage());
                            }
                        }
                    }, RETRY_INTERVAL_MS * i, TimeUnit.MILLISECONDS);
                }
            }
        } catch (Exception e) {
            pending.remove(requestId);
            future.completeExceptionally(e);
        }

        // Avoid CompletableFuture.orTimeout(): it spawns a global DelayScheduler thread
        // that can keep the JVM alive after client shutdown.
        final ScheduledExecutorService scheduler = retryScheduler;
        final ScheduledFuture<?> timeoutTask = (scheduler == null)
                ? null
                : scheduler.schedule(() -> {
                    CompletableFuture<Void> f = pending.remove(requestId);
                    if (f != null && !f.isDone()) {
                        f.completeExceptionally(new java.util.concurrent.TimeoutException("Timeout waiting for decision"));
                    }
                }, TIMEOUT_MS, TimeUnit.MILLISECONDS);

        future.whenComplete((ok, ex) -> {
            pending.remove(requestId);
            if (timeoutTask != null) {
                timeoutTask.cancel(false);
            }
        });
        return future;
    }

    private void sendAppend(long requestId, String value, byte[] buf, InetSocketAddress target) throws IOException {
        if (socket == null || socket.isClosed()) {
            throw new IllegalStateException("Client not started");
        }
        log.info("sending APPEND to {}:{}, requestId={}, value={}", nodeHost, nodeClientPort, requestId, value != null ? value : "");
        log.debug("send full message: to {}:{}, requestId={}, value={}, wire={}", nodeHost, nodeClientPort, requestId, value != null ? value : "", (CMD_APPEND + "\n" + requestId + "\n" + (value != null ? value : "") + "\n").trim());
        socket.send(new DatagramPacket(buf, buf.length, target.getAddress(), target.getPort()));
    }

    private void receiveLoop() {
        byte[] buf = new byte[65507];
        while (socket != null && !socket.isClosed()) {
            try {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                socket.receive(packet);
                String msg = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();
                String from = packet.getAddress().getHostAddress() + ":" + packet.getPort();
                log.debug("received from {}: full message={}", from, msg);
                String[] parts = msg.split("\n", 2);
                if (parts.length >= 2 && CMD_DECIDED.equals(parts[0])) {
                    long requestId = Long.parseLong(parts[1]);
                    log.info("received DECIDED from {}, requestId={}", from, requestId);
                    log.debug("received DECIDED from {}: requestId={}, message={}", from, requestId, msg);
                    CompletableFuture<Void> f = pending.remove(requestId);
                    if (f != null) {
                        f.complete(null);
                    }
                }
            } catch (Exception ignored) { }
        }
    }
}
