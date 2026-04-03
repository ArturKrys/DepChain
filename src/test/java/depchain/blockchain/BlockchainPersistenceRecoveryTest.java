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
 * Persisted block chain: hash linkage on disk and node restart via {@link EvmBlockchainService}
 * recovery (reload snapshots from {@link BlockStore}).
 */
class BlockchainPersistenceRecoveryTest {

    private static GenesisState testGenesis(String alice, String bob, String ist) {
        return new GenesisState(
                0L,
                1700000000000L,
                BlockRecord.GENESIS_PREV_HASH,
                ist,
                List.of(
                        new GenesisState.AccountEntry(alice, 8_000_000L, "alice"),
                        new GenesisState.AccountEntry(bob, 2_000_000L, "bob")
                ),
                List.of(
                        new GenesisState.IstCoinBalanceEntry(alice, 50_000L),
                        new GenesisState.IstCoinBalanceEntry(bob, 40_000L)
                ),
                Map.of("0", alice, "1", bob)
        );
    }

    @Test
    void persistedBlocks_formLinkedChain_onDisk(@TempDir Path dir) throws Exception {
        Path blocksPath = dir.resolve("chain");
        BlockStore store = new BlockStore(blocksPath);

        JavaCryptoProvider crypto = new JavaCryptoProvider();
        TransactionSigner signer = new TransactionSigner(crypto);
        KeyPair aliceKeys = JavaCryptoProvider.generateKeyPair();
        KeyPair bobKeys = JavaCryptoProvider.generateKeyPair();
        String alice = GenesisLoader.deriveAddress(aliceKeys.getPublic());
        String bob = GenesisLoader.deriveAddress(bobKeys.getPublic());
        String ist = "1111111111111111111111111111111111111111";
        GenesisState genesis = testGenesis(alice, bob, ist);

        EvmBlockchainService s1 = new EvmBlockchainService(store);
        s1.initFromGenesis(genesis);
        Map<String, PublicKey> keys = Map.of(alice, aliceKeys.getPublic(), bob, bobKeys.getPublic());
        s1.setValidator(new TransactionValidator(crypto, keys::get, s1));

        Transaction t1 = signer.signTransfer(alice, bob, 77L, 0L, 1L, 21_000L, aliceKeys.getPrivate());
        assertNull(s1.submitTransaction(t1));
        s1.onDecide(TransactionCodec.buildSubmitMessage(t1));

        Transaction t2 = signer.signTransfer(alice, bob, 3L, 1L, 1L, 21_000L, aliceKeys.getPrivate());
        assertNull(s1.submitTransaction(t2));
        s1.onDecide(TransactionCodec.buildSubmitMessage(t2));

        assertEquals(2L, s1.getBlockHeight());
        List<BlockStore.PersistedBlock> loaded = store.loadAll();
        assertEquals(2, loaded.size());
        assertEquals(BlockRecord.GENESIS_PREV_HASH,
                loaded.get(0).getBlock().getPrevBlockHash());
        assertEquals(loaded.get(0).getBlock().getBlockHash(),
                loaded.get(1).getBlock().getPrevBlockHash());

        long aliceAfter = s1.getDepCoinBalance(alice);
        long bobAfter = s1.getDepCoinBalance(bob);
        long nonceAfter = s1.getNextNonce(alice);
        String lastHash = s1.getLastBlockHash();

        TransactionReceipt r1 = s1.getReceipt(t1.getTxId());
        TransactionReceipt r2 = s1.getReceipt(t2.getTxId());

        EvmBlockchainService s2 = new EvmBlockchainService(store);
        s2.initFromGenesis(genesis);

        assertEquals(2L, s2.getBlockHeight(), "reload must restore committed height");
        assertEquals(lastHash, s2.getLastBlockHash());
        assertEquals(aliceAfter, s2.getDepCoinBalance(alice));
        assertEquals(bobAfter, s2.getDepCoinBalance(bob));
        assertEquals(nonceAfter, s2.getNextNonce(alice));

        assertNotNull(s2.getReceipt(t1.getTxId()));
        assertNotNull(s2.getReceipt(t2.getTxId()));
        assertEquals(r1.getFeePaid(), s2.getReceipt(t1.getTxId()).getFeePaid());
        assertEquals(r2.getStatus(), s2.getReceipt(t2.getTxId()).getStatus());
    }
}
