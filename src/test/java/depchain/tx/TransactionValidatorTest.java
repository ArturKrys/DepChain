package depchain.tx;

import depchain.blockchain.GenesisLoader;
import depchain.crypto.JavaCryptoProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.PublicKey;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests TransactionValidator: structural, txId-integrity, cryptographic,
 * and state (nonce + balance) layers.
 */
class TransactionValidatorTest {

    // -------------------------------------------------------------------------
    // Fixtures
    // -------------------------------------------------------------------------

    private JavaCryptoProvider crypto;
    private KeyPair             aliceKeys;
    private String              aliceAddress;

    /** Minimal in-memory AccountStateView: map address → {balance, nonce} */
    private static final class MapStateView implements AccountStateView {
        final Map<String, Long> balances = new HashMap<>();
        final Map<String, Long> nonces   = new HashMap<>();

        @Override public long getDepCoinBalance(String address) { return balances.getOrDefault(address, 0L); }
        @Override public long getNextNonce(String address)      { return nonces.getOrDefault(address, 0L); }
    }

    private MapStateView        state;
    private TransactionSigner   signer;
    private TransactionValidator validator;

    @BeforeEach
    void setUp() {
        crypto       = new JavaCryptoProvider();
        aliceKeys    = JavaCryptoProvider.generateKeyPair();
        aliceAddress = GenesisLoader.deriveAddress(aliceKeys.getPublic());

        state  = new MapStateView();
        signer = new TransactionSigner(crypto);

        Map<String, PublicKey> keyMap = Map.of(aliceAddress, aliceKeys.getPublic());
        validator = new TransactionValidator(crypto, keyMap::get, state);
    }

    // -------------------------------------------------------------------------
    // Happy path
    // -------------------------------------------------------------------------

    @Test
    void validTransferIsAccepted() {
        state.balances.put(aliceAddress, 1_000_000L);

        Transaction tx = signer.signTransfer(
                aliceAddress, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                100L, 0L, 1L, 21_000L, aliceKeys.getPrivate());

        TransactionValidator.ValidationResult result = validator.validate(tx);
        assertTrue(result.isValid(), "Valid signed transfer must pass: " + result);
    }

    @Test
    void validZeroValueTransferIsAccepted() {
        state.balances.put(aliceAddress, 100_000L);

        Transaction tx = signer.signTransfer(
                aliceAddress, "cccccccccccccccccccccccccccccccccccccccc",
                0L, 0L, 1L, 21_000L, aliceKeys.getPrivate());

        assertTrue(validator.validate(tx).isValid());
    }

    // -------------------------------------------------------------------------
    // Structural checks
    // -------------------------------------------------------------------------

