package depchain.blockchain;

import depchain.tx.Transaction;
import depchain.tx.TransactionCodec;
import depchain.tx.TransactionReceipt;
import depchain.tx.TxErrorCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EvmBlockchainServiceErrorPathTest {

    private static final String ALICE = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String BOB   = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    private static Transaction tx(String from, String to, long nonce, long gasPrice, long gasLimit) {
        String txId = TransactionCodec.computeTxIdFromFields(
                from, to, 0L, nonce, gasPrice, gasLimit, new byte[0]);
        return Transaction.builder()
                .txId(txId)
                .from(from)
                .to(to)
                .value(0L)
                .input(new byte[0])
                .nonce(nonce)
                .gasPrice(gasPrice)
                .gasLimit(gasLimit)
                .signature(new byte[]{1}) // validator is not wired in these tests
                .build();
    }

    @Test
    void submitTransactionRejectsDuplicateAlreadyInMempool() {
        EvmBlockchainService svc = new EvmBlockchainService();
        Transaction tx = tx(ALICE, BOB, 0L, 1L, 21_000L);

        TransactionReceipt first = svc.submitTransaction(tx);
        assertNull(first, "first submit should be accepted asynchronously");

        TransactionReceipt second = svc.submitTransaction(tx);
        assertNotNull(second);
        assertEquals(TransactionReceipt.Status.REJECTED, second.getStatus());
        assertEquals(TxErrorCode.DUPLICATE_TRANSACTION, second.getErrorCode());
    }

    @Test
    void onDecideWithNonceMismatchProducesRejectedReceipt() {
        EvmBlockchainService svc = new EvmBlockchainService();
        // World starts with expected nonce=0; send nonce=1 to force NONCE_MISMATCH.
        Transaction tx = tx(ALICE, BOB, 1L, 1L, 21_000L);

        svc.onDecide(TransactionCodec.buildSubmitMessage(tx));
        TransactionReceipt receipt = svc.getReceipt(tx.getTxId());

        assertNotNull(receipt, "receipt must be recorded after decide");
        assertEquals(TransactionReceipt.Status.REJECTED, receipt.getStatus());
        assertEquals(TxErrorCode.NONCE_MISMATCH, receipt.getErrorCode());
        assertEquals(1L, svc.getBlockHeight(), "decided tx still creates a block record");
    }

    @Test
    void onDecideIgnoresNonTransactionPayload() {
        EvmBlockchainService svc = new EvmBlockchainService();

        svc.onDecide("plain-stage1-string-value");
        assertEquals(0L, svc.getBlockHeight(), "non-transaction payload must not change stage2 chain");
        assertTrue(svc.getBlocks().isEmpty());
    }
}

