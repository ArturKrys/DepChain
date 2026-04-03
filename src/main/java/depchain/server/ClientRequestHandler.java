package depchain.server;

import depchain.blockchain.BlockchainService;
import depchain.blockchain.EvmBlockchainService;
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

    /** Stage 2 EVM service — set after construction via {@link #setEvmService}. */
    private volatile EvmBlockchainService evmService;

    /** Stage 1: pending append requests keyed by requestId. */
    private final Map<Long, InetSocketAddress> pendingByRequestId = new ConcurrentHashMap<>();
    /** Stage 2: pending SUBMIT_TX requests keyed by txId. */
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
    }

    public void stop() {
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
    }

    /** Sets the Stage 2 EVM service, enabling SUBMIT_TX and QUERY_BALANCE handling. */
    public void setEvmService(EvmBlockchainService evmService) {
        this.evmService = evmService;
    }

    /**
     * Called by EvmBlockchainService after consensus decides a block and a receipt is ready.
     * Sends COMMITTED or REJECTED back to the waiting client.
     */
    public void onReceipt(TransactionReceipt receipt) {
        InetSocketAddress clientAddr = pendingByTxId.remove(receipt.getTxId());
        if (clientAddr == null || socket == null || socket.isClosed()) return;
        String msg = receipt.isCommitted()
                ? TransactionCodec.buildCommittedMessage(receipt)
                : TransactionCodec.buildRejectedMessage(receipt);
        sendTo(msg, clientAddr);
        log.info("sent {} to {}:{} for txId={}",
                receipt.getStatus(), clientAddr.getAddress().getHostAddress(),
                clientAddr.getPort(), receipt.getTxId());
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
                InetSocketAddress clientAddr = new InetSocketAddress(packet.getAddress(), packet.getPort());
                String from = packet.getAddress().getHostAddress() + ":" + packet.getPort();
                String[] parts = msg.split("\n", 4);
                if (parts.length == 0) continue;

                String cmd = parts[0].trim();

                if (CMD_APPEND.equals(cmd) && parts.length >= 3) {
                    // Stage 1 backward-compatible path
                    handleAppend(parts, clientAddr, from, msg);
                } else if (TransactionCodec.CMD_SUBMIT_TX.equals(cmd) && evmService != null) {
                    // Stage 2: submit a signed transaction
                    handleSubmitTx(parts, clientAddr, from);
                } else if (TransactionCodec.CMD_QUERY_BALANCE.equals(cmd) && evmService != null) {
                    // Stage 2: read DepCoin balance
                    handleQueryBalance(parts, clientAddr);
                }
            } catch (Exception ignored) { }
        }
    }

    private void handleAppend(String[] parts, InetSocketAddress clientAddr, String from, String msg) {
        try {
            long requestId = Long.parseLong(parts[1]);
            String value = parts[2];
            log.info("received APPEND from {}, requestId={}, value={}", from, requestId, value);
            log.debug("received APPEND from {}: requestId={}, value={}, full message={}", from, requestId, value, msg);
            pendingByRequestId.put(requestId, clientAddr);
            blockchainService.append(PREFIX_REQ + requestId + ":" + value);
        } catch (Exception e) {
            log.warn("Malformed APPEND from {}: {}", from, e.getMessage());
        }
    }

    // SUBMIT_TX\n<txId>\n<json>
    private void handleSubmitTx(String[] parts, InetSocketAddress clientAddr, String from) {
        if (parts.length < 3) return;
        String txId = parts[1].trim();
        String json = parts[2].trim();
        try {
            Transaction tx = TransactionCodec.fromJson(json);
            pendingByTxId.put(txId, clientAddr);
            TransactionReceipt immediate = evmService.submitTransaction(tx);
            if (immediate != null) {
                // Pre-consensus rejection — reply right away
                pendingByTxId.remove(txId);
                sendTo(TransactionCodec.buildRejectedMessage(immediate), clientAddr);
                log.info("SUBMIT_TX rejected from {} txId={} reason={}", from, txId, immediate.getErrorCode());
            } else {
                log.info("SUBMIT_TX accepted from {} txId={}", from, txId);
            }
        } catch (Exception e) {
            log.warn("Malformed SUBMIT_TX from {}: {}", from, e.getMessage());
            pendingByTxId.remove(txId);
        }
    }

    // QUERY_BALANCE\n<address>
    private void handleQueryBalance(String[] parts, InetSocketAddress clientAddr) {
        if (parts.length < 2) return;
        String address = parts[1].trim();
        try {
            long balance = evmService.getDepCoinBalance(address);
            long height  = evmService.getBlockHeight();
            String hash  = evmService.getLastBlockHash();
            sendTo(TransactionCodec.buildBalanceReplyMessage(address, balance, height, hash), clientAddr);
            log.info("QUERY_BALANCE address={} balance={} height={}", address, balance, height);
        } catch (Exception e) {
            log.warn("QUERY_BALANCE failed for {}: {}", address, e.getMessage());
        }
    }

    private void sendTo(String msg, InetSocketAddress addr) {
        try {
            DatagramSocket s = socket;
            if (s == null || s.isClosed()) return;
            byte[] buf = msg.getBytes(StandardCharsets.UTF_8);
            s.send(new DatagramPacket(buf, buf.length, addr.getAddress(), addr.getPort()));
        } catch (Exception e) {
            log.warn("sendTo {}:{} failed: {}", addr.getAddress().getHostAddress(), addr.getPort(), e.getMessage());
        }
    }
}
