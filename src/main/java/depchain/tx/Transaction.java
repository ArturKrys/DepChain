package depchain.tx;

import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable representation of a Stage-2 DepChain transaction.
 *
 * <p>Field semantics:
 * <ul>
 *   <li>{@code txId}      — hex-encoded SHA-256 of the canonical bytes (computed by
 *                           {@link TransactionCodec#computeTxId}); never null after construction
 *                           via the builder.
 *   <li>{@code from}      — hex address of the sender account (40 hex chars, no 0x prefix).
 *   <li>{@code to}        — hex address of the recipient or contract; {@code null} for deploys.
 *   <li>{@code value}     — DepCoin (native currency) to transfer, in base units; >= 0.
 *   <li>{@code input}     — ABI-encoded calldata for smart-contract calls, or contract
 *                           creation bytecode for deploys; empty byte array for plain transfers.
 *   <li>{@code nonce}     — per-account monotonically increasing counter (anti-replay).
   *   <li>{@code gasPrice}  — price per gas unit in DepCoin base units; must be > 0 (minimum 1).
 *   <li>{@code gasLimit}  — maximum gas the sender authorises for this tx; must be > 0.
 *   <li>{@code signature} — RSA-SHA256 signature over canonical bytes (see
 *                           {@link TransactionCodec#canonicalBytes}); set after signing.
 * </ul>
 *
 * <p>Use {@link Transaction.Builder} to construct instances.
 */
public final class Transaction {

    private final String txId;
    private final String from;
    private final String to;           // null for contract deployment
    private final long   value;
    private final byte[] input;
    private final long   nonce;
    private final long   gasPrice;
    private final long   gasLimit;
    private final byte[] signature;

    private Transaction(Builder b) {
        this.txId      = b.txId;
        this.from      = b.from;
        this.to        = b.to;
        this.value     = b.value;
        this.input     = b.input != null ? Arrays.copyOf(b.input, b.input.length) : new byte[0];
        this.nonce     = b.nonce;
        this.gasPrice  = b.gasPrice;
        this.gasLimit  = b.gasLimit;
        this.signature = b.signature != null
                ? Arrays.copyOf(b.signature, b.signature.length)
                : new byte[0];
    }

    // -------------------------------------------------------------------------
    // Accessors
    // -------------------------------------------------------------------------

    public String getTxId()      { return txId; }
    public String getFrom()      { return from; }
    public String getTo()        { return to; }
    public long   getValue()     { return value; }
    public byte[] getInput()     { return Arrays.copyOf(input, input.length); }
    public long   getNonce()     { return nonce; }
    public long   getGasPrice()  { return gasPrice; }
    public long   getGasLimit()  { return gasLimit; }
    public byte[] getSignature() { return Arrays.copyOf(signature, signature.length); }

    /** True when {@code to} is null, i.e. this is a contract-deployment transaction. */
    public boolean isDeployment() { return to == null; }

    /**
     * Maximum DepCoin fee the sender pre-authorises: gasPrice * gasLimit.
     * Actual fee will be gasPrice * gasUsed (see {@link TransactionReceipt}).
     */
    public long maxFee() { return gasPrice * gasLimit; }

    // -------------------------------------------------------------------------
    // Builder
    // -------------------------------------------------------------------------

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private String txId;
        private String from;
        private String to;
        private long   value;
        private byte[] input     = new byte[0];
        private long   nonce;
        private long   gasPrice;
        private long   gasLimit;
        private byte[] signature = new byte[0];

        private Builder() {}

        public Builder txId(String txId)           { this.txId = txId;           return this; }
        public Builder from(String from)           { this.from = from;           return this; }
        public Builder to(String to)               { this.to = to;               return this; }
        public Builder value(long value)           { this.value = value;         return this; }
        public Builder input(byte[] input)         { this.input = input;         return this; }
        public Builder nonce(long nonce)           { this.nonce = nonce;         return this; }
        public Builder gasPrice(long gasPrice)     { this.gasPrice = gasPrice;   return this; }
        public Builder gasLimit(long gasLimit)     { this.gasLimit = gasLimit;   return this; }
        public Builder signature(byte[] signature) { this.signature = signature; return this; }

        public Transaction build() {
            Objects.requireNonNull(from, "from is required");
            if (gasLimit <= 0) throw new IllegalArgumentException("gasLimit must be > 0");
            if (gasPrice <= 0) throw new IllegalArgumentException("gasPrice must be > 0 (minimum 1 DepCoin per gas unit)");
            if (value < 0)     throw new IllegalArgumentException("value must be >= 0");
            if (nonce < 0)     throw new IllegalArgumentException("nonce must be >= 0");
            return new Transaction(this);
        }
    }

    // -------------------------------------------------------------------------
    // equals / hashCode / toString
    // -------------------------------------------------------------------------

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Transaction t)) return false;
        return Objects.equals(txId, t.txId);
    }

    @Override
    public int hashCode() { return Objects.hashCode(txId); }

    @Override
    public String toString() {
        return "Transaction{txId=" + txId
                + ", from=" + from
                + ", to=" + (to != null ? to : "null(deploy)")
                + ", value=" + value
                + ", nonce=" + nonce
                + ", gasPrice=" + gasPrice
                + ", gasLimit=" + gasLimit
                + "}";
    }
}
