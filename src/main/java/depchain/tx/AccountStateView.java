package depchain.tx;

/**
 * Read-only view of account state needed for transaction validation.
 *
 * <p>This interface decouples {@link TransactionValidator} from the concrete
 * world-state implementation (Besu {@code MutableWorldState}), allowing the
 * validator to be tested in isolation with a simple stub.
 *
 * <p>Implemented by {@code EvmBlockchainService} in step 5.
 */
public interface AccountStateView {

    /**
     * Returns the current DepCoin balance for the given address, in base units.
     * Returns 0 for unknown addresses (they start with no funds).
     *
     * @param address 40-char hex address (no 0x prefix)
     */
    long getDepCoinBalance(String address);

    /**
     * Returns the next expected nonce for the given address.
     * For a fresh account this is 0; after one committed transaction it is 1, etc.
     *
     * @param address 40-char hex address (no 0x prefix)
     */
    long getNextNonce(String address);
}
