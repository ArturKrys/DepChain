package depchain.blockchain;

import depchain.crypto.JavaCryptoProvider;
import depchain.tx.Transaction;
import depchain.tx.TransactionCodec;
import depchain.tx.TransactionReceipt;
import depchain.tx.TransactionSigner;
import depchain.tx.TransactionValidator;
import depchain.tx.TxErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Receipt fee rule: {@code feePaid == gasPrice * gasUsed} where {@code gasUsed} is capped by
 * {@code gasLimit} (see {@link EvmBlockchainService} execution path).
 */
class EvmBlockchainServiceGasFeeTest {

    private JavaCryptoProvider crypto;
    private TransactionSigner signer;
    private EvmBlockchainService service;

    private KeyPair aliceKeys;
    private KeyPair bobKeys;
    private String alice;
    private String bob;
    private final String istCoinAddress = "1111111111111111111111111111111111111111";

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        crypto = new JavaCryptoProvider();
        signer = new TransactionSigner(crypto);
        service = new EvmBlockchainService(new BlockStore(tempDir.resolve("blocks")));

        aliceKeys = JavaCryptoProvider.generateKeyPair();
        bobKeys = JavaCryptoProvider.generateKeyPair();
        alice = GenesisLoader.deriveAddress(aliceKeys.getPublic());
        bob = GenesisLoader.deriveAddress(bobKeys.getPublic());

        GenesisState genesis = new GenesisState(
                0L,
                1700000000000L,
                BlockRecord.GENESIS_PREV_HASH,
                istCoinAddress,
                List.of(
                        new GenesisState.AccountEntry(alice, 5_000_000L, "alice"),
                        new GenesisState.AccountEntry(bob, 1_000_000L, "bob")
                ),
                List.of(new GenesisState.IstCoinBalanceEntry(alice, 10_000L)),
                Map.of("0", alice, "1", bob)
        );
        service.initFromGenesis(genesis);

        Map<String, PublicKey> keyMap = Map.of(alice, aliceKeys.getPublic(), bob, bobKeys.getPublic());
        service.setValidator(new TransactionValidator(crypto, keyMap::get, service));
    }

    @Test
    void committedNativeTransfer_chargesExactly_gasPriceTimesGasUsed() {
        long gasPrice = 13L;
        Transaction tx = signer.signTransfer(
                alice, bob, 100L, 0L, gasPrice, 21_000L, aliceKeys.getPrivate());
        assertNull(service.submitTransaction(tx));
        service.onDecide(TransactionCodec.buildSubmitMessage(tx));

        TransactionReceipt r = service.getReceipt(tx.getTxId());
        assertNotNull(r);
        assertEquals(TransactionReceipt.Status.COMMITTED, r.getStatus());
        assertEquals(21_000L, r.getGasUsed());
        assertEquals(gasPrice * 21_000L, r.getFeePaid());

        long minRequired = 100L + gasPrice * 21_000L;
        assertTrue(5_000_000L >= minRequired);
    }

    @Test
    void executionFailure_stillChargesGas_feeEquals_gasPriceTimesMinUsedAndLimit() {
        Transaction approve1000 = signer.signContractCall(
                alice, istCoinAddress,
                AbiEncoder.encodeApprove(bob, 1_000L).toArrayUnsafe(),
                0L, 3L, 400_000L, aliceKeys.getPrivate());
        assertNull(service.submitTransaction(approve1000));
        service.onDecide(TransactionCodec.buildSubmitMessage(approve1000));

        Transaction approve2000 = signer.signContractCall(
                alice, istCoinAddress,
                AbiEncoder.encodeApprove(bob, 2_000L).toArrayUnsafe(),
                1L, 3L, 400_000L, aliceKeys.getPrivate());
        assertNull(service.submitTransaction(approve2000));
        service.onDecide(TransactionCodec.buildSubmitMessage(approve2000));

        TransactionReceipt ok = service.getReceipt(approve1000.getTxId());
        TransactionReceipt fail = service.getReceipt(approve2000.getTxId());
        assertNotNull(ok);
        assertNotNull(fail);
        assertTrue(ok.isCommitted());
        assertEquals(TransactionReceipt.Status.REJECTED, fail.getStatus());
        assertEquals(TxErrorCode.EXECUTION_FAILED, fail.getErrorCode());

        assertTrue(fail.getGasUsed() > 0, "failed execution must record gas consumed");
        assertTrue(fail.getGasUsed() <= approve2000.getGasLimit());
        assertEquals(3L * fail.getGasUsed(), fail.getFeePaid());

        assertEquals(3L * ok.getGasUsed(), ok.getFeePaid());
    }

    @Test
    void gasUsed_cappedAtGasLimit_whenEvMReportsHigher() {
        long gasPrice = 2L;
        long gasLimit = 12_000L;
        Transaction starved = signer.signContractCall(
                alice, istCoinAddress,
                AbiEncoder.encodeApprove(bob, 500L).toArrayUnsafe(),
                0L, gasPrice, gasLimit, aliceKeys.getPrivate());
        assertNull(service.submitTransaction(starved));
        service.onDecide(TransactionCodec.buildSubmitMessage(starved));

        TransactionReceipt r = service.getReceipt(starved.getTxId());
        assertNotNull(r);
        assertEquals(TransactionReceipt.Status.REJECTED, r.getStatus());
        assertEquals(gasLimit, r.getGasUsed(),
                "accounting must cap billed gas at gasLimit when execution exceeds it");
        assertEquals(gasPrice * gasLimit, r.getFeePaid());
    }
}
