package depchain.blockchain;

import depchain.crypto.JavaCryptoProvider;
import depchain.tx.Transaction;
import depchain.tx.TransactionCodec;
import depchain.tx.TransactionReceipt;
import depchain.tx.TransactionSigner;
import depchain.tx.TransactionValidator;
import depchain.tx.TxErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ByzantineIntegrationTest {

    private JavaCryptoProvider crypto;
    private TransactionSigner signer;
    private EvmBlockchainService service;

    private KeyPair aliceKeys;
    private KeyPair bobKeys;
    private String alice;
    private String bob;
    private final String istCoinAddress = "1111111111111111111111111111111111111111";

    @BeforeEach
    void setUp() throws Exception {
        crypto = new JavaCryptoProvider();
        signer = new TransactionSigner(crypto);
        service = new EvmBlockchainService();

        aliceKeys = JavaCryptoProvider.generateKeyPair();
        bobKeys   = JavaCryptoProvider.generateKeyPair();
        alice = GenesisLoader.deriveAddress(aliceKeys.getPublic());
        bob   = GenesisLoader.deriveAddress(bobKeys.getPublic());

        // Genesis with funded accounts and IST distribution to Alice.
        GenesisState genesis = new GenesisState(
                0L,
                1700000000000L,
                BlockRecord.GENESIS_PREV_HASH,
                istCoinAddress,
                List.of(
                        new GenesisState.AccountEntry(alice, 5_000_000L, "alice"),
                        new GenesisState.AccountEntry(bob,   1_000_000L, "bob")
                ),
                List.of(
                        new GenesisState.IstCoinBalanceEntry(alice, 10_000L)
                ),
                Map.of(
                        "0", alice,
                        "1", bob
                )
        );
        service.initFromGenesis(genesis);

        Map<String, PublicKey> keyMap = Map.of(
                alice, aliceKeys.getPublic(),
                bob, bobKeys.getPublic()
        );
        service.setValidator(new TransactionValidator(crypto, keyMap::get, service));
    }

    @AfterEach
    void cleanupPersistedBlocks() throws IOException {
        // Tests that call onDecide() may persist blocks to data/blocks.
        Path blocks = Path.of("data/blocks");
        if (Files.exists(blocks)) {
            try (var walk = Files.walk(blocks)) {
                walk.sorted((a, b) -> b.getNameCount() - a.getNameCount())
                        .forEach(p -> {
                            try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                        });
            }
        }
    }

    @Test
    void rejectsUnknownSenderBeforeConsensus() {
        KeyPair mallory = JavaCryptoProvider.generateKeyPair();
        String malloryAddr = GenesisLoader.deriveAddress(mallory.getPublic()); // not in keyMap

        Transaction tx = signer.signTransfer(
                malloryAddr, bob, 10L, 0L, 1L, 21_000L, mallory.getPrivate());
        TransactionReceipt r = service.submitTransaction(tx);

        assertNotNull(r);
        assertEquals(TransactionReceipt.Status.REJECTED, r.getStatus());
        assertEquals(TxErrorCode.INVALID_SIGNATURE, r.getErrorCode());
    }

    @Test
    void rejectsTamperedSignatureBeforeConsensus() {
        Transaction ok = signer.signTransfer(
                alice, bob, 10L, 0L, 1L, 21_000L, aliceKeys.getPrivate());
        byte[] badSig = ok.getSignature().clone();
        badSig[0] ^= (byte) 0xFF;

        Transaction tampered = Transaction.builder()
                .txId(ok.getTxId())
                .from(ok.getFrom())
                .to(ok.getTo())
                .value(ok.getValue())
                .input(ok.getInput())
                .nonce(ok.getNonce())
                .gasPrice(ok.getGasPrice())
                .gasLimit(ok.getGasLimit())
                .signature(badSig)
                .build();

        TransactionReceipt r = service.submitTransaction(tampered);
        assertNotNull(r);
        assertEquals(TransactionReceipt.Status.REJECTED, r.getStatus());
        assertEquals(TxErrorCode.INVALID_SIGNATURE, r.getErrorCode());
    }

    @Test
    void rejectsReplayNonceBeforeConsensus() {
        // current expected nonce is 0; sending nonce 1 must be rejected by validator
        Transaction replay = signer.signTransfer(
                alice, bob, 10L, 1L, 1L, 21_000L, aliceKeys.getPrivate());

        TransactionReceipt r = service.submitTransaction(replay);
        assertNotNull(r);
        assertEquals(TransactionReceipt.Status.REJECTED, r.getStatus());
        assertEquals(TxErrorCode.NONCE_MISMATCH, r.getErrorCode());
    }

    @Test
    void rejectsInsufficientBalanceBeforeConsensus() {
        // absurd maxFee to exceed Alice's balance
        Transaction tooExpensive = signer.signTransfer(
                alice, bob, 0L, 0L, 1_000_000L, 10_000_000L, aliceKeys.getPrivate());

        TransactionReceipt r = service.submitTransaction(tooExpensive);
        assertNotNull(r);
        assertEquals(TransactionReceipt.Status.REJECTED, r.getStatus());
        assertEquals(TxErrorCode.INSUFFICIENT_BALANCE, r.getErrorCode());
    }

    @Test
    void frontrunUnsafeApprovePatternRevertsOnExecution() {
        // 1) Alice approve Bob 1000 (nonce 0)
        Transaction approve1000 = signer.signContractCall(
                alice, istCoinAddress,
                AbiEncoder.encodeApprove(bob, 1_000L).toArrayUnsafe(),
                0L, 1L, 200_000L, aliceKeys.getPrivate());
        assertNull(service.submitTransaction(approve1000));
        service.onDecide(TransactionCodec.buildSubmitMessage(approve1000));
        TransactionReceipt r1 = service.getReceipt(approve1000.getTxId());
        assertNotNull(r1);
        assertTrue(r1.isCommitted(), "first approve should commit");

        // 2) Alice approve Bob 2000 directly (nonce 1) should revert by frontrun-safe rule
        Transaction approve2000 = signer.signContractCall(
                alice, istCoinAddress,
                AbiEncoder.encodeApprove(bob, 2_000L).toArrayUnsafe(),
                1L, 1L, 200_000L, aliceKeys.getPrivate());
        assertNull(service.submitTransaction(approve2000));
        service.onDecide(TransactionCodec.buildSubmitMessage(approve2000));
        TransactionReceipt r2 = service.getReceipt(approve2000.getTxId());
        assertNotNull(r2);
        assertEquals(TransactionReceipt.Status.REJECTED, r2.getStatus());
        assertEquals(TxErrorCode.EXECUTION_FAILED, r2.getErrorCode(),
                "second non-zero approve without reset must revert");
    }
}

