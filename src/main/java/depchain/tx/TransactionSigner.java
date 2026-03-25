package depchain.tx;

import depchain.crypto.CryptoProvider;

import java.security.PrivateKey;
import java.util.Objects;

/**
 * Client-side utility: builds and signs a {@link Transaction}.
 *
 * <p>Workflow:
 * <ol>
 *   <li>Compute {@code txId = hex(SHA-256(canonicalBytes))} over all fields except signature.
 *   <li>Sign {@code canonicalBytes} with the sender's private key.
 *   <li>Return the complete, immutable {@link Transaction} ready to send.
 * </ol>
 *
 * <p>The signing order matters: {@code txId} is computed BEFORE signing (because
 * the signature does not cover itself), and the signature covers exactly the same
 * canonical bytes that {@link TransactionCodec#canonicalBytes} produces, ensuring
 * server-side verification with {@link TransactionValidator} succeeds.
 *
 * <h2>Usage</h2>
 * <pre>{@code
 * TransactionSigner signer = new TransactionSigner(cryptoProvider);
 *
 * Transaction tx = signer.sign(
 *     "aabbcc...",          // from address (40 hex)
 *     "ddee11...",          // to address   (40 hex), or null for deploy
 *     0L,                   // value in DepCoin base units
 *     calldataBytes,        // ABI-encoded input, or empty byte array
 *     currentNonce,         // per-account nonce
 *     1L,                   // gasPrice (>= 1)
 *     50_000L,              // gasLimit
 *     senderPrivateKey
 * );
 * }</pre>
 */
public final class TransactionSigner {

    private final CryptoProvider crypto;

    public TransactionSigner(CryptoProvider crypto) {
        this.crypto = Objects.requireNonNull(crypto, "crypto must not be null");
    }

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Builds and signs a transaction.
     *
     * @param from       sender address (40 hex chars, no 0x)
     * @param to         recipient address (40 hex chars), or {@code null} for contract deploy
     * @param value      DepCoin to transfer (>= 0)
     * @param input      calldata or creation bytecode; use {@code new byte[0]} for plain transfer
     * @param nonce      current account nonce (monotonically increasing, starts at 0)
     * @param gasPrice   price per gas unit in DepCoin (must be > 0, minimum 1)
     * @param gasLimit   maximum gas authorised (must be > 0)
     * @param privateKey sender's RSA private key
     * @return fully constructed, signed {@link Transaction}
     */
    public Transaction sign(String from,
                            String to,
                            long value,
                            byte[] input,
                            long nonce,
                            long gasPrice,
                            long gasLimit,
                            PrivateKey privateKey) {

        Objects.requireNonNull(from,       "from must not be null");
        Objects.requireNonNull(privateKey, "privateKey must not be null");

        byte[] safeInput = input != null ? input : new byte[0];

        // Step 1: compute txId over all semantic fields (no signature yet)
        String txId = TransactionCodec.computeTxIdFromFields(
                from, to, value, nonce, gasPrice, gasLimit, safeInput);

        // Step 2: build an unsigned transaction to get canonical bytes
        Transaction unsigned = Transaction.builder()
                .txId(txId)
                .from(from)
                .to(to)
                .value(value)
                .input(safeInput)
                .nonce(nonce)
                .gasPrice(gasPrice)
                .gasLimit(gasLimit)
                .build();

        // Step 3: sign the canonical bytes
        byte[] signature = crypto.sign(TransactionCodec.canonicalBytes(unsigned), privateKey);

        // Step 4: attach signature — txId does not change (signature excluded from hash)
        return Transaction.builder()
                .txId(txId)
                .from(from)
                .to(to)
                .value(value)
                .input(safeInput)
                .nonce(nonce)
                .gasPrice(gasPrice)
                .gasLimit(gasLimit)
                .signature(signature)
                .build();
    }

    // -------------------------------------------------------------------------
    // Convenience overload — plain DepCoin transfer (no calldata)
    // -------------------------------------------------------------------------

    /**
     * Convenience: signs a plain DepCoin transfer (empty input, non-null {@code to}).
     */
    public Transaction signTransfer(String from,
                                    String to,
                                    long value,
                                    long nonce,
                                    long gasPrice,
                                    long gasLimit,
                                    PrivateKey privateKey) {
        return sign(from, to, value, new byte[0], nonce, gasPrice, gasLimit, privateKey);
    }

    // -------------------------------------------------------------------------
    // Convenience overload — smart contract call
    // -------------------------------------------------------------------------

    /**
     * Convenience: signs a smart-contract call (value = 0 is typical for token ops).
     */
    public Transaction signContractCall(String from,
                                        String contractAddress,
                                        byte[] calldata,
                                        long nonce,
                                        long gasPrice,
                                        long gasLimit,
                                        PrivateKey privateKey) {
        return sign(from, contractAddress, 0L, calldata, nonce, gasPrice, gasLimit, privateKey);
    }
}
