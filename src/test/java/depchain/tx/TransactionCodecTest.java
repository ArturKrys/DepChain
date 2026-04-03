package depchain.tx;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests deterministic serialization, txId computation, and wire-format builders.
 */
class TransactionCodecTest {

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static Transaction plainTx() {
        return Transaction.builder()
                .txId("placeholder")
                .from("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
                .to("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
                .value(100L)
                .input(new byte[0])
                .nonce(0L)
                .gasPrice(1L)
                .gasLimit(21_000L)
                .signature(new byte[]{1, 2, 3})
                .build();
    }

    // -------------------------------------------------------------------------
    // canonicalBytes
    // -------------------------------------------------------------------------

    @Test
    void canonicalBytesAreDeterministic() {
        Transaction tx = plainTx();
        byte[] b1 = TransactionCodec.canonicalBytes(tx);
        byte[] b2 = TransactionCodec.canonicalBytes(tx);
        assertArrayEquals(b1, b2);
    }

    @Test
    void canonicalBytesChangesWithNonce() {
        Transaction tx0 = plainTx();
        Transaction tx1 = Transaction.builder()
                .txId("x").from(tx0.getFrom()).to(tx0.getTo())
                .value(tx0.getValue()).nonce(1L)
                .gasPrice(tx0.getGasPrice()).gasLimit(tx0.getGasLimit())
                .build();
        assertFalse(java.util.Arrays.equals(
                TransactionCodec.canonicalBytes(tx0),
                TransactionCodec.canonicalBytes(tx1)),
                "Different nonces must produce different canonical bytes");
    }

    @Test
    void canonicalBytesChangesWithRecipient() {
        Transaction tx = plainTx();
        Transaction tx2 = Transaction.builder()
                .txId("x").from(tx.getFrom()).to("cccccccccccccccccccccccccccccccccccccccc")
                .value(tx.getValue()).nonce(tx.getNonce())
                .gasPrice(tx.getGasPrice()).gasLimit(tx.getGasLimit())
                .build();
        assertFalse(java.util.Arrays.equals(
                TransactionCodec.canonicalBytes(tx),
                TransactionCodec.canonicalBytes(tx2)));
    }

    @Test
    void canonicalBytesExcludesSignature() {
        // Two transactions identical except for signature must have the same canonical bytes
        Transaction tx1 = Transaction.builder()
                .txId("id").from("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
                .to("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
                .value(0).nonce(0).gasPrice(1).gasLimit(21000)
                .signature(new byte[]{1, 2, 3})
                .build();
        Transaction tx2 = Transaction.builder()
                .txId("id").from("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
                .to("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
                .value(0).nonce(0).gasPrice(1).gasLimit(21000)
                .signature(new byte[]{9, 9, 9})
                .build();
        assertArrayEquals(TransactionCodec.canonicalBytes(tx1),
                          TransactionCodec.canonicalBytes(tx2),
                "Signature must not affect canonical bytes");
    }

    // -------------------------------------------------------------------------
    // txId
    // -------------------------------------------------------------------------

    @Test
    void txIdIsHexString64Chars() {
        String txId = TransactionCodec.computeTxIdFromFields(
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                0L, 0L, 1L, 21_000L, new byte[0]);
        assertNotNull(txId);
        assertEquals(64, txId.length(), "SHA-256 hex must be 64 chars");
        assertTrue(txId.matches("[0-9a-f]+"), "txId must be lowercase hex");
    }

    @Test
    void txIdChangesWithValueField() {
        String id1 = TransactionCodec.computeTxIdFromFields(
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                0L, 0L, 1L, 21_000L, new byte[0]);
        String id2 = TransactionCodec.computeTxIdFromFields(
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                1L, 0L, 1L, 21_000L, new byte[0]);
        assertNotEquals(id1, id2, "Different value must produce different txId");
    }

    @Test
    void txIdIsNullForDeployWhenToIsNull() {
        // to=null is valid (contract deployment) — txId must still be computed
        String txId = TransactionCodec.computeTxIdFromFields(
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                null, 0L, 0L, 1L, 50_000L, new byte[]{1, 2, 3});
        assertNotNull(txId);
        assertEquals(64, txId.length());
    }

    // -------------------------------------------------------------------------
    // JSON round-trip
    // -------------------------------------------------------------------------

    @Test
    void jsonRoundTripPreservesAllFields() {
        Transaction tx = plainTx();
        String json = TransactionCodec.toJson(tx);
        assertNotNull(json);
        assertTrue(json.contains("\"from\""));

        Transaction restored = TransactionCodec.fromJson(json);
        assertEquals(tx.getTxId(),     restored.getTxId());
        assertEquals(tx.getFrom(),     restored.getFrom());
        assertEquals(tx.getTo(),       restored.getTo());
        assertEquals(tx.getValue(),    restored.getValue());
        assertEquals(tx.getNonce(),    restored.getNonce());
        assertEquals(tx.getGasPrice(), restored.getGasPrice());
        assertEquals(tx.getGasLimit(), restored.getGasLimit());
        assertArrayEquals(tx.getSignature(), restored.getSignature());
    }

    @Test
    void jsonRoundTripWithNullTo() {
        Transaction tx = Transaction.builder()
                .txId("id").from("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
                .to(null).value(0).nonce(0).gasPrice(1).gasLimit(50_000)
                .input(new byte[]{(byte)0x60, (byte)0x80}).signature(new byte[]{5})
                .build();
        Transaction restored = TransactionCodec.fromJson(TransactionCodec.toJson(tx));
        assertNull(restored.getTo(), "Deploy tx: to must survive round-trip as null");
        assertTrue(restored.isDeployment());
    }

    // -------------------------------------------------------------------------
    // Wire message format
    // -------------------------------------------------------------------------

    @Test
    void buildSubmitMessageHasCorrectFormat() {
        Transaction tx = plainTx();
        String msg = TransactionCodec.buildSubmitMessage(tx);
        String[] parts = msg.split("\n", 3);
        assertEquals(TransactionCodec.CMD_SUBMIT_TX, parts[0]);
        assertEquals(tx.getTxId(),                  parts[1]);
        assertTrue(parts[2].startsWith("{"));
    }

    @Test
    void buildSubmitBlockMessage_roundTripsJsonArray() {
        Transaction t1 = plainTx();
        Transaction t2 = Transaction.builder()
                .txId("second")
                .from(t1.getFrom())
                .to(t1.getTo())
                .value(5L)
                .input(new byte[0])
                .nonce(1L)
                .gasPrice(2L)
                .gasLimit(21_000L)
                .signature(new byte[]{9})
                .build();
        String msg = TransactionCodec.buildSubmitBlockMessage(List.of(t1, t2));
        assertTrue(msg.startsWith(TransactionCodec.CMD_SUBMIT_BLOCK + "\n"));
        String body = msg.substring((TransactionCodec.CMD_SUBMIT_BLOCK + "\n").length()).trim();
        assertTrue(body.startsWith("[") && body.endsWith("]"));
        List<Transaction> back = TransactionCodec.transactionsFromJsonArray(body);
        assertEquals(2, back.size());
        assertEquals(t1.getTxId(), back.get(0).getTxId());
        assertEquals(t2.getNonce(), back.get(1).getNonce());
        assertEquals(t2.getGasPrice(), back.get(1).getGasPrice());
    }

    @Test
    void buildCommittedMessageHasCorrectFormat() {
        TransactionReceipt receipt = TransactionReceipt.committed(
                "txid1", 21_000L, 1L, 1L, "blockhash", new byte[0]);
        String msg = TransactionCodec.buildCommittedMessage(receipt);
        String[] parts = msg.split("\n", 3);
        assertEquals(TransactionCodec.CMD_COMMITTED, parts[0]);
        assertEquals("txid1",                        parts[1]);
    }

    @Test
    void buildRejectedMessageHasCorrectFormat() {
        TransactionReceipt receipt = TransactionReceipt.rejected(
                "txid2", TxErrorCode.NONCE_MISMATCH, 0L, 1L, 0L, "blockhash");
        String msg = TransactionCodec.buildRejectedMessage(receipt);
        String[] parts = msg.split("\n", 3);
        assertEquals(TransactionCodec.CMD_REJECTED, parts[0]);
        assertEquals("txid2",                       parts[1]);
    }

    @Test
    void receiptJsonRoundTrip() {
        TransactionReceipt r = TransactionReceipt.committed(
                "txid3", 42_000L, 2L, 5L, "abcdef1234", new byte[]{0x01, 0x02});
        String json = TransactionCodec.receiptToJson(r);
        TransactionReceipt restored = TransactionCodec.receiptFromJson(json);
        assertEquals(r.getTxId(),        restored.getTxId());
        assertEquals(r.getStatus(),      restored.getStatus());
        assertEquals(r.getGasUsed(),     restored.getGasUsed());
        assertEquals(r.getFeePaid(),     restored.getFeePaid());
        assertEquals(r.getBlockHeight(), restored.getBlockHeight());
        assertEquals(r.getBlockHash(),   restored.getBlockHash());
        assertEquals(r.getErrorCode(),   restored.getErrorCode());
    }
}
