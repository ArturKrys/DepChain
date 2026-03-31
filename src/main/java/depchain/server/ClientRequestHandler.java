package depchain.server;

import depchain.blockchain.BlockchainService;
import depchain.tx.Transaction;
import depchain.tx.TransactionCodec;
import depchain.tx.TransactionReceipt;
import depchain.util.Log;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Receives client requests over UDP and replies with the execution result.
 *
 * <h2>Stage 2 protocol (SUBMIT_TX)</h2>
 * Client → Server:
 * <pre>SUBMIT_TX\n&lt;txId&gt;\n&lt;tx-json&gt;\n</pre>
 * Server → Client (immediate rejection):
 * <pre>REJECTED\n&lt;txId&gt;\n&lt;receipt-json&gt;\n</pre>
 * Server → Client (after consensus + EVM execution):
 * <pre>COMMITTED\n&lt;txId&gt;\n&lt;receipt-json&gt;\n</pre>
 * <pre>REJECTED\n&lt;txId&gt;\n&lt;receipt-json&gt;\n</pre>
 *
 * <h2>Stage 1 protocol (APPEND) — backward compat</h2>
 * Client → Server:
 * <pre>APPEND\n&lt;requestId&gt;\n&lt;value&gt;\n</pre>
 * Server → Client:
 * <pre>DECIDED\n&lt;requestId&gt;\n</pre>
 */
public class ClientRequestHandler {

    private static final Log log = Log.forClass(ClientRequestHandler.class);

    public static final int CLIENT_PORT_OFFSET = 10_000;

    // Stage 1 commands (kept for backward compat)
    private static final String CMD_APPEND  = "APPEND";
    private static final String CMD_DECIDED = "DECIDED";
    private static final String PREFIX_REQ  = "REQ:";

    private final int port;
    private final BlockchainService blockchainService;

    /** Stage 1: pending requests by requestId. */
    private final Map<Long, InetSocketAddress> pendingByRequestId = new ConcurrentHashMap<>();

