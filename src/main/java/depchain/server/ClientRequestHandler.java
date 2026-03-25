package depchain.server;

import depchain.blockchain.BlockchainService;
import depchain.util.Log;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Receives client APPEND requests over UDP, triggers propose, and sends DECIDED back.
 * Listens on a dedicated port (e.g. memberPort + CLIENT_PORT_OFFSET).
 */
public class ClientRequestHandler {

    private static final Log log = Log.forClass(ClientRequestHandler.class);

    public static final int CLIENT_PORT_OFFSET = 10_000;

    private static final String CMD_APPEND = "APPEND";
    private static final String CMD_DECIDED = "DECIDED";
    private static final String PREFIX_REQ = "REQ:";

    private final int port;
    private final BlockchainService blockchainService;
    private final Map<Long, InetSocketAddress> pendingByRequestId = new ConcurrentHashMap<>();
    private volatile DatagramSocket socket;
    private volatile Thread receiverThread;

    public ClientRequestHandler(int port, BlockchainService blockchainService) {
        this.port = port;
        this.blockchainService = blockchainService;
    }

    public void start() throws IOException {
        socket = new DatagramSocket(port);
        receiverThread = new Thread(this::receiveLoop, "ClientRequestHandler");
        receiverThread.setDaemon(true);
        receiverThread.start();
    }

    public void stop() {
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
    }

    /**
     * Called when consensus decides a value. If it's a client request (REQ:id:val), send DECIDED to client.
     */
    public void onDecide(String decidedValue) {
        if (decidedValue == null || !decidedValue.startsWith(PREFIX_REQ)) return;
        int first = PREFIX_REQ.length();
        int second = decidedValue.indexOf(':', first);
        if (second <= first) return;
        try {
            long requestId = Long.parseLong(decidedValue.substring(first, second));
            InetSocketAddress clientAddr = pendingByRequestId.remove(requestId);
            if (clientAddr != null && socket != null && !socket.isClosed()) {
                String to = clientAddr.getAddress().getHostAddress() + ":" + clientAddr.getPort();
                log.info("sending DECIDED to {}, requestId={}", to, requestId);
                String replyMsg = CMD_DECIDED + "\n" + requestId + "\n";
                log.debug("sending DECIDED to {}: requestId={}, full reply={}", to, requestId, replyMsg.trim());
                byte[] reply = replyMsg.getBytes(StandardCharsets.UTF_8);
                socket.send(new DatagramPacket(reply, reply.length, clientAddr.getAddress(), clientAddr.getPort()));
            }
        } catch (Exception ignored) { }
    }

    private void receiveLoop() {
        byte[] buf = new byte[65507];
        while (socket != null && !socket.isClosed()) {
            try {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                socket.receive(packet);
                String msg = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();
                String from = packet.getAddress().getHostAddress() + ":" + packet.getPort();
                String[] parts = msg.split("\n", 3);
                if (parts.length >= 3 && CMD_APPEND.equals(parts[0])) {
                    long requestId = Long.parseLong(parts[1]);
                    String value = parts[2];
                    log.info("received APPEND from {}, requestId={}, value={}", from, requestId, value);
                    log.debug("received APPEND from {}: requestId={}, value={}, full message={}", from, requestId, value, msg);
                    InetSocketAddress clientAddr = new InetSocketAddress(packet.getAddress(), packet.getPort());
                    pendingByRequestId.put(requestId, clientAddr);
                    blockchainService.append(PREFIX_REQ + requestId + ":" + value);
                }
            } catch (Exception ignored) { }
        }
    }
}
