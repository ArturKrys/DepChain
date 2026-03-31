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
 *   <li>Consensus calls {@link #onDecide(String)} with a serialised transaction (JSON).
 *   <li>The transaction is deserialised from the decided payload.
 *   <li>Pre-execution validation (nonce, balance — defence in depth, validator already ran).
 *   <li>EVM execution via {@link WorldStateManager}.
 *   <li>Fee deduction + nonce increment.
 *   <li>{@link TransactionReceipt} stored and block height incremented.
 *   <li>The receipt is made available to {@code ClientRequestHandler} via callback.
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

    /** Current block height (0 = genesis, 1 = first tx block, ...). */
    private final AtomicLong blockHeight = new AtomicLong(0L);

    /** Hash of the last committed block (used for chain linking). */
    private volatile String lastBlockHash = BlockRecord.GENESIS_PREV_HASH;

    /** Persists blocks to disk. */
    private final BlockStore blockStore = new BlockStore();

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
        this.worldState = new WorldStateManager();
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

        // 2. Check duplicate (already executed or already in mempool)
        if (receipts.containsKey(tx.getTxId())) {
            return TransactionReceipt.rejected(
                    tx.getTxId(), TxErrorCode.DUPLICATE_TRANSACTION, 0L, tx.getGasPrice(),
                    blockHeight.get(), lastBlockHash);
        }
        if (mempool.contains(tx.getTxId())) {
            return TransactionReceipt.rejected(
                    tx.getTxId(), TxErrorCode.DUPLICATE_TRANSACTION, 0L, tx.getGasPrice(),
                    blockHeight.get(), lastBlockHash);
        }

        // 3. Add to mempool
        mempool.submit(tx);
        log.info("tx {} from {} accepted into mempool (size={})", tx.getTxId(), tx.getFrom(), mempool.size());

        // 4. Trigger propose — HotStuffNode::propose is a no-op for non-leaders
        Consumer<String> p = proposer;
        if (p != null) {
            p.accept(TransactionCodec.buildSubmitMessage(tx));
        }

        return null; // accepted — receipt will arrive via callback after consensus
    }

    // -------------------------------------------------------------------------
    // BlockchainService — Stage 2 onDecide
    // -------------------------------------------------------------------------

    /**
     * Called by the consensus layer when a value is decided.
     *
     * <p>If the payload is a serialised {@link Transaction} (JSON), it is executed
     * via the EVM. Otherwise (Stage 1 plain string), it is appended for compatibility.
     */
    @Override
    public void onDecide(String decidedValue) {
        if (decidedValue == null || decidedValue.isBlank()) return;

        // Try to parse as a Stage 2 transaction
        Transaction tx = tryDeserialise(decidedValue);
        if (tx != null) {
            executeAndRecordTransaction(tx);
        } else {
            // Stage 1 fallback: plain string, no EVM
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

    private void executeAndRecordTransaction(Transaction tx) {
        long height = blockHeight.get() + 1;
        String prevHash = lastBlockHash;

        TransactionReceipt receipt = executeSingleTransaction(tx, height, prevHash);

        // Store receipt
        receipts.put(tx.getTxId(), receipt);

        // Remove executed tx from mempool and prune stale nonces
        mempool.remove(tx.getTxId());
        mempool.pruneStale(this);

        // Update chain state
        String blockHash = computeBlockHash(prevHash, height, tx.getTxId());
        lastBlockHash = blockHash;
        blockHeight.set(height);

        // Record block (single-tx block for now; batching added in step 6)
        BlockRecord block = BlockRecord.builder()
                .height(height)
                .prevBlockHash(prevHash)
                .blockHash(blockHash)
                .addTransaction(tx)
                .addReceipt(receipt)
                .build();
        blocks.add(block);

        log.info("Block {} committed: txId={}, status={}, gasUsed={}",
                height, tx.getTxId(), receipt.getStatus(), receipt.getGasUsed());

        // Persist block to disk with current world-state snapshot
        try {
            blockStore.persist(block, worldState.getStateSnapshot());
        } catch (IOException e) {
            log.warn("Failed to persist block {}: {}", height, e.getMessage());
        }

        // Notify client
        Consumer<TransactionReceipt> cb = receiptCallback;
        if (cb != null) cb.accept(receipt);
    }

    private TransactionReceipt executeSingleTransaction(Transaction tx, long height, String prevHash) {
        String blockHash = computeBlockHash(prevHash, height, tx.getTxId());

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
        // Stage 1 compatibility: return txIds of all decided transactions
        List<String> ids = new ArrayList<>();
        for (BlockRecord b : blocks) {
            for (Transaction tx : b.getTransactions()) ids.add(tx.getTxId());
        }
        return ids;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static String computeBlockHash(String prevHash, long height, String txId) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(prevHash.getBytes(StandardCharsets.UTF_8));
            md.update(Long.toString(height).getBytes(StandardCharsets.UTF_8));
            md.update(txId.getBytes(StandardCharsets.UTF_8));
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
