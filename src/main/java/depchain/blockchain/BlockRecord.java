package depchain.blockchain;

import depchain.tx.Transaction;
import depchain.tx.TransactionReceipt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * A committed blockchain block (Stage 2).
 *
 * <p>This is distinct from {@link depchain.consensus.hotstuff.Block}, which is an
 * internal consensus artifact. A {@code BlockRecord} represents a finalized unit
 * of blockchain history: a list of executed transactions, their receipts, and
 * chain linkage via hashes.
 *
 * <p>Chain linkage:
 * <pre>
 *   blockHash = SHA-256(prevBlockHash + height + tx1.txId + tx2.txId + ...)
 * </pre>
 *
 * <p>Persisted as one JSON file per block (e.g. {@code blocks/block-0000000001.json}).
 */
public final class BlockRecord {

    private final long   height;
    private final String prevBlockHash;
    private final String blockHash;
    private final long   timestamp;           // wall-clock ms at commit time (informational only)
    private final List<Transaction>        transactions;
    private final List<TransactionReceipt> receipts;

    private BlockRecord(Builder b) {
        this.height        = b.height;
        this.prevBlockHash = b.prevBlockHash;
        this.blockHash     = b.blockHash;
        this.timestamp     = b.timestamp;
        this.transactions  = Collections.unmodifiableList(new ArrayList<>(b.transactions));
        this.receipts      = Collections.unmodifiableList(new ArrayList<>(b.receipts));
    }

    // -------------------------------------------------------------------------
    // Accessors
    // -------------------------------------------------------------------------

    public long   getHeight()        { return height; }
    public String getPrevBlockHash() { return prevBlockHash; }
    public String getBlockHash()     { return blockHash; }
    public long   getTimestamp()     { return timestamp; }

    public List<Transaction>        getTransactions() { return transactions; }
    public List<TransactionReceipt> getReceipts()     { return receipts; }

    /** Number of transactions in this block. */
    public int size() { return transactions.size(); }

    /**
     * Hash of the genesis block's "previous" block — a well-known constant used
     * to anchor the chain. All nodes must agree on this value.
     */
    public static final String GENESIS_PREV_HASH =
            "0000000000000000000000000000000000000000000000000000000000000000";

    // -------------------------------------------------------------------------
    // Builder
    // -------------------------------------------------------------------------

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private long   height;
        private String prevBlockHash = GENESIS_PREV_HASH;
        private String blockHash;
        private long   timestamp     = System.currentTimeMillis();
        private final List<Transaction>        transactions = new ArrayList<>();
        private final List<TransactionReceipt> receipts     = new ArrayList<>();

        private Builder() {}

        public Builder height(long height)               { this.height        = height;        return this; }
        public Builder prevBlockHash(String hash)        { this.prevBlockHash = hash;          return this; }
        public Builder blockHash(String hash)            { this.blockHash     = hash;          return this; }
        public Builder timestamp(long timestamp)         { this.timestamp     = timestamp;     return this; }
        public Builder addTransaction(Transaction tx)    { this.transactions.add(tx);          return this; }
        public Builder addReceipt(TransactionReceipt r)  { this.receipts.add(r);               return this; }
        public Builder transactions(List<Transaction> txs) {
            this.transactions.addAll(txs);
            return this;
        }
        public Builder receipts(List<TransactionReceipt> rs) {
            this.receipts.addAll(rs);
            return this;
        }

        public BlockRecord build() {
            Objects.requireNonNull(prevBlockHash, "prevBlockHash is required");
            Objects.requireNonNull(blockHash,     "blockHash is required");
            if (transactions.size() != receipts.size()) {
                throw new IllegalStateException(
                        "transactions and receipts must have the same size ("
                        + transactions.size() + " vs " + receipts.size() + ")");
            }
            return new BlockRecord(this);
        }
    }

    // -------------------------------------------------------------------------
    // toString
    // -------------------------------------------------------------------------

    @Override
    public String toString() {
        return "BlockRecord{height=" + height
                + ", txCount=" + transactions.size()
                + ", blockHash=" + blockHash
                + ", prevHash=" + prevBlockHash
                + "}";
    }
}