    /** Stage 2: pending transactions by txId — waiting for receipt from EVM. */
    private final Map<String, InetSocketAddress> pendingByTxId = new ConcurrentHashMap<>();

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
        log.info("ClientRequestHandler started on port {}", port);
    }

    public void stop() {
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
    }

    // -------------------------------------------------------------------------
    // Stage 2: receipt callback (called by EvmBlockchainService after onDecide)
    // -------------------------------------------------------------------------

    /**
     * Called by the blockchain service with the result of an executed transaction.
     * Looks up the pending client address and sends the appropriate reply.
     */
    public void onReceiptDecided(TransactionReceipt receipt) {
        if (receipt == null) return;
        InetSocketAddress clientAddr = pendingByTxId.remove(receipt.getTxId());
        if (clientAddr == null) return; // no pending client (decided on another node, or duplicate)

        String reply = receipt.isCommitted()
                ? TransactionCodec.buildCommittedMessage(receipt)
                : TransactionCodec.buildRejectedMessage(receipt);

        sendRaw(reply, clientAddr);
        log.info("sent {} to client for txId={}", receipt.getStatus(), receipt.getTxId());
    }

    // -------------------------------------------------------------------------
    // Stage 1: consensus decide callback (called by NodeServer after HotStuff decide)
    // -------------------------------------------------------------------------

    /**
     * Stage 1: called when consensus decides a value.
     * If it's a client request ({@code REQ:id:val}), sends DECIDED to the client.
     */
    public void onDecide(String decidedValue) {
        if (decidedValue == null || !decidedValue.startsWith(PREFIX_REQ)) return;
        int first  = PREFIX_REQ.length();
        int second = decidedValue.indexOf(':', first);
        if (second <= first) return;
        try {
            long requestId = Long.parseLong(decidedValue.substring(first, second));
            InetSocketAddress clientAddr = pendingByRequestId.remove(requestId);
            if (clientAddr != null) {
                String reply = CMD_DECIDED + "\n" + requestId + "\n";
                sendRaw(reply, clientAddr);
                log.info("sent DECIDED to client requestId={}", requestId);
            }
        } catch (Exception ignored) { }
    }

    // -------------------------------------------------------------------------
    // Receive loop
    // -------------------------------------------------------------------------

    private void receiveLoop() {
        byte[] buf = new byte[65507];
        while (socket != null && !socket.isClosed()) {
            try {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                socket.receive(packet);
                String msg  = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();
                InetSocketAddress clientAddr = new InetSocketAddress(packet.getAddress(), packet.getPort());
                handleMessage(msg, clientAddr);
            } catch (Exception ignored) { }
        }
    }

    private void handleMessage(String msg, InetSocketAddress clientAddr) {
        String[] parts = msg.split("\n", 3);
        if (parts.length < 2) return;
        String cmd = parts[0].trim();

        switch (cmd) {
            case TransactionCodec.CMD_SUBMIT_TX     -> handleSubmitTx(parts, msg, clientAddr);
            case TransactionCodec.CMD_QUERY_BALANCE -> handleQueryBalance(parts, clientAddr);
            case CMD_APPEND                         -> handleAppend(parts, clientAddr);
            default -> log.debug("Unknown command from client: {}", cmd);
        }
    }

    // -------------------------------------------------------------------------
    // Stage 2: SUBMIT_TX handler
    // -------------------------------------------------------------------------

    private void handleSubmitTx(String[] parts, String rawMsg, InetSocketAddress clientAddr) {
        if (parts.length < 3) {
            log.warn("Malformed SUBMIT_TX from {}: missing tx-json", clientAddr);
            return;
        }
        String txId  = parts[1].trim();
        String txJson = parts[2].trim();

        log.info("received SUBMIT_TX from {} txId={}", clientAddr, txId);

        Transaction tx;
        try {
            tx = TransactionCodec.fromJson(txJson);
        } catch (Exception e) {
            log.warn("Failed to deserialise transaction from {}: {}", clientAddr, e.getMessage());
            return;
        }

        // Submit to blockchain service (validates + queues + proposes)
        TransactionReceipt immediateResult;
        try {
            immediateResult = blockchainService.submitTransaction(tx);
        } catch (UnsupportedOperationException e) {
            // Stage 1 service — SUBMIT_TX not supported
            log.warn("SUBMIT_TX not supported by current blockchain service");
            return;
        }

        if (immediateResult != null) {
            // Rejected immediately (validation failure, duplicate, etc.)
            String reply = TransactionCodec.buildRejectedMessage(immediateResult);
            sendRaw(reply, clientAddr);
            log.info("immediate REJECTED for txId={}: {}", txId, immediateResult.getErrorCode());
        } else {
            // Accepted — register as pending; reply arrives via onReceiptDecided
            pendingByTxId.put(txId, clientAddr);
        }
    }

    // -------------------------------------------------------------------------
    // Stage 2: QUERY_BALANCE handler
    // -------------------------------------------------------------------------

    private void handleQueryBalance(String[] parts, InetSocketAddress clientAddr) {
        if (parts.length < 2) {
            log.warn("Malformed QUERY_BALANCE from {}: missing address", clientAddr);
            return;
        }
        String address = parts[1].trim();
        long balance     = blockchainService.getDepCoinBalance(address);
        long height      = blockchainService.getBlockHeight();
        String blockHash = blockchainService.getLastBlockHash();

        String reply = TransactionCodec.buildBalanceReplyMessage(address, balance, height, blockHash);
        sendRaw(reply, clientAddr);
        log.info("BALANCE_REPLY to {} for address={} balance={} height={}", clientAddr, address, balance, height);
    }

    // -------------------------------------------------------------------------
    // Stage 1: APPEND handler (backward compat)
    // -------------------------------------------------------------------------

    private void handleAppend(String[] parts, InetSocketAddress clientAddr) {
        if (parts.length < 3) return;
        try {
            long requestId = Long.parseLong(parts[1].trim());
            String value   = parts[2].trim();
            log.info("received APPEND from {}: requestId={}", clientAddr, requestId);
            pendingByRequestId.put(requestId, clientAddr);
            blockchainService.append(PREFIX_REQ + requestId + ":" + value);
        } catch (Exception e) {
            log.warn("Malformed APPEND from {}: {}", clientAddr, e.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // UDP send helper
    // -------------------------------------------------------------------------

    private void sendRaw(String message, InetSocketAddress target) {
        try {
            DatagramSocket s = socket;
            if (s == null || s.isClosed()) return;
            byte[] data = message.getBytes(StandardCharsets.UTF_8);
            s.send(new DatagramPacket(data, data.length, target.getAddress(), target.getPort()));
        } catch (Exception e) {
            log.warn("Failed to send to {}: {}", target, e.getMessage());
        }
    }
}
