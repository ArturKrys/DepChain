package depchain.blockchain;

import java.util.List;

/**
 * Simplified blockchain service for stage 1.
 *
 * Keeps an in-memory append-only list of strings and is notified by the
 * consensus layer when DECIDE is reached for a value.
 */
public interface BlockchainService {

    /**
     * Upcall from client library: append a new string to the blockchain.
     */
    void append(String value);

    /**
     * Upcall from consensus layer when a value is decided.
     */
    void onDecide(String decidedValue);

    /**
     * Read-only view of the current blockchain state.
     */
    List<String> getAll();
}

