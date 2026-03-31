package depchain.blockchain;

import depchain.tx.AccountStateView;
import depchain.tx.Transaction;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe transaction mempool with greedy block-building.
 *
 * <h2>Ordering semantics</h2>
 * <ul>
 *   <li>Higher {@code gasPrice} transactions are preferred (greedy incentive).
 *   <li>Within the same account, nonces are strictly ordered: nonce {@code N+1} is
 *       only eligible after nonce {@code N} has been included in a block.
 *   <li>{@code txId} breaks ties deterministically.
 * </ul>
 *
 * <h2>Block building</h2>
 * {@link #buildBlock(int, AccountStateView)} runs a single-pass greedy selection:
 * it uses a virtual nonce map so it can include multiple transactions from the same
 * account in one block as long as they form a consecutive nonce sequence.
 */
public final class Mempool {

    /** Default maximum transactions per block. */
    public static final int DEFAULT_MAX_BLOCK_TXS = 100;

    // -------------------------------------------------------------------------
    // State
    // -------------------------------------------------------------------------

    /**
     * Per-account ordered map: nonce → Transaction.
     * Guarded by {@code this}.
     */
    private final Map<String, TreeMap<Long, Transaction>> perAccount = new HashMap<>();

    /** Fast txId existence check. Guarded by {@code this}. */
    private final Set<String> pendingTxIds = ConcurrentHashMap.newKeySet();

    // -------------------------------------------------------------------------
    // Submit
    // -------------------------------------------------------------------------

    /**
     * Adds a transaction to the mempool.
     *
     * @param tx validated transaction (caller is responsible for validation)
     * @return {@code true} if added; {@code false} if the txId was already present
     */
    public synchronized boolean submit(Transaction tx) {
        if (pendingTxIds.contains(tx.getTxId())) return false;
        perAccount
                .computeIfAbsent(tx.getFrom(), k -> new TreeMap<>())
                .put(tx.getNonce(), tx);
        pendingTxIds.add(tx.getTxId());
        return true;
    }

    // -------------------------------------------------------------------------
    // Block building
    // -------------------------------------------------------------------------

    /**
     * Builds an ordered list of up to {@code maxTx} transactions to include in the next block.
     *
     * <p>Algorithm:
     * <ol>
     *   <li>For each account with pending txs, check whether the tx at the expected nonce
     *       ({@code state.getNextNonce(from)}) is present — this is the "chain head".
     *   <li>Collect all chain heads into a priority queue ordered by {@code gasPrice} desc.
     *   <li>Pop the highest-fee chain head, add to block, advance that account's virtual nonce.
     *   <li>If the account has a tx at the next nonce, push it back into the priority queue.
     *   <li>Repeat until {@code maxTx} is reached or the queue is empty.
     * </ol>
     *
     * <p>This correctly handles multiple consecutive txs per account within one block.
     *
     * @param maxTx  maximum number of transactions to include
     * @param state  read-only view of current account nonces (used to find chain heads)
     * @return ordered list of transactions to propose
     */
    public synchronized List<Transaction> buildBlock(int maxTx, AccountStateView state) {
        if (perAccount.isEmpty()) return Collections.emptyList();

        // Heap: highest gasPrice first; tie-break by txId for determinism
        java.util.PriorityQueue<TxChain> heap = new java.util.PriorityQueue<>((a, b) -> {
            int cmp = Long.compare(b.current().getGasPrice(), a.current().getGasPrice());
            return cmp != 0 ? cmp : a.current().getTxId().compareTo(b.current().getTxId());
        });

        for (Map.Entry<String, TreeMap<Long, Transaction>> entry : perAccount.entrySet()) {
            String from = entry.getKey();
            TreeMap<Long, Transaction> txs = entry.getValue();
            long expectedNonce = state.getNextNonce(from);
            Transaction head = txs.get(expectedNonce);
            if (head != null) {
                heap.offer(new TxChain(from, txs, head));
            }
        }

        List<Transaction> block = new ArrayList<>(Math.min(maxTx, heap.size()));
        while (!heap.isEmpty() && block.size() < maxTx) {
            TxChain chain = heap.poll();
            block.add(chain.current());
            if (chain.advance() != null) {
                heap.offer(chain);
            }
        }
        return block;
    }

    /** Convenience overload using the default block size. */
    public List<Transaction> buildBlock(AccountStateView state) {
        return buildBlock(DEFAULT_MAX_BLOCK_TXS, state);
    }

    // -------------------------------------------------------------------------
    // Removal and pruning
    // -------------------------------------------------------------------------

    /**
     * Removes a single transaction by txId (called after it has been executed or rejected).
     */
    public synchronized void remove(String txId) {
        if (!pendingTxIds.remove(txId)) return;
        perAccount.entrySet().removeIf(entry -> {
            entry.getValue().values().removeIf(tx -> tx.getTxId().equals(txId));
            return entry.getValue().isEmpty();
        });
    }

    /**
     * Removes all transactions whose nonce is strictly less than the account's current
     * expected nonce — i.e. transactions that were already executed by a different path
     * or that are now impossible to include.
     *
     * <p>Call after each {@code onDecide}.
     */
    public synchronized void pruneStale(AccountStateView state) {
        perAccount.entrySet().removeIf(entry -> {
            String from = entry.getKey();
            long expectedNonce = state.getNextNonce(from);
            entry.getValue().entrySet().removeIf(e -> {
                boolean stale = e.getKey() < expectedNonce;
                if (stale) pendingTxIds.remove(e.getValue().getTxId());
                return stale;
            });
            return entry.getValue().isEmpty();
        });
    }

    // -------------------------------------------------------------------------
    // Queries
    // -------------------------------------------------------------------------

    /** Returns the number of pending transactions. */
    public int size() {
        return pendingTxIds.size();
    }

    /** Returns {@code true} if the given txId is in the mempool. */
    public boolean contains(String txId) {
        return pendingTxIds.contains(txId);
    }

    // -------------------------------------------------------------------------
    // Internal: per-account chain iterator used during block building
    // -------------------------------------------------------------------------

    private static final class TxChain {
        private final TreeMap<Long, Transaction> txs;
        private Transaction current;

        TxChain(String from, TreeMap<Long, Transaction> txs, Transaction current) {
            this.txs     = txs;
            this.current = current;
        }

        Transaction current() { return current; }

        /** Advances to the next nonce. Returns the new current, or null if no more txs. */
        Transaction advance() {
            long nextNonce = current.getNonce() + 1;
            current = txs.get(nextNonce);
            return current;
        }
    }
}
