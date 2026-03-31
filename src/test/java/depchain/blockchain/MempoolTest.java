package depchain.blockchain;

import depchain.tx.AccountStateView;
import depchain.tx.Transaction;
import depchain.tx.TransactionCodec;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MempoolTest {

    private static final String ALICE = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String BOB   = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String CAROL = "cccccccccccccccccccccccccccccccccccccccc";

    private static final class MapStateView implements AccountStateView {
        private final Map<String, Long> nonces = new HashMap<>();
        @Override public long getDepCoinBalance(String address) { return Long.MAX_VALUE; }
        @Override public long getNextNonce(String address) { return nonces.getOrDefault(address, 0L); }
    }

    private static Transaction tx(String from, String to, long nonce, long gasPrice) {
        String txId = TransactionCodec.computeTxIdFromFields(
                from, to, 0L, nonce, gasPrice, 21_000L, new byte[0]);
        return Transaction.builder()
                .txId(txId)
                .from(from)
                .to(to)
                .value(0L)
                .nonce(nonce)
                .gasPrice(gasPrice)
                .gasLimit(21_000L)
                .signature(new byte[]{1})
                .build();
    }

    @Test
    void submitRejectsDuplicateTxId() {
        Mempool mp = new Mempool();
        Transaction t = tx(ALICE, BOB, 0L, 1L);
        assertTrue(mp.submit(t));
        assertFalse(mp.submit(t), "same txId must be rejected");
        assertEquals(1, mp.size());
    }

    @Test
    void buildBlockOrdersByGasPriceAcrossAccounts() {
        Mempool mp = new Mempool();
        MapStateView state = new MapStateView();
        state.nonces.put(ALICE, 0L);
        state.nonces.put(BOB, 0L);

        Transaction low  = tx(ALICE, CAROL, 0L, 1L);
        Transaction high = tx(BOB, CAROL, 0L, 10L);
        mp.submit(low);
        mp.submit(high);

        List<Transaction> block = mp.buildBlock(10, state);
        assertEquals(2, block.size());
        assertEquals(high.getTxId(), block.get(0).getTxId(), "highest gasPrice first");
        assertEquals(low.getTxId(), block.get(1).getTxId());
    }

    @Test
    void buildBlockRespectsPerAccountNonceChain() {
        Mempool mp = new Mempool();
        MapStateView state = new MapStateView();
        state.nonces.put(ALICE, 0L);

        Transaction n0 = tx(ALICE, BOB, 0L, 5L);
        Transaction n2 = tx(ALICE, BOB, 2L, 50L); // gap at nonce 1 should block this
        mp.submit(n0);
        mp.submit(n2);

        List<Transaction> block = mp.buildBlock(10, state);
        assertEquals(1, block.size());
        assertEquals(n0.getTxId(), block.get(0).getTxId());
    }

    @Test
    void pruneStaleRemovesLowerNonces() {
        Mempool mp = new Mempool();
        MapStateView state = new MapStateView();
        state.nonces.put(ALICE, 2L);

        Transaction n0 = tx(ALICE, BOB, 0L, 1L);
        Transaction n1 = tx(ALICE, BOB, 1L, 1L);
        Transaction n2 = tx(ALICE, BOB, 2L, 1L);
        mp.submit(n0);
        mp.submit(n1);
        mp.submit(n2);

        mp.pruneStale(state);
        assertFalse(mp.contains(n0.getTxId()));
        assertFalse(mp.contains(n1.getTxId()));
        assertTrue(mp.contains(n2.getTxId()));
        assertEquals(1, mp.size());
    }
}