    @Test
    void rejectsMissingFrom() {
        // Build manually — cannot use signer without a proper from
        Transaction tx = Transaction.builder()
                .txId("x").from("aabb").to("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
                .value(0).nonce(0).gasPrice(1).gasLimit(21_000)
                .build();
        var r = validator.validate(tx);
        assertFalse(r.isValid());
        assertEquals(TxErrorCode.MALFORMED_TRANSACTION, r.getError());
    }

    @Test
    void rejectsZeroGasPrice() {
        // gasPrice must be > 0; builder rejects it
        assertThrows(IllegalArgumentException.class, () ->
                Transaction.builder()
                        .txId("x").from(aliceAddress).to("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
                        .value(0).nonce(0).gasPrice(0).gasLimit(21_000)
                        .build());
    }

    @Test
    void rejectsZeroGasLimit() {
        assertThrows(IllegalArgumentException.class, () ->
                Transaction.builder()
                        .txId("x").from(aliceAddress)
                        .value(0).nonce(0).gasPrice(1).gasLimit(0)
                        .build());
    }

    @Test
    void rejectsNegativeValue() {
        assertThrows(IllegalArgumentException.class, () ->
                Transaction.builder()
                        .txId("x").from(aliceAddress).to("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
                        .value(-1).nonce(0).gasPrice(1).gasLimit(21_000)
                        .build());
    }

    // -------------------------------------------------------------------------
    // Signature checks
    // -------------------------------------------------------------------------

    @Test
    void rejectsTamperedSignature() {
        state.balances.put(aliceAddress, 1_000_000L);

        Transaction signed = signer.signTransfer(
                aliceAddress, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                100L, 0L, 1L, 21_000L, aliceKeys.getPrivate());

        // Flip first byte of signature
        byte[] badSig = signed.getSignature().clone();
        badSig[0] ^= 0xFF;

        Transaction tampered = Transaction.builder()
                .txId(signed.getTxId()).from(signed.getFrom()).to(signed.getTo())
                .value(signed.getValue()).nonce(signed.getNonce())
                .gasPrice(signed.getGasPrice()).gasLimit(signed.getGasLimit())
                .signature(badSig).build();

        var r = validator.validate(tampered);
        assertFalse(r.isValid());
        assertEquals(TxErrorCode.INVALID_SIGNATURE, r.getError());
    }

    @Test
    void rejectsUnknownSender() {
        // Bob has a key but no entry in the keyMap
        KeyPair bob    = JavaCryptoProvider.generateKeyPair();
        String  bobAddr = GenesisLoader.deriveAddress(bob.getPublic());
        state.balances.put(bobAddr, 1_000_000L);

        Transaction tx = signer.signTransfer(
                bobAddr, aliceAddress, 100L, 0L, 1L, 21_000L, bob.getPrivate());

        var r = validator.validate(tx);
        assertFalse(r.isValid());
        assertEquals(TxErrorCode.INVALID_SIGNATURE, r.getError(),
                "Unknown sender has no registered public key → INVALID_SIGNATURE");
    }

    @Test
    void rejectsWrongKeyForAddress() {
        // Sign with another key but claim to be alice
        KeyPair impostor = JavaCryptoProvider.generateKeyPair();
        state.balances.put(aliceAddress, 1_000_000L);

        Transaction base = signer.signTransfer(
                aliceAddress, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                100L, 0L, 1L, 21_000L, aliceKeys.getPrivate());

        // Rebuild with signature from impostor's key (wrong key for address)
        byte[] badSig = crypto.sign(TransactionCodec.canonicalBytes(base), impostor.getPrivate());
        Transaction tx = Transaction.builder()
                .txId(base.getTxId()).from(base.getFrom()).to(base.getTo())
                .value(base.getValue()).nonce(base.getNonce())
                .gasPrice(base.getGasPrice()).gasLimit(base.getGasLimit())
                .signature(badSig).build();

        var r = validator.validate(tx);
        assertFalse(r.isValid());
        assertEquals(TxErrorCode.INVALID_SIGNATURE, r.getError());
    }

    // -------------------------------------------------------------------------
    // txId integrity check
    // -------------------------------------------------------------------------

    @Test
    void rejectsTamperedTxId() {
        state.balances.put(aliceAddress, 1_000_000L);

        Transaction signed = signer.signTransfer(
                aliceAddress, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                100L, 0L, 1L, 21_000L, aliceKeys.getPrivate());

        // Replace txId with garbage (but keep valid signature)
        Transaction tx = Transaction.builder()
                .txId("0000000000000000000000000000000000000000000000000000000000000000")
                .from(signed.getFrom()).to(signed.getTo())
                .value(signed.getValue()).nonce(signed.getNonce())
                .gasPrice(signed.getGasPrice()).gasLimit(signed.getGasLimit())
                .signature(signed.getSignature()).build();

        var r = validator.validate(tx);
        assertFalse(r.isValid());
        assertEquals(TxErrorCode.MALFORMED_TRANSACTION, r.getError(),
                "Tampered txId must be caught by txId integrity check");
    }

    // -------------------------------------------------------------------------
    // State checks
    // -------------------------------------------------------------------------

    @Test
    void rejectsNonceMismatch() {
        state.balances.put(aliceAddress, 1_000_000L);
        state.nonces.put(aliceAddress, 3L); // next expected nonce is 3

        // Sign with nonce=0 — wrong
        Transaction tx = signer.signTransfer(
                aliceAddress, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                100L, 0L, 1L, 21_000L, aliceKeys.getPrivate());

        var r = validator.validate(tx);
        assertFalse(r.isValid());
        assertEquals(TxErrorCode.NONCE_MISMATCH, r.getError());
    }

    @Test
    void acceptsCorrectNonce() {
        state.balances.put(aliceAddress, 1_000_000L);
        state.nonces.put(aliceAddress, 2L);

        Transaction tx = signer.sign(
                aliceAddress, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                100L, new byte[0], 2L, 1L, 21_000L, aliceKeys.getPrivate());

        assertTrue(validator.validate(tx).isValid());
    }

    @Test
    void rejectsInsufficientBalance() {
        // Alice has only 5 DepCoin but needs maxFee(=21000) + value(=100)
        state.balances.put(aliceAddress, 5L);

        Transaction tx = signer.signTransfer(
                aliceAddress, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                100L, 0L, 1L, 21_000L, aliceKeys.getPrivate());

        var r = validator.validate(tx);
        assertFalse(r.isValid());
        assertEquals(TxErrorCode.INSUFFICIENT_BALANCE, r.getError());
    }

    @Test
    void acceptsBalanceExactlyEqualToMaxFee() {
        long gasPrice = 1L;
        long gasLimit = 21_000L;
        long value    = 0L;
        long exact    = gasPrice * gasLimit + value;

        state.balances.put(aliceAddress, exact);

        Transaction tx = signer.signTransfer(
                aliceAddress, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                value, 0L, gasPrice, gasLimit, aliceKeys.getPrivate());

        assertTrue(validator.validate(tx).isValid(),
                "Balance exactly equal to maxFee should be accepted");
    }

    // -------------------------------------------------------------------------
    // Null / skipped state
    // -------------------------------------------------------------------------

    @Test
    void skipsStateChecksWhenStateViewIsNull() {
        // Validator without a state view — only structural + signature checks
        Map<String, PublicKey> keyMap = Map.of(aliceAddress, aliceKeys.getPublic());
        TransactionValidator noState = new TransactionValidator(crypto, keyMap::get, null);

        // Alice has no balance entry — state validator would reject; no-state validator must pass
        Transaction tx = signer.signTransfer(
                aliceAddress, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                999_999_999L, 0L, 1L, 21_000L, aliceKeys.getPrivate());

        assertTrue(noState.validate(tx).isValid(),
                "No state view → state checks skipped, must pass structural+signature");
    }
}
