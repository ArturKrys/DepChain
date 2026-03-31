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

class TransactionValidatorEdgeCaseTest {

    private static final class MapStateView implements AccountStateView {
        final Map<String, Long> balances = new HashMap<>();
        final Map<String, Long> nonces = new HashMap<>();
        @Override public long getDepCoinBalance(String address) { return balances.getOrDefault(address, 0L); }
        @Override public long getNextNonce(String address) { return nonces.getOrDefault(address, 0L); }
    }

    private JavaCryptoProvider crypto;
    private KeyPair aliceKeys;
    private String aliceAddress;
    private MapStateView state;
    private TransactionValidator validator;

    @BeforeEach
    void setup() {
        crypto = new JavaCryptoProvider();
        aliceKeys = JavaCryptoProvider.generateKeyPair();
        aliceAddress = GenesisLoader.deriveAddress(aliceKeys.getPublic());
        state = new MapStateView();
        state.balances.put(aliceAddress, 1_000_000L);
        Map<String, PublicKey> keyMap = Map.of(aliceAddress, aliceKeys.getPublic());
        validator = new TransactionValidator(crypto, keyMap::get, state);
    }

    @Test
    void rejectsInvalidRecipientLength() {
        Transaction tx = Transaction.builder()
                .txId("deadbeef")
                .from(aliceAddress)
                .to("abcd") // invalid recipient format
                .value(0L).nonce(0L).gasPrice(1L).gasLimit(21_000L)
                .signature(new byte[]{1})
                .build();

        TransactionValidator.ValidationResult r = validator.validate(tx);
        assertFalse(r.isValid());
        assertEquals(TxErrorCode.MALFORMED_TRANSACTION, r.getError());
    }

    @Test
    void rejectsMissingSignature() {
        String txId = TransactionCodec.computeTxIdFromFields(
                aliceAddress, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                0L, 0L, 1L, 21_000L, new byte[0]);
        Transaction tx = Transaction.builder()
                .txId(txId)
                .from(aliceAddress)
                .to("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
                .value(0L).nonce(0L).gasPrice(1L).gasLimit(21_000L)
                .signature(new byte[0])
                .build();

        TransactionValidator.ValidationResult r = validator.validate(tx);
        assertFalse(r.isValid());
        assertEquals(TxErrorCode.INVALID_SIGNATURE, r.getError());
    }

    @Test
    void rejectsNullTxId() {
        Transaction tx = Transaction.builder()
                .txId(null)
                .from(aliceAddress)
                .to("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
                .value(0L).nonce(0L).gasPrice(1L).gasLimit(21_000L)
                .signature(new byte[]{1, 2})
                .build();

        TransactionValidator.ValidationResult r = validator.validate(tx);
        assertFalse(r.isValid());
        assertEquals(TxErrorCode.MALFORMED_TRANSACTION, r.getError());
    }
}

