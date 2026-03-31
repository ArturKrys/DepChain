package depchain.blockchain;

import depchain.tx.Transaction;
import depchain.tx.TransactionCodec;
import depchain.tx.TransactionReceipt;
import depchain.tx.TxErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BlockStoreTest {

    @TempDir
    Path tempDir;

    private static Transaction sampleTx() {
        String from = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String to   = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        String txId = TransactionCodec.computeTxIdFromFields(
                from, to, 10L, 0L, 1L, 21_000L, new byte[0]);
        return Transaction.builder()
                .txId(txId).from(from).to(to).value(10L)
                .nonce(0L).gasPrice(1L).gasLimit(21_000L)
                .signature(new byte[]{1, 2, 3})
                .build();
    }

    @Test
    void loadAllReturnsEmptyWhenDirectoryDoesNotExist() throws IOException {
        BlockStore store = new BlockStore(tempDir.resolve("missing-blocks-dir"));
        assertTrue(store.loadAll().isEmpty());
    }

    @Test
    void persistAndLoadRoundTripPreservesBlockAndState() throws IOException {
        BlockStore store = new BlockStore(tempDir.resolve("blocks"));
        Transaction tx = sampleTx();
        TransactionReceipt receipt = TransactionReceipt.committed(
                tx.getTxId(), 21_000L, 1L, 1L, "abc123", new byte[]{9, 8});

        BlockRecord block = BlockRecord.builder()
                .height(1L)
                .prevBlockHash(BlockRecord.GENESIS_PREV_HASH)
                .blockHash("abc123")
                .timestamp(123456789L)
                .addTransaction(tx)
                .addReceipt(receipt)
                .build();

        Map<String, WorldStateManager.AccountSnapshot> snapshot = Map.of(
                tx.getFrom(), new WorldStateManager.AccountSnapshot(1000L, 1L),
                tx.getTo(), new WorldStateManager.AccountSnapshot(500L, 0L)
        );

        store.persist(block, snapshot);
        List<BlockStore.PersistedBlock> loaded = store.loadAll();
        assertEquals(1, loaded.size());

        BlockStore.PersistedBlock pb = loaded.get(0);
        assertEquals(1L, pb.getBlock().getHeight());
        assertEquals("abc123", pb.getBlock().getBlockHash());
        assertEquals(1, pb.getBlock().getTransactions().size());
        assertEquals(tx.getTxId(), pb.getBlock().getTransactions().get(0).getTxId());
        assertEquals(TxErrorCode.NONE, pb.getBlock().getReceipts().get(0).getErrorCode());
        assertEquals(2, pb.getState().size());
        assertEquals(1000L, pb.getState().get(tx.getFrom()).balance);
        assertEquals(1L, pb.getState().get(tx.getFrom()).nonce);
    }

    @Test
    void loadAllThrowsOnMalformedBlockFile() throws IOException {
        Path blocks = tempDir.resolve("blocks");
        Files.createDirectories(blocks);
        Path malformed = blocks.resolve("block-0000000001.json");
        // Missing required tx fields (e.g. txId/from/...) -> parsing should fail.
        Files.writeString(malformed, """
            {
              "block_hash":"x",
              "previous_block_hash":"y",
              "height":1,
              "timestamp":1,
              "transactions":[{}],
              "receipts":[],
              "state":{}
            }
            """);

        BlockStore store = new BlockStore(blocks);
        assertThrows(Exception.class, store::loadAll);
    }
}

