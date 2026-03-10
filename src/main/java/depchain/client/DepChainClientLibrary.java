package depchain.client;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Basic ClientLibrary implementation. Sends APPEND over UDP to a node, waits for DECIDED.
 */
public class DepChainClientLibrary implements ClientLibrary, AutoCloseable {

    private static final String CMD_APPEND = "APPEND";
    private static final String CMD_DECIDED = "DECIDED";
    private static final long TIMEOUT_MS = 30_000;

    private final String nodeHost;
    private final int nodeClientPort;
    private final AtomicLong nextRequestId = new AtomicLong(0);
    private final Map<Long, CompletableFuture<Void>> pending = new ConcurrentHashMap<>();
    private volatile DatagramSocket socket;
    private volatile Thread receiverThread;

    public DepChainClientLibrary(String nodeHost, int nodeClientPort) {
        this.nodeHost = nodeHost;
        this.nodeClientPort = nodeClientPort;
    }

    public void start() throws IOException {
        socket = new DatagramSocket();
        receiverThread = new Thread(this::receiveLoop, "ClientLibrary-receiver");
        receiverThread.setDaemon(true);
        receiverThread.start();
    }

    public void stop() {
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

        try {
            String msg = CMD_APPEND + "\n" + requestId + "\n" + (value != null ? value : "") + "\n";
            byte[] buf = msg.getBytes(StandardCharsets.UTF_8);
            InetSocketAddress target = new InetSocketAddress(nodeHost, nodeClientPort);
            if (socket != null && !socket.isClosed()) {
                socket.send(new DatagramPacket(buf, buf.length, target.getAddress(), target.getPort()));
            } else {
                future.completeExceptionally(new IllegalStateException("Client not started"));
            }
        } catch (Exception e) {
            pending.remove(requestId);
            future.completeExceptionally(e);
        }

        future.orTimeout(TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                .exceptionally(ex -> {
                    pending.remove(requestId);
                    return null;
                });
        return future;
    }

    private void receiveLoop() {
        byte[] buf = new byte[65507];
        while (socket != null && !socket.isClosed()) {
            try {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                socket.receive(packet);
                String msg = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();
                String[] parts = msg.split("\n", 2);
                if (parts.length >= 2 && CMD_DECIDED.equals(parts[0])) {
                    long requestId = Long.parseLong(parts[1]);
                    CompletableFuture<Void> f = pending.remove(requestId);
                    if (f != null) {
                        f.complete(null);
                    }
                }
            } catch (Exception ignored) { }
        }
    }
}
