package depchain.blockchain;

import depchain.crypto.JavaCryptoProvider;
import depchain.tx.Transaction;
import depchain.tx.TransactionCodec;
import depchain.tx.TransactionReceipt;
import depchain.tx.TransactionSigner;
import depchain.tx.TransactionValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Multi-transaction blocks: fee ordering in {@link Mempool#buildBlock} matches committed
 * block order under {@link EvmBlockchainService#onDecide(String)}.
 */
class EvmBlockchainServiceMultiTxBlockTest {

    @Test
    void singleDecidedBlock_containsTwoTxs_orderedByMempoolFeeRule(@TempDir Path tempDir) throws Exception {
        JavaCryptoProvider crypto = new JavaCryptoProvider();
        TransactionSigner signer = new TransactionSigner(crypto);
        BlockStore store = new BlockStore(tempDir.resolve("blocks"));
        EvmBlockchainService service = new EvmBlockchainService(store);

        KeyPair aliceKeys = JavaCryptoProvider.generateKeyPair();
        KeyPair bobKeys = JavaCryptoProvider.generateKeyPair();
        String alice = GenesisLoader.deriveAddress(aliceKeys.getPublic());
        String bob = GenesisLoader.deriveAddress(bobKeys.getPublic());
        String ist = "1111111111111111111111111111111111111111";

        GenesisState genesis = new GenesisState(
                0L,
                1700000000000L,
                BlockRecord.GENESIS_PREV_HASH,
                ist,
                List.of(
                        new GenesisState.AccountEntry(alice, 10_000_000L, "alice"),
                        new GenesisState.AccountEntry(bob, 10_000_000L, "bob")
                ),
                List.of(
                        new GenesisState.IstCoinBalanceEntry(alice, 1000L),
                        new GenesisState.IstCoinBalanceEntry(bob, 1000L)
                ),
                Map.of("0", alice, "1", bob)
        );
        service.initFromGenesis(genesis);

        Map<String, PublicKey> keys = Map.of(alice, aliceKeys.getPublic(), bob, bobKeys.getPublic());
        service.setValidator(new TransactionValidator(crypto, keys::get, service));

        // Bob sends with higher gasPrice — should appear before Alice when both are chain heads (nonce 0).
        Transaction lowFee = signer.signTransfer(
                alice, bob, 1L, 0L, 1L, 21_000L, aliceKeys.getPrivate());
        Transaction highFee = signer.signTransfer(
                bob, alice, 2L, 0L, 100L, 21_000L, bobKeys.getPrivate());

        assertNull(service.submitTransaction(lowFee));
        assertNull(service.submitTransaction(highFee));

        List<Transaction> batch = List.of(highFee, lowFee);
        service.onDecide(TransactionCodec.buildSubmitBlockMessage(batch));

        assertEquals(1L, service.getBlockHeight());
        BlockRecord block = service.getBlocks().get(0);
        assertEquals(2, block.size());
        assertEquals(highFee.getTxId(), block.getTransactions().get(0).getTxId(),
                "higher gasPrice tx must execute first in the block");
        assertEquals(lowFee.getTxId(), block.getTransactions().get(1).getTxId());

        assertNotNull(service.getReceipt(highFee.getTxId()));
        assertNotNull(service.getReceipt(lowFee.getTxId()));
        assertTrue(service.getReceipt(highFee.getTxId()).isCommitted());
        assertTrue(service.getReceipt(lowFee.getTxId()).isCommitted());
    }
}
