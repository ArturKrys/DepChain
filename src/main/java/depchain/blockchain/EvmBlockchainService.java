package depchain.blockchain;

import depchain.tx.AccountStateView;
import depchain.tx.Transaction;
import depchain.tx.TransactionCodec;
import depchain.tx.TransactionReceipt;
import depchain.tx.TransactionValidator;
import depchain.tx.TxErrorCode;
import depchain.util.Log;

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Stage 2 blockchain service: executes transactions deterministically using the Besu EVM.
 *
 * <p>Replaces {@link InMemoryBlockchainService} as the service wired into {@code NodeServer}.
 * Implements both {@link BlockchainService} (consensus upcall path) and
 * {@link AccountStateView} (validator query path).
 *
 * <h2>Execution flow per block</h2>
 * <ol>
 *   <li>Consensus calls {@link #onDecide(String)} with a serialised block payload:
 *       either {@code SUBMIT_BLOCK} (JSON array of transactions) or legacy {@code SUBMIT_TX}.
 *   <li>Transactions are executed in list order (fee-ordered batch from {@link Mempool}).
 *   <li>Pre-execution validation per tx (nonce, balance — defence in depth).
 *   <li>EVM execution via {@link WorldStateManager}.
 *   <li>Fee deduction + nonce increment per tx.
 *   <li>One {@link BlockRecord} with all txs/receipts; height increments once.
 *   <li>Receipts are delivered to {@code ClientRequestHandler} via callback (one per tx).
 * </ol>
 *
 * <h2>Genesis initialisation</h2>
 * Call {@link #initFromGenesis(GenesisState)} after constructing this service and
 * before starting the node. This sets DepCoin balances and deploys the IST Coin contract.
 */
public final class EvmBlockchainService implements BlockchainService, AccountStateView {

    private static final Log log = Log.forClass(EvmBlockchainService.class);

    /** Path to compiled IST Coin creation bytecode (hex, single line). */
    private static final String BYTECODE_RESOURCE = "/contracts/ISTCoin.bin";

    // -------------------------------------------------------------------------
    // State
    // -------------------------------------------------------------------------

    private final WorldStateManager worldState;

    /** Pending transactions ordered by gasPrice; nonce-safe per account. */
    private final Mempool mempool = new Mempool();

    /** Optional validator — set by NodeServer after constructing with crypto + key lookup. */
    private volatile TransactionValidator validator;

    /** txId -> receipt, populated after onDecide. */
    private final Map<String, TransactionReceipt> receipts = new ConcurrentHashMap<>();

    /** Blocks committed so far (index = height). */
    private final List<BlockRecord> blocks = Collections.synchronizedList(new ArrayList<>());

    /**
     * Stage 1 / demo compatibility: opaque strings decided by HotStuff but not executed as EVM txs
     * (e.g. {@code propose("hello")}). Exposed via {@link #getAll()} before Stage 2 tx ids.
     */
    private final List<String> stage1DecidedLog = Collections.synchronizedList(new ArrayList<>());

    /** Current block height (0 = genesis, 1 = first tx block, ...). */
    private final AtomicLong blockHeight = new AtomicLong(0L);

    /** Hash of the last committed block (used for chain linking). */
    private volatile String lastBlockHash = BlockRecord.GENESIS_PREV_HASH;

    /** Persists blocks to disk. */
    private final BlockStore blockStore;

    /** Called after each decided transaction (by ClientRequestHandler to reply to client). */
    private volatile Consumer<TransactionReceipt> receiptCallback;

    /**
     * Called when a value should be proposed to consensus (set by NodeServer).
     */
    private volatile Consumer<String> proposer;

    private volatile String istCoinAddress;

    // -------------------------------------------------------------------------
    // Constructor
    // -------------------------------------------------------------------------

    public EvmBlockchainService() {
        this(new WorldStateManager(), new BlockStore());
    }

    /**
     * Constructs a service that persists blocks to the given {@link BlockStore}.
     * Use this constructor in demos and tests to avoid writing to the default
     * {@code data/blocks/} directory.
     */
    public EvmBlockchainService(BlockStore blockStore) {
        this(new WorldStateManager(), blockStore);
    }

    private EvmBlockchainService(WorldStateManager worldState, BlockStore blockStore) {
        this.worldState = Objects.requireNonNull(worldState, "worldState");
        this.blockStore = Objects.requireNonNull(blockStore, "blockStore");
    }

    // -------------------------------------------------------------------------
    // Genesis initialisation
    // -------------------------------------------------------------------------

    /**
     * Initialises world state from the genesis configuration, then replays any
     * blocks already persisted on disk so the node resumes from where it left off.
     *
     * <p>Steps:
     * <ol>
     *   <li>Set DepCoin balances for all EOA accounts.
     *   <li>Deploy the IST Coin contract using its creation bytecode.
     *   <li>Distribute initial IST Coin balances.
     *   <li>Replay persisted blocks (if any) to restore world state after a restart.
     * </ol>
     *
     * @param genesis parsed genesis state
     * @throws IOException if the ISTCoin bytecode resource or block files cannot be read
     * @throws IllegalStateException if the contract deployment fails
     */
    public void initFromGenesis(GenesisState genesis) throws IOException {
        genesis.validate();
        this.istCoinAddress = genesis.getIstCoinAddress();
        log.info("Initialising world state from genesis (blockHeight={})", genesis.getBlockHeight());

        // 1. Set DepCoin balances for all accounts
        for (GenesisState.AccountEntry entry : genesis.getAccounts()) {
            worldState.setDepCoinBalance(entry.getAddress(), entry.getDepCoinBalance());
            log.info("genesis account {} ({}) depCoin={}", entry.getLabel(), entry.getAddress(), entry.getDepCoinBalance());
        }

        // Give the genesis deployer enough DepCoin to pay gas for contract deployment
        worldState.setDepCoinBalance(WorldStateManager.GENESIS_DEPLOYER, 1_000_000_000L);

        // 2. Deploy IST Coin contract
        String creationBytecode = loadBytecode();
        log.info("Deploying IST Coin at {} using creation bytecode ({} chars)", istCoinAddress, creationBytecode.length());
        WorldStateManager.ExecutionResult deployResult =
                worldState.deployContract(WorldStateManager.GENESIS_DEPLOYER, istCoinAddress, creationBytecode);
        if (!deployResult.isSuccess()) {
            throw new IllegalStateException(
                    "IST Coin contract deployment failed: " + deployResult.getErrorMessage());
        }
        log.info("IST Coin deployed at {}, gasUsed={}", istCoinAddress, deployResult.getGasUsed());

        // 3. Distribute initial IST Coin balances via transfer() calls from deployer
        for (GenesisState.IstCoinBalanceEntry entry : genesis.getIstCoinBalances()) {
            distributeIstCoin(entry.getAddress(), entry.getBalance());
        }

        blockHeight.set(genesis.getBlockHeight());
        log.info("Genesis initialisation complete. blockHeight={}", blockHeight.get());

        // Replay any blocks already persisted on disk (node restart recovery)
        recoverFromDisk();
    }

    /**
     * Reloads persisted blocks from disk and re-applies their world state.
     *
     * <p>Rather than re-executing every transaction (slow), we restore the
     * account balances and nonces directly from each block's state snapshot,
     * then reconstruct the in-memory data structures (receipts, blocks list,
     * blockHeight, lastBlockHash) so the node resumes from the last committed block.
     */
    private void recoverFromDisk() throws IOException {
        List<BlockStore.PersistedBlock> persisted = blockStore.loadAll();
        if (persisted.isEmpty()) {
            log.info("No persisted blocks found — starting fresh after genesis.");
            return;
        }

        log.info("Recovering {} block(s) from disk…", persisted.size());
        for (BlockStore.PersistedBlock pb : persisted) {
            BlockRecord block = pb.getBlock();

            // Restore world state from the snapshot of this block
            for (Map.Entry<String, WorldStateManager.AccountSnapshot> e : pb.getState().entrySet()) {
                worldState.setDepCoinBalance(e.getKey(), e.getValue().balance);
                worldState.setNonce(e.getKey(), e.getValue().nonce);
            }

            // Rebuild in-memory structures
            for (TransactionReceipt receipt : block.getReceipts()) {
                receipts.put(receipt.getTxId(), receipt);
            }
            blocks.add(block);
            blockHeight.set(block.getHeight());
            lastBlockHash = block.getBlockHash();

            log.info("Recovered block {} (hash={})", block.getHeight(), block.getBlockHash());
        }
        log.info("Recovery complete. Resumed at blockHeight={}", blockHeight.get());
    }

    private void distributeIstCoin(String recipient, long amount) {
        if (amount <= 0) return;
        // ABI encode: transfer(address,uint256)
        // selector = keccak256("transfer(address,uint256)")[0:4]
        Bytes calldata = AbiEncoder.encodeTransfer(recipient, amount);
        WorldStateManager.ExecutionResult result =
                worldState.callContract(
                        WorldStateManager.GENESIS_DEPLOYER,
                        istCoinAddress,
                        calldata,
                        0L,
                        500_000L);
        if (!result.isSuccess()) {
            log.warn("IST Coin transfer to {} (amount={}) failed during genesis: {}",
                    recipient, amount, result.getErrorMessage());
        } else {
            log.info("Genesis IST Coin distributed: {} -> {} amount={}", WorldStateManager.GENESIS_DEPLOYER, recipient, amount);
        }
    }

    private String loadBytecode() throws IOException {
        // Try classpath resource first, then file system
        InputStream is = getClass().getResourceAsStream(BYTECODE_RESOURCE);
        if (is != null) {
            try (is) {
                return new String(is.readAllBytes(), StandardCharsets.UTF_8).trim();
            }
        }
        // Fall back to file system (useful when running from IDE)
        Path fallback = Path.of("src/main/resources/contracts/ISTCoin.bin");
        if (Files.exists(fallback)) {
            return Files.readString(fallback).trim();
        }
        throw new IOException("ISTCoin.bin not found at resource path " + BYTECODE_RESOURCE
                + " nor at " + fallback);
    }

    // -------------------------------------------------------------------------
    // BlockchainService — Stage 1 compatibility
    // -------------------------------------------------------------------------

    @Override
    public void append(String value) {
        if (proposer != null) {
            proposer.accept(value);
        }
    }

    /** Called by NodeServer to wire the proposer. */
    public void setProposer(Consumer<String> proposer) {
        this.proposer = proposer;
    }

    /** Sets the transaction validator (requires CryptoProvider + publicKey lookup). */
    public void setValidator(TransactionValidator validator) {
        this.validator = validator;
    }

    /** Called by ClientRequestHandler to receive receipts and reply to clients. */
    public void setReceiptCallback(Consumer<TransactionReceipt> receiptCallback) {
        this.receiptCallback = receiptCallback;
    }

    public String getIstCoinAddress() {
        return istCoinAddress;
    }

    // -------------------------------------------------------------------------
    // BlockchainService — Stage 2 submitTransaction
    // -------------------------------------------------------------------------

    /**
     * Validates a transaction, inserts it into the mempool, and triggers a consensus proposal.
     *
     * @return {@code null} if accepted (result will arrive via receipt callback);
     *         a REJECTED {@link TransactionReceipt} if the transaction fails validation
     */
    @Override
    public TransactionReceipt submitTransaction(Transaction tx) {
        if (tx == null) {
            return null;
        }

        // 1. Validate (signature, nonce, balance)
        TransactionValidator v = this.validator;
        if (v != null) {
            TransactionValidator.ValidationResult result = v.validate(tx);
            if (!result.isValid()) {
                log.info("Rejecting tx {}: {}", tx.getTxId(), result.getReason());
                return TransactionReceipt.rejected(
                        tx.getTxId(), result.getError(), 0L, tx.getGasPrice(),
                        blockHeight.get(), lastBlockHash);
            }
        }

        // 2. Duplicate already committed → reject (true replay attack / user mistake)
        if (receipts.containsKey(tx.getTxId())) {
            return TransactionReceipt.rejected(
                    tx.getTxId(), TxErrorCode.DUPLICATE_TRANSACTION, 0L, tx.getGasPrice(),
                    blockHeight.get(), lastBlockHash);
        }
        // Same txId still in mempool → idempotent accept (UDP client retries must not
        // surface as DUPLICATE while the tx is still pending consensus).
        if (mempool.contains(tx.getTxId())) {
            log.debug("Duplicate SUBMIT_TX for tx {} — already in mempool, treating as idempotent", tx.getTxId());
            return null;
        }

        // 3. Add to mempool
        mempool.submit(tx);
        log.info("tx {} from {} accepted into mempool (size={})", tx.getTxId(), tx.getFrom(), mempool.size());

        // 4. Propose a fee-ordered batch (multi-tx block) — HotStuffNode::propose is a no-op for non-leaders
        proposeNextBlock();

        return null; // accepted — receipt will arrive via callback after consensus
    }

    /**
     * Builds the next block from the mempool (highest effective fee first, nonce-safe) and sends it
     * to the consensus layer as a {@link TransactionCodec#CMD_SUBMIT_BLOCK} payload.
     */
    private void proposeNextBlock() {
        Consumer<String> p = proposer;
        if (p == null) return;
        List<Transaction> batch = mempool.buildBlock(this);
        if (batch.isEmpty()) return;
        p.accept(TransactionCodec.buildSubmitBlockMessage(batch));
    }

    // -------------------------------------------------------------------------
    // BlockchainService — Stage 2 onDecide
    // -------------------------------------------------------------------------

    /**
     * Called by the consensus layer when a value is decided.
     *
     * <p>Stage 2: {@link TransactionCodec#CMD_SUBMIT_BLOCK} (JSON array) or legacy
     * {@link TransactionCodec#CMD_SUBMIT_TX} with one transaction. Otherwise (Stage 1 plain string)
     * no EVM execution.
     */
    @Override
    public void onDecide(String decidedValue) {
        if (decidedValue == null || decidedValue.isBlank()) return;

        String blockPrefix = TransactionCodec.CMD_SUBMIT_BLOCK + "\n";
        if (decidedValue.startsWith(blockPrefix)) {
            String body = decidedValue.substring(blockPrefix.length()).trim();
            try {
                List<Transaction> batch = TransactionCodec.transactionsFromJsonArray(body);
                if (!batch.isEmpty()) {
                    executeAndRecordBlock(batch);
                }
            } catch (Exception e) {
                log.warn("Invalid SUBMIT_BLOCK payload: {}", e.getMessage());
            }
            return;
        }

        Transaction tx = tryDeserialise(decidedValue);
        if (tx != null) {
            executeAndRecordBlock(List.of(tx));
        } else {
            // HotStuff string payloads (demos, Stage 1 tests, APPEND with REQ:…)
            stage1DecidedLog.add(decidedValue);
            log.info("onDecide: plain string (Stage 1 mode): {}", decidedValue);
        }
    }

    private Transaction tryDeserialise(String payload) {
        try {
            // Stage 2 wire format: CMD\ntxId\n{json}
            String[] parts = payload.split("\n", 3);
            if (parts.length >= 3
                    && (TransactionCodec.CMD_SUBMIT_TX.equals(parts[0])
                        || "{".equals(parts[0].trim()))) {
                return TransactionCodec.fromJson(parts[2]);
            }
            // Try direct JSON
            if (payload.trim().startsWith("{")) {
                return TransactionCodec.fromJson(payload.trim());
            }
        } catch (Exception ignored) { }
        return null;
    }

    // -------------------------------------------------------------------------
    // Transaction execution
    // -------------------------------------------------------------------------

    private void executeAndRecordBlock(List<Transaction> txs) {
        if (txs == null || txs.isEmpty()) return;

        long height = blockHeight.get() + 1;
        String prevHash = lastBlockHash;

        List<String> txIds = new ArrayList<>(txs.size());
        for (Transaction t : txs) {
            txIds.add(t.getTxId());
        }
        String blockHash = computeBlockHash(prevHash, height, txIds);

        List<TransactionReceipt> receiptList = new ArrayList<>(txs.size());
        for (Transaction tx : txs) {
            TransactionReceipt receipt = executeSingleTransaction(tx, height, blockHash);
            receipts.put(tx.getTxId(), receipt);
            receiptList.add(receipt);
            mempool.remove(tx.getTxId());
        }
        mempool.pruneStale(this);

        lastBlockHash = blockHash;
        blockHeight.set(height);

        BlockRecord block = BlockRecord.builder()
                .height(height)
                .prevBlockHash(prevHash)
                .blockHash(blockHash)
                .transactions(txs)
                .receipts(receiptList)
                .build();
        blocks.add(block);

        log.info("Block {} committed: {} tx(s), first txId={}, last status={}, gasUsed={}",
                height, txs.size(), txs.get(0).getTxId(),
                receiptList.get(receiptList.size() - 1).getStatus(),
                receiptList.get(receiptList.size() - 1).getGasUsed());

        try {
            blockStore.persist(block, worldState.getStateSnapshot());
        } catch (IOException e) {
            log.warn("Failed to persist block {}: {}", height, e.getMessage());
        }

        Consumer<TransactionReceipt> cb = receiptCallback;
        if (cb != null) {
            for (TransactionReceipt r : receiptList) {
                cb.accept(r);
            }
        }
    }

    private TransactionReceipt executeSingleTransaction(Transaction tx, long height, String blockHash) {

        // Defence-in-depth: re-validate nonce and balance before executing
        long expectedNonce = worldState.getNextNonce(tx.getFrom());
        if (tx.getNonce() != expectedNonce) {
            log.warn("txId={} nonce mismatch: expected={} got={}", tx.getTxId(), expectedNonce, tx.getNonce());
            return TransactionReceipt.rejected(tx.getTxId(), TxErrorCode.NONCE_MISMATCH,
                    0L, tx.getGasPrice(), height, blockHash);
        }
        long required = tx.maxFee() + tx.getValue();
        if (worldState.getDepCoinBalance(tx.getFrom()) < required) {
            log.warn("txId={} insufficient balance: required={}", tx.getTxId(), required);
            return TransactionReceipt.rejected(tx.getTxId(), TxErrorCode.INSUFFICIENT_BALANCE,
                    0L, tx.getGasPrice(), height, blockHash);
        }

        WorldStateManager.ExecutionResult result;
        if (tx.isDeployment()) {
            // Contract deployment
            String contractAddress = deriveContractAddress(tx.getFrom(), tx.getNonce());
            result = worldState.deployContract(tx.getFrom(), contractAddress,
                    bytesToHex(tx.getInput()));
        } else if (tx.getInput().length == 0 || tx.getInput().length < 4) {
            // Plain DepCoin transfer (no calldata)
            worldState.transferDepCoin(tx.getFrom(), tx.getTo(), tx.getValue());
            result = new WorldStateManager.ExecutionResult(true, 21_000L, Bytes.EMPTY);
        } else {
            // Contract call (e.g. IST Coin transfer)
            result = worldState.callContract(
                    tx.getFrom(), tx.getTo(),
                    Bytes.wrap(tx.getInput()),
                    tx.getValue(),
                    tx.getGasLimit());
        }

        // Always charge gas and increment nonce (even on failure)
        long gasUsed = Math.min(result.getGasUsed(), tx.getGasLimit());
        worldState.chargeGasAndIncrementNonce(tx.getFrom(), tx.getGasPrice(), gasUsed);

        if (result.isSuccess()) {
            return TransactionReceipt.committed(
                    tx.getTxId(), gasUsed, tx.getGasPrice(), height, blockHash,
                    result.getReturnData().toArrayUnsafe());
        } else {
            return TransactionReceipt.rejected(
                    tx.getTxId(), TxErrorCode.EXECUTION_FAILED,
                    gasUsed, tx.getGasPrice(), height, blockHash);
        }
    }

    // -------------------------------------------------------------------------
    // AccountStateView
    // -------------------------------------------------------------------------

    @Override
    public long getDepCoinBalance(String address) {
        return worldState.getDepCoinBalance(address);
    }

    @Override
    public long getNextNonce(String address) {
        return worldState.getNextNonce(address);
    }

    // -------------------------------------------------------------------------
    // Read-only queries
    // -------------------------------------------------------------------------

    public TransactionReceipt getReceipt(String txId) {
        return receipts.get(txId);
    }

    public List<BlockRecord> getBlocks() {
        return Collections.unmodifiableList(blocks);
    }

    @Override
    public String getLastBlockHash() {
        return lastBlockHash;
    }

    @Override
    public long getBlockHeight() {
        return blockHeight.get();
    }

    public long getCurrentBlockHeight() {
        return blockHeight.get();
    }

    @Override
    public List<String> getAll() {
        // Stage 1: decided opaque strings in order; Stage 2: txIds from committed blocks in order
        List<String> out = new ArrayList<>(stage1DecidedLog);
        for (BlockRecord b : blocks) {
            for (Transaction tx : b.getTransactions()) {
                out.add(tx.getTxId());
            }
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static String computeBlockHash(String prevHash, long height, List<String> orderedTxIds) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(prevHash.getBytes(StandardCharsets.UTF_8));
            md.update(Long.toString(height).getBytes(StandardCharsets.UTF_8));
            for (String txId : orderedTxIds) {
                md.update(txId.getBytes(StandardCharsets.UTF_8));
            }
            byte[] hash = md.digest();
            StringBuilder sb = new StringBuilder(64);
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 unavailable", e);
        }
    }

    /**
     * Simplified contract address derivation: hex(SHA-256(from + nonce))[0:40].
     * In Ethereum this is RLP(creator, nonce) → keccak256 → last 20 bytes.
     * For DepChain we use SHA-256 for consistency with the rest of the project.
     */
    private static String deriveContractAddress(String from, long nonce) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(from.getBytes(StandardCharsets.UTF_8));
            md.update(Long.toString(nonce).getBytes(StandardCharsets.UTF_8));
            byte[] hash = md.digest();
            StringBuilder sb = new StringBuilder(40);
            for (int i = 12; i < 32; i++) sb.append(String.format("%02x", hash[i]));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 unavailable", e);
        }
    }

    private static String bytesToHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
