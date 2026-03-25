package depchain.tx;

import depchain.crypto.CryptoProvider;

import java.security.PublicKey;
import java.util.Objects;
import java.util.function.Function;

/**
 * Stateless validator for incoming transactions.
 *
 * <p>Applied by {@code ClientRequestHandler} as the first line of defence against
 * Byzantine clients — any transaction that fails validation is rejected immediately,
 * before it reaches the consensus layer.
 *
 * <h2>Validation layers</h2>
 * <ol>
 *   <li><b>Structural</b> — required fields present, address format, gasPrice/gasLimit > 0.
 *   <li><b>Cryptographic</b> — signature matches {@code from} address (via public key lookup).
 *   <li><b>State</b> — nonce matches expected value, balance covers max fee + value.
 * </ol>
 *
 * <p>State checks require an {@link AccountStateView}. If {@code null} is passed,
 * state checks are skipped (useful in unit tests or when called before EVM is ready).
 *
 * <p>Public key resolution is provided by a {@code Function<String, PublicKey>} so the
 * validator does not depend on a specific config type. The server wires this from
 * {@code SystemConfig} or a client registry.
 */
public final class TransactionValidator {

    private final CryptoProvider             crypto;
    private final Function<String, PublicKey> publicKeyForAddress;
    private final AccountStateView           stateView; // may be null → skip state checks

    /**
     * Full validator: structural + cryptographic + state checks.
     *
     * @param crypto             crypto provider (same instance used by the node)
     * @param publicKeyForAddress maps a 40-char hex address to its RSA public key;
     *                            returns {@code null} for unknown addresses
     * @param stateView          read-only account state; may be {@code null}
     */
    public TransactionValidator(CryptoProvider crypto,
                                Function<String, PublicKey> publicKeyForAddress,
                                AccountStateView stateView) {
        this.crypto              = Objects.requireNonNull(crypto);
        this.publicKeyForAddress = Objects.requireNonNull(publicKeyForAddress);
        this.stateView           = stateView; // nullable
    }

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Validates a transaction and returns a {@link ValidationResult}.
     * Never throws — errors are encoded in the result.
     */
    public ValidationResult validate(Transaction tx) {
        if (tx == null) {
            return ValidationResult.reject(TxErrorCode.MALFORMED_TRANSACTION, "transaction is null");
        }

        // 1. Structural checks
        ValidationResult structural = checkStructure(tx);
        if (!structural.isValid()) return structural;

        // 2. txId integrity (re-compute and compare)
        ValidationResult txIdCheck = checkTxId(tx);
        if (!txIdCheck.isValid()) return txIdCheck;

        // 3. Cryptographic: signature over canonical bytes
        ValidationResult sigCheck = checkSignature(tx);
        if (!sigCheck.isValid()) return sigCheck;

        // 4. State checks (nonce + balance) — only if stateView is available
        if (stateView != null) {
            ValidationResult stateCheck = checkState(tx);
            if (!stateCheck.isValid()) return stateCheck;
        }

        return ValidationResult.ok();
    }

    // -------------------------------------------------------------------------
    // Individual checks
    // -------------------------------------------------------------------------

    private ValidationResult checkStructure(Transaction tx) {
        if (tx.getFrom() == null || tx.getFrom().length() != 40) {
            return ValidationResult.reject(TxErrorCode.MALFORMED_TRANSACTION,
                    "from address must be 40 hex chars");
        }
        if (tx.getTo() != null && tx.getTo().length() != 40) {
            return ValidationResult.reject(TxErrorCode.MALFORMED_TRANSACTION,
                    "to address must be 40 hex chars or null");
        }
        if (tx.getGasLimit() <= 0) {
            return ValidationResult.reject(TxErrorCode.INVALID_GAS_LIMIT,
                    "gasLimit must be > 0");
        }
        if (tx.getGasPrice() <= 0) {
            return ValidationResult.reject(TxErrorCode.INVALID_GAS_PRICE,
                    "gasPrice must be > 0 (minimum 1 DepCoin per gas unit)");
        }
        if (tx.getValue() < 0) {
            return ValidationResult.reject(TxErrorCode.MALFORMED_TRANSACTION,
                    "value must be >= 0");
        }
        if (tx.getNonce() < 0) {
            return ValidationResult.reject(TxErrorCode.MALFORMED_TRANSACTION,
                    "nonce must be >= 0");
        }
        if (tx.getSignature() == null || tx.getSignature().length == 0) {
            return ValidationResult.reject(TxErrorCode.INVALID_SIGNATURE,
                    "missing signature");
        }
        return ValidationResult.ok();
    }

