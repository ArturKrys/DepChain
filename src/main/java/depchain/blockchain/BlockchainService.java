package depchain.blockchain;

import depchain.tx.Transaction;
import depchain.tx.TransactionReceipt;

import java.util.List;

/**
 * Blockchain service interface — covers both Stage 1 and Stage 2.
 *
 * <p>Stage 1: append-only string service driven by HotStuff consensus.
 * Stage 2: transaction-processing service with EVM execution.
 */
public interface BlockchainService {

    /**
     * Stage 1: append a string value (triggers propose to consensus).
     */
    void append(String value);

    /**
     * Upcall from the consensus layer when a value is decided.
     */
    void onDecide(String decidedValue);

    /**
     * Read-only view of the current blockchain state.
     */
    List<String> getAll();

    /**
     * Stage 2: submit a signed transaction for validation, mempool insertion, and eventual execution.
     *
     * <p>Returns {@code null} if the transaction was accepted and queued — the result
     * will be delivered later via the receipt callback.
     * Returns a REJECTED {@link TransactionReceipt} if the transaction was rejected
     * immediately (invalid signature, bad nonce, insufficient balance, etc.).
     *
     * <p>Default implementation throws {@link UnsupportedOperationException}
     * (Stage 1 services do not support transactions).
     */
    default TransactionReceipt submitTransaction(Transaction tx) {
        throw new UnsupportedOperationException(
                "submitTransaction is not supported by this BlockchainService (Stage 1 mode)");
    }

    /**
     * Stage 2: returns the current DepCoin balance of an address, in base units.
     * Returns 0 for unknown addresses.
     */
    default long getDepCoinBalance(String address) {
        return 0L;
    }

    /**
     * Stage 2: returns the hash of the most recently committed block.
     * Used by clients to verify they are reading from a consistent state.
     */
    default String getLastBlockHash() {
        return BlockRecord.GENESIS_PREV_HASH;
    }

    /**
     * Stage 2: returns the current block height.
     */
    default long getBlockHeight() {
        return 0L;
    }
}

