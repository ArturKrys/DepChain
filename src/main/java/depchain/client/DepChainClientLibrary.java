package depchain.client;

import depchain.blockchain.AbiEncoder;
import depchain.crypto.CryptoProvider;
import depchain.crypto.JavaCryptoProvider;
import depchain.tx.Transaction;
import depchain.tx.TransactionCodec;
import depchain.tx.TransactionReceipt;
import depchain.tx.TransactionSigner;
import depchain.util.Log;
import org.apache.tuweni.bytes.Bytes;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Stage 2 DepChain client library.
 *
 * <p>Supports:
 * <ul>
 *   <li>{@link #submitTransaction(Transaction)} — submit a pre-built signed transaction.
 *   <li>{@link #transferDepCoin} — convenience: native DepCoin transfer.
 *   <li>{@link #callContract} — convenience: arbitrary ERC-20 / smart-contract call.
 *   <li>{@link #transferIstCoin} — convenience: IST Coin ERC-20 transfer.
 *   <li>{@link #approveIstCoin} — convenience: IST Coin ERC-20 approve.
 *   <li>{@link #queryBalance(String)} — query DepCoin balance with Byzantine quorum.
 *   <li>{@link #append(String)} — Stage 1 backward compatibility.
 * </ul>
 *
 * <h2>Byzantine quorum behavior</h2>
 * Requests are broadcast to all configured server endpoints. A client request
 * completes only after receiving at least {@code f+1} matching replies from
 * distinct servers.
 */
public class DepChainClientLibrary implements ClientLibrary, AutoCloseable {

    private static final Log log = Log.forClass(DepChainClientLibrary.class);

    // Stage 1 wire tokens (kept for backward compat)
    private static final String CMD_APPEND  = "APPEND";
    private static final String CMD_DECIDED = "DECIDED";

    private static final long TIMEOUT_MS       = 30_000;
    private static final int  MAX_RETRIES      = 2;
    private static final long RETRY_INTERVAL_MS = 5_000;

    // -------------------------------------------------------------------------
    // State
    // -------------------------------------------------------------------------

    private final List<InetSocketAddress> targets;
    private final int quorumReplies;

    /** Stage 1: pending append requests keyed by requestId. */
    private final Map<Long, CompletableFuture<Void>>               pendingAppend   = new ConcurrentHashMap<>();
    /** Stage 2: pending SUBMIT_TX requests keyed by txId. */
    private final Map<String, CompletableFuture<TransactionReceipt>> pendingTx     = new ConcurrentHashMap<>();
    /** Stage 2: pending QUERY_BALANCE requests keyed by address. */
    private final Map<String, CompletableFuture<BalanceResult>>    pendingBalance  = new ConcurrentHashMap<>();

    /** Tracks f+1 matching receipt replies for each txId. */
    private final Map<String, Map<String, ReplyVote<TransactionReceipt>>> receiptVotes = new ConcurrentHashMap<>();
    /** Tracks f+1 matching balance replies for each queried address. */
    private final Map<String, Map<String, ReplyVote<BalanceResult>>> balanceVotes = new ConcurrentHashMap<>();
    /** Tracks f+1 DECIDED replies for each append requestId. */
    private final Map<Long, Set<String>> appendVotes = new ConcurrentHashMap<>();

    private final AtomicLong nextRequestId = new AtomicLong(0);

    private volatile DatagramSocket socket;
    private volatile Thread receiverThread;
    private ScheduledExecutorService scheduler;

    private final CryptoProvider     crypto = new JavaCryptoProvider();
    private final TransactionSigner  signer = new TransactionSigner(crypto);

    // -------------------------------------------------------------------------
    // Construction / lifecycle
    // -------------------------------------------------------------------------

    public DepChainClientLibrary(String nodeHost, int nodeClientPort) {
        this(List.of(new InetSocketAddress(nodeHost, nodeClientPort)), 0);
    }

    public DepChainClientLibrary(List<InetSocketAddress> targets, int f) {
        if (targets == null || targets.isEmpty()) {
            throw new IllegalArgumentException("targets must not be empty");
        }
        this.targets = List.copyOf(targets);
        int desired = Math.max(1, f + 1);
        this.quorumReplies = Math.min(this.targets.size(), desired);
    }

    public void start() throws IOException {
        socket = new DatagramSocket();
        ScheduledThreadPoolExecutor exec = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "DepChainClient-scheduler");
            t.setDaemon(true);
            return t;
        });
        exec.setRemoveOnCancelPolicy(true);
        scheduler = exec;
        receiverThread = new Thread(this::receiveLoop, "DepChainClient-receiver");
        receiverThread.setDaemon(true);
        receiverThread.start();
        log.info("DepChainClientLibrary started, targets={} quorum={}", targets.size(), quorumReplies);
    }

    public void stop() {
        pendingAppend.forEach((id, f)  -> f.completeExceptionally(new IllegalStateException("Client stopped")));
        pendingTx.forEach((id, f)      -> f.completeExceptionally(new IllegalStateException("Client stopped")));
        pendingBalance.forEach((a, f)  -> f.completeExceptionally(new IllegalStateException("Client stopped")));
        pendingAppend.clear();
        pendingTx.clear();
        pendingBalance.clear();
        appendVotes.clear();
        receiptVotes.clear();
        balanceVotes.clear();
        if (scheduler != null) { scheduler.shutdownNow(); scheduler = null; }
        if (socket != null && !socket.isClosed()) socket.close();
    }

    @Override
    public void close() { stop(); }

    // -------------------------------------------------------------------------
    // Stage 2: transaction submission
    // -------------------------------------------------------------------------

    /**
     * Submits a pre-built and signed {@link Transaction}.
     *
     * @return future that completes with the {@link TransactionReceipt} once consensus
     *         and EVM execution finish, or completes exceptionally on timeout.
     */
    public CompletableFuture<TransactionReceipt> submitTransaction(Transaction tx) {
        CompletableFuture<TransactionReceipt> future = new CompletableFuture<>();
        String txId = tx.getTxId();
        pendingTx.put(txId, future);
        future.whenComplete((ok, ex) -> receiptVotes.remove(txId));

        String msg = TransactionCodec.buildSubmitMessage(tx);
        byte[] buf = msg.getBytes(StandardCharsets.UTF_8);

        sendRawToAll(buf);
        scheduleRetries(buf, txId, pendingTx, MAX_RETRIES);
        scheduleTimeout(future, txId, pendingTx);
        return future;
    }

    // -------------------------------------------------------------------------
    // Stage 2: convenience transaction builders
    // -------------------------------------------------------------------------

    /**
     * Builds, signs, and submits a native DepCoin transfer.
     *
     * @param from       sender address (40 hex chars)
     * @param to         recipient address (40 hex chars)
     * @param amount     DepCoin base units to transfer
     * @param nonce      current account nonce
     * @param gasPrice   price per gas unit (>= 1)
     * @param gasLimit   max gas (>= 1)
     * @param privateKey sender's RSA private key
     */
    public CompletableFuture<TransactionReceipt> transferDepCoin(
            String from, String to, long amount,
            long nonce, long gasPrice, long gasLimit, PrivateKey privateKey) {
        Transaction tx = signer.signTransfer(from, to, amount, nonce, gasPrice, gasLimit, privateKey);
        log.info("transferDepCoin: from={} to={} amount={} nonce={}", from, to, amount, nonce);
        return submitTransaction(tx);
    }

    /**
     * Builds, signs, and submits a generic smart-contract call (e.g. IST Coin functions).
     *
     * @param from           caller address
     * @param contractAddress target contract address
     * @param calldata        ABI-encoded calldata (selector + arguments)
     * @param nonce           current nonce
     * @param gasPrice        price per gas unit
     * @param gasLimit        max gas
     * @param privateKey      caller's private key
     */
    public CompletableFuture<TransactionReceipt> callContract(
            String from, String contractAddress, byte[] calldata,
            long nonce, long gasPrice, long gasLimit, PrivateKey privateKey) {
        Transaction tx = signer.signContractCall(from, contractAddress, calldata,
                nonce, gasPrice, gasLimit, privateKey);
        log.info("callContract: from={} contract={} nonce={}", from, contractAddress, nonce);
        return submitTransaction(tx);
    }

    /**
     * Builds, signs, and submits an IST Coin {@code transfer(address,uint256)} call.
     *
     * @param istCoinAddress address of the deployed IST Coin contract
     * @param from           sender address
     * @param to             recipient address
     * @param amount         IST base units to transfer
     * @param nonce          current nonce
     * @param gasPrice       price per gas unit
     * @param gasLimit       max gas
     * @param privateKey     sender's private key
     */
    public CompletableFuture<TransactionReceipt> transferIstCoin(
            String istCoinAddress,
            String from, String to, long amount,
            long nonce, long gasPrice, long gasLimit, PrivateKey privateKey) {
        byte[] calldata = AbiEncoder.encodeTransfer(to, amount).toArrayUnsafe();
        return callContract(from, istCoinAddress, calldata, nonce, gasPrice, gasLimit, privateKey);
    }

    /**
     * Builds, signs, and submits an IST Coin {@code approve(address,uint256)} call.
     * Per the frontrunning-safe contract, the current allowance must be 0 before
     * setting a non-zero value.
     */
    public CompletableFuture<TransactionReceipt> approveIstCoin(
            String istCoinAddress,
            String from, String spender, long amount,
            long nonce, long gasPrice, long gasLimit, PrivateKey privateKey) {
        byte[] calldata = AbiEncoder.encodeApprove(spender, amount).toArrayUnsafe();
        return callContract(from, istCoinAddress, calldata, nonce, gasPrice, gasLimit, privateKey);
    }

    /**
     * Submits a {@code balanceOf(address)} call to the IST Coin contract.
     * The IST balance is returned in the receipt's {@code returnData} field as a
     * 32-byte ABI-encoded {@code uint256}. Use {@link AbiEncoder#decodeUint256(Bytes)}
     * to decode it from the receipt.
     */
    public CompletableFuture<TransactionReceipt> istCoinBalanceOf(
            String istCoinAddress,
            String from, String queryAddress,
            long nonce, long gasPrice, long gasLimit, PrivateKey privateKey) {
        byte[] calldata = AbiEncoder.encodeBalanceOf(queryAddress).toArrayUnsafe();
        return callContract(from, istCoinAddress, calldata, nonce, gasPrice, gasLimit, privateKey);
    }

    // -------------------------------------------------------------------------
    // Stage 2: balance query (read-only, no consensus needed)
    // -------------------------------------------------------------------------

    /**
     * Queries the DepCoin balance of {@code address} from the node.
     *
     * <p>This is a lightweight read — no transaction is created or signed.
     * The reply includes the {@code blockHash} so the client can verify
     * it is reading from the expected chain state. For Byzantine-tolerant reads,
     * query {@code f+1} nodes and verify that at least {@code f+1} return the
     * same {@code (balance, blockHash)} pair.
     *
     * @param address 40-char hex address
     * @return future completing with {@link BalanceResult}
     */
    public CompletableFuture<BalanceResult> queryBalance(String address) {
        CompletableFuture<BalanceResult> future = new CompletableFuture<>();
        pendingBalance.put(address, future);
        future.whenComplete((ok, ex) -> balanceVotes.remove(address));

        String msg = TransactionCodec.buildQueryBalanceMessage(address);
        byte[] buf = msg.getBytes(StandardCharsets.UTF_8);

        sendRawToAll(buf);
        scheduleRetries(buf, address, pendingBalance, MAX_RETRIES);
        scheduleTimeout(future, address, pendingBalance);
        return future;
    }

    // -------------------------------------------------------------------------
    // Stage 1: backward compat
    // -------------------------------------------------------------------------

    @Override
    public CompletableFuture<Void> append(String value) {
        long requestId = nextRequestId.incrementAndGet();
        CompletableFuture<Void> future = new CompletableFuture<>();
        pendingAppend.put(requestId, future);
        future.whenComplete((ok, ex) -> appendVotes.remove(requestId));

        String msg = CMD_APPEND + "\n" + requestId + "\n" + (value != null ? value : "") + "\n";
        byte[] buf = msg.getBytes(StandardCharsets.UTF_8);

        sendRawToAll(buf);
        scheduleRetries(buf, requestId, pendingAppend, MAX_RETRIES);
        scheduleTimeout(future, requestId, pendingAppend);
        return future;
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
                String raw = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();
                String source = packet.getAddress().getHostAddress() + ":" + packet.getPort();
                handleIncoming(raw, source);
            } catch (Exception ignored) { }
        }
    }

    private void handleIncoming(String raw, String source) {
        String[] parts = raw.split("\n", 5);
        if (parts.length < 2) return;
        String cmd = parts[0].trim();

        switch (cmd) {
            case TransactionCodec.CMD_COMMITTED,
                 TransactionCodec.CMD_REJECTED -> handleReceiptReply(parts, source);
            case TransactionCodec.CMD_BALANCE_REPLY -> handleBalanceReply(parts, source);
            case CMD_DECIDED                        -> handleDecided(parts, source);
            default -> log.debug("Unexpected command: {}", cmd);
        }
    }

    private void handleReceiptReply(String[] parts, String source) {
        if (parts.length < 3) return;
        String txId = parts[1].trim();
        String json = parts[2].trim();
        CompletableFuture<TransactionReceipt> future = pendingTx.get(txId);
        if (future == null) return;
        try {
            TransactionReceipt receipt = TransactionCodec.receiptFromJson(json);
            int agree = registerVote(receiptVotes, txId, json, receipt, source);
            if (agree >= quorumReplies && pendingTx.remove(txId, future)) {
                receiptVotes.remove(txId);
                future.complete(receipt);
                log.info("receipt {} for txId={} gasUsed={}", receipt.getStatus(), txId, receipt.getGasUsed());
            }
        } catch (Exception e) {
            log.warn("Failed to parse receipt for txId={}: {}", txId, e.getMessage());
        }
    }

    private void handleBalanceReply(String[] parts, String source) {
        // BALANCE_REPLY\n<address>\n<balance>\n<height>\n<blockHash>
        if (parts.length < 5) return;
        String address   = parts[1].trim();
        CompletableFuture<BalanceResult> future = pendingBalance.get(address);
        if (future == null) return;
        long   balance   = Long.parseLong(parts[2].trim());
        long   height    = Long.parseLong(parts[3].trim());
        String blockHash = parts[4].trim();
        BalanceResult result = new BalanceResult(address, balance, height, blockHash);
        String fingerprint = balance + "|" + height + "|" + blockHash;
        int agree = registerVote(balanceVotes, address, fingerprint, result, source);
        if (agree >= quorumReplies && pendingBalance.remove(address, future)) {
            balanceVotes.remove(address);
            future.complete(result);
            log.info("BALANCE_REPLY address={} balance={} height={}", address, balance, height);
        }
    }

    private void handleDecided(String[] parts, String source) {
        if (parts.length < 2) return;
        try {
            long requestId = Long.parseLong(parts[1].trim());
            CompletableFuture<Void> future = pendingAppend.get(requestId);
            if (future == null) return;
            Set<String> responders = appendVotes.computeIfAbsent(requestId, k -> ConcurrentHashMap.newKeySet());
            responders.add(source);
            if (responders.size() >= quorumReplies && pendingAppend.remove(requestId, future)) {
                appendVotes.remove(requestId);
                future.complete(null);
            }
        } catch (Exception ignored) { }
    }

    // -------------------------------------------------------------------------
    // Retry / timeout helpers
    // -------------------------------------------------------------------------

    private <K, V> void scheduleRetries(byte[] buf, K key, Map<K, ?> pending, int maxRetries) {
        ScheduledExecutorService s = scheduler;
        if (s == null) return;
        for (int i = 1; i <= maxRetries; i++) {
            final int attempt = i;
            s.schedule(() -> {
                if (pending.containsKey(key)) {
                    sendRawToAll(buf);
                    log.debug("retry {} for key={}", attempt, key);
                }
            }, RETRY_INTERVAL_MS * i, TimeUnit.MILLISECONDS);
        }
    }

    private <K, V> void scheduleTimeout(CompletableFuture<V> future, K key, Map<K, ?> pending) {
        ScheduledExecutorService s = scheduler;
        if (s == null) return;
        s.schedule(() -> {
            if (pending.remove(key) != null && !future.isDone()) {
                future.completeExceptionally(
                        new java.util.concurrent.TimeoutException("Timeout waiting for reply"));
            }
        }, TIMEOUT_MS, TimeUnit.MILLISECONDS);
        future.whenComplete((ok, ex) -> pending.remove(key));
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private void sendRawToAll(byte[] buf) {
        for (InetSocketAddress target : targets) {
            sendRaw(buf, target);
        }
    }

    private void sendRaw(byte[] buf, InetSocketAddress target) {
        try {
            DatagramSocket s = socket;
            if (s == null || s.isClosed()) return;
            s.send(new DatagramPacket(buf, buf.length, target.getAddress(), target.getPort()));
        } catch (Exception e) {
            log.warn("Send failed: {}", e.getMessage());
        }
    }

    private <K, V> int registerVote(Map<K, Map<String, ReplyVote<V>>> votes, K key, String fingerprint, V value, String source) {
        Map<String, ReplyVote<V>> byFingerprint = votes.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
        ReplyVote<V> vote = byFingerprint.computeIfAbsent(fingerprint, fp -> new ReplyVote<>(value));
        vote.responders.add(source);
        return vote.responders.size();
    }

    private static final class ReplyVote<V> {
        private final V value;
        private final Set<String> responders = ConcurrentHashMap.newKeySet();

        private ReplyVote(V value) {
            this.value = value;
        }
    }

    // -------------------------------------------------------------------------
    // Result types
    // -------------------------------------------------------------------------

    /**
     * Result of a {@link #queryBalance} call.
     *
     * <p>To verify correctness against Byzantine nodes, query at least {@code f+1}
     * nodes and compare that they all return the same {@code (balance, blockHash)} pair.
     */
    public static final class BalanceResult {
        private final String address;
        private final long   depCoinBalance;
        private final long   blockHeight;
        private final String blockHash;

        public BalanceResult(String address, long depCoinBalance, long blockHeight, String blockHash) {
            this.address        = address;
            this.depCoinBalance = depCoinBalance;
            this.blockHeight    = blockHeight;
            this.blockHash      = blockHash;
        }

        public String getAddress()        { return address; }
        public long   getDepCoinBalance() { return depCoinBalance; }
        public long   getBlockHeight()    { return blockHeight; }
        public String getBlockHash()      { return blockHash; }

        @Override
        public String toString() {
            return "BalanceResult{address=" + address
                    + ", depCoin=" + depCoinBalance
                    + ", height=" + blockHeight
                    + ", blockHash=" + blockHash + "}";
        }
    }
}