    private ValidationResult checkTxId(Transaction tx) {
        if (tx.getTxId() == null) {
            return ValidationResult.reject(TxErrorCode.MALFORMED_TRANSACTION, "txId is null");
        }
        String expected = TransactionCodec.computeTxId(tx);
        if (!expected.equals(tx.getTxId())) {
            return ValidationResult.reject(TxErrorCode.MALFORMED_TRANSACTION,
                    "txId mismatch: declared=" + tx.getTxId() + " computed=" + expected);
        }
        return ValidationResult.ok();
    }

    private ValidationResult checkSignature(Transaction tx) {
        PublicKey pubKey = publicKeyForAddress.apply(tx.getFrom());
        if (pubKey == null) {
            return ValidationResult.reject(TxErrorCode.INVALID_SIGNATURE,
                    "no public key registered for address: " + tx.getFrom());
        }
        byte[] canonical = TransactionCodec.canonicalBytes(tx);
        boolean valid = crypto.verify(canonical, tx.getSignature(), pubKey);
        if (!valid) {
            return ValidationResult.reject(TxErrorCode.INVALID_SIGNATURE,
                    "signature verification failed for: " + tx.getFrom());
        }
        return ValidationResult.ok();
    }

    private ValidationResult checkState(Transaction tx) {
        // Nonce check
        long expectedNonce = stateView.getNextNonce(tx.getFrom());
        if (tx.getNonce() != expectedNonce) {
            return ValidationResult.reject(TxErrorCode.NONCE_MISMATCH,
                    "expected nonce " + expectedNonce + " but got " + tx.getNonce()
                    + " for address " + tx.getFrom());
        }

        // Balance check: must cover max fee + value transfer
        long required = tx.maxFee() + tx.getValue();
        long balance  = stateView.getDepCoinBalance(tx.getFrom());
        if (balance < required) {
            return ValidationResult.reject(TxErrorCode.INSUFFICIENT_BALANCE,
                    "balance " + balance + " < required " + required
                    + " (maxFee=" + tx.maxFee() + " + value=" + tx.getValue() + ")");
        }

        return ValidationResult.ok();
    }

    // -------------------------------------------------------------------------
    // Result type
    // -------------------------------------------------------------------------

    /**
     * Outcome of a validation: either valid ({@link #isValid()} == true) or
     * a rejection with an error code and human-readable reason.
     */
    public static final class ValidationResult {

        private final boolean      valid;
        private final TxErrorCode  errorCode;
        private final String       reason;

        private ValidationResult(boolean valid, TxErrorCode errorCode, String reason) {
            this.valid     = valid;
            this.errorCode = errorCode;
            this.reason    = reason;
        }

        public static ValidationResult ok() {
            return new ValidationResult(true, TxErrorCode.NONE, "");
        }

        public static ValidationResult reject(TxErrorCode code, String reason) {
            return new ValidationResult(false, code, reason);
        }

        public boolean     isValid()    { return valid; }
        public TxErrorCode getError()   { return errorCode; }
        public String      getReason()  { return reason; }

        @Override
        public String toString() {
            return valid ? "OK" : "REJECTED[" + errorCode + "]: " + reason;
        }
    }
}
