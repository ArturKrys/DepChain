package depchain.tx;

/**
 * Standardised error codes for transaction rejection.
 *
 * Agreed across client and server so both sides interpret rejections identically.
 * NONE is used when status is COMMITTED (no error).
 */
public enum TxErrorCode {

    /** No error — transaction was committed successfully. */
    NONE,

    /** The transaction signature does not match the declared sender. */
    INVALID_SIGNATURE,

    /** The nonce in the transaction does not match the account's expected nonce. */
    NONCE_MISMATCH,

    /** The sender's DepCoin balance is below gas_price * gas_limit. */
    INSUFFICIENT_BALANCE,

    /** gas_limit is zero or negative. */
    INVALID_GAS_LIMIT,

    /** gas_price is zero or negative; minimum accepted value is 1 DepCoin per gas unit. */
    INVALID_GAS_PRICE,

    /** The transaction payload is malformed (missing fields, bad encoding, etc.). */
    MALFORMED_TRANSACTION,

    /** EVM execution reverted or threw an exception. Gas is still consumed. */
    EXECUTION_FAILED,

    /** The transaction was already seen (duplicate txId / replay). */
    DUPLICATE_TRANSACTION,

    /** Destination address is invalid or cannot receive a call. */
    INVALID_RECIPIENT,
}
