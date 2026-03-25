package depchain.tx;

import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable result of executing a single transaction.
 *
 * <p>Produced by the {@code EvmBlockchainService} after consensus decides a block and
 * all transactions in that block have been applied to the world state.
 *
 * <p>Status semantics:
 * <ul>
 *   <li>{@link Status#COMMITTED} — transaction was executed and its state changes persisted.
 *   <li>{@link Status#REJECTED}  — transaction was not applied; error code explains why.
 *                                  Gas may still be charged (execution failure case).
 * </ul>
 */
public final class TransactionReceipt {

    public enum Status { COMMITTED, REJECTED }

    private final String      txId;
    private final Status      status;
    private final long        gasUsed;
    private final long        feePaid;       // gasPrice * gasUsed in DepCoin base units
    private final long        blockHeight;
    private final String      blockHash;
    private final TxErrorCode errorCode;     // NONE when COMMITTED
    private final byte[]      returnData;    // EVM return bytes; empty for plain transfers

    private TransactionReceipt(Builder b) {
        this.txId        = b.txId;
        this.status      = b.status;
        this.gasUsed     = b.gasUsed;
        this.feePaid     = b.feePaid;
        this.blockHeight = b.blockHeight;
        this.blockHash   = b.blockHash;
        this.errorCode   = b.errorCode != null ? b.errorCode : TxErrorCode.NONE;
        this.returnData  = b.returnData != null
                ? Arrays.copyOf(b.returnData, b.returnData.length)
                : new byte[0];
    }

    // -------------------------------------------------------------------------
    // Accessors
    // -------------------------------------------------------------------------

    public String      getTxId()        { return txId; }
    public Status      getStatus()      { return status; }
    public long        getGasUsed()     { return gasUsed; }
    public long        getFeePaid()     { return feePaid; }
    public long        getBlockHeight() { return blockHeight; }
    public String      getBlockHash()   { return blockHash; }
    public TxErrorCode getErrorCode()   { return errorCode; }
    public byte[]      getReturnData()  { return Arrays.copyOf(returnData, returnData.length); }

    public boolean isCommitted() { return status == Status.COMMITTED; }

    // -------------------------------------------------------------------------
    // Static factory helpers
    // -------------------------------------------------------------------------

    /** Convenience: build a COMMITTED receipt. */
    public static TransactionReceipt committed(String txId, long gasUsed, long gasPrice,
                                               long blockHeight, String blockHash,
                                               byte[] returnData) {
        return builder()
                .txId(txId)
                .status(Status.COMMITTED)
                .gasUsed(gasUsed)
                .feePaid(gasPrice * gasUsed)
                .blockHeight(blockHeight)
                .blockHash(blockHash)
                .errorCode(TxErrorCode.NONE)
                .returnData(returnData)
                .build();
    }

    /** Convenience: build a REJECTED receipt. */
    public static TransactionReceipt rejected(String txId, TxErrorCode reason,
                                              long gasUsed, long gasPrice,
                                              long blockHeight, String blockHash) {
        return builder()
                .txId(txId)
                .status(Status.REJECTED)
                .gasUsed(gasUsed)
                .feePaid(gasPrice * gasUsed)
                .blockHeight(blockHeight)
                .blockHash(blockHash)
                .errorCode(reason)
                .build();
    }

    // -------------------------------------------------------------------------
    // Builder
    // -------------------------------------------------------------------------

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private String      txId;
        private Status      status;
        private long        gasUsed;
        private long        feePaid;
        private long        blockHeight;
        private String      blockHash;
        private TxErrorCode errorCode   = TxErrorCode.NONE;
        private byte[]      returnData  = new byte[0];

        private Builder() {}

        public Builder txId(String txId)             { this.txId        = txId;        return this; }
        public Builder status(Status status)         { this.status      = status;      return this; }
        public Builder gasUsed(long gasUsed)         { this.gasUsed     = gasUsed;     return this; }
        public Builder feePaid(long feePaid)         { this.feePaid     = feePaid;     return this; }
        public Builder blockHeight(long blockHeight) { this.blockHeight = blockHeight; return this; }
        public Builder blockHash(String blockHash)   { this.blockHash   = blockHash;   return this; }
        public Builder errorCode(TxErrorCode code)   { this.errorCode   = code;        return this; }
        public Builder returnData(byte[] data)       { this.returnData  = data;        return this; }

        public TransactionReceipt build() {
            Objects.requireNonNull(txId,   "txId is required");
            Objects.requireNonNull(status, "status is required");
            return new TransactionReceipt(this);
        }
    }

    // -------------------------------------------------------------------------
    // toString
    // -------------------------------------------------------------------------

    @Override
    public String toString() {
        return "TransactionReceipt{txId=" + txId
                + ", status=" + status
                + ", gasUsed=" + gasUsed
                + ", feePaid=" + feePaid
                + ", blockHeight=" + blockHeight
                + ", error=" + errorCode
                + "}";
    }
}
