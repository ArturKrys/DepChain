package depchain.tx;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Deterministic serialization and hashing for {@link Transaction} and {@link TransactionReceipt}.
 *
 * <h2>Canonical bytes (for signing and txId)</h2>
 * The canonical byte representation of a transaction is a fixed binary layout
 * (using {@link DataOutputStream}), covering every field that affects semantics
 * but intentionally excluding the signature itself:
 * <pre>
 *   from (UTF-8 bytes, length-prefixed)
 *   to   (UTF-8 bytes, length-prefixed; length = -1 means null / deployment)
 *   value        (8 bytes, big-endian long)
 *   nonce        (8 bytes, big-endian long)
 *   gasPrice     (8 bytes, big-endian long)
 *   gasLimit     (8 bytes, big-endian long)
 *   input.length (4 bytes, big-endian int)
 *   input        (variable)
 * </pre>
 *
 * <h2>txId</h2>
 * {@code txId = hex(SHA-256(canonicalBytes(tx)))}
 *
 * <h2>Wire format (client <-> server)</h2>
 * Uses JSON with Base64-encoded byte arrays.
 * Wire protocol constants (agreed between client and server):
 * <ul>
 *   <li>{@link #CMD_SUBMIT_TX}   — client sends one transaction
 *   <li>{@link #CMD_SUBMIT_BLOCK} — leader proposes an ordered batch (consensus payload)
 *   <li>{@link #CMD_COMMITTED}   — server confirms execution
 *   <li>{@link #CMD_REJECTED}    — server rejects with reason
 * </ul>
 */
public final class TransactionCodec {

    // -------------------------------------------------------------------------
    // Wire protocol command tokens
    // -------------------------------------------------------------------------

    /** Client -> Server: submit a signed transaction. */
    public static final String CMD_SUBMIT_TX     = "SUBMIT_TX";
    /** Leader -> consensus: propose a block (ordered list of transactions as JSON array). */
    public static final String CMD_SUBMIT_BLOCK  = "SUBMIT_BLOCK";
    /** Server -> Client: transaction committed to the chain. */
    public static final String CMD_COMMITTED     = "COMMITTED";
    /** Server -> Client: transaction rejected before or after consensus. */
    public static final String CMD_REJECTED      = "REJECTED";
    /** Client -> Server: query DepCoin balance for an address. */
    public static final String CMD_QUERY_BALANCE = "QUERY_BALANCE";
    /** Server -> Client: balance reply (address + depcoin balance + block hash for verification). */
    public static final String CMD_BALANCE_REPLY = "BALANCE_REPLY";

    // -------------------------------------------------------------------------
    // Gson instance (shared, thread-safe)
    // -------------------------------------------------------------------------

    private static final Gson GSON = new GsonBuilder()
            .registerTypeHierarchyAdapter(byte[].class, new ByteArrayBase64Adapter())
            .create();

    private TransactionCodec() {}

    // -------------------------------------------------------------------------
    // Canonical bytes (deterministic binary, for hash/signature)
    // -------------------------------------------------------------------------

    /**
     * Produces the canonical byte representation of a transaction.
     * This is what is signed by the sender and hashed to produce {@code txId}.
     * The signature field is intentionally excluded.
     */
    public static byte[] canonicalBytes(Transaction tx) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(baos);

            writeUtf8(out, tx.getFrom());

            if (tx.getTo() == null) {
                out.writeInt(-1);
            } else {
                writeUtf8(out, tx.getTo());
            }

            out.writeLong(tx.getValue());
            out.writeLong(tx.getNonce());
            out.writeLong(tx.getGasPrice());
            out.writeLong(tx.getGasLimit());

            byte[] input = tx.getInput();
            out.writeInt(input.length);
            out.write(input);

            out.flush();
            return baos.toByteArray();
        } catch (IOException e) {
            throw new RuntimeException("canonicalBytes failed", e);
        }
    }

    private static void writeUtf8(DataOutputStream out, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    // -------------------------------------------------------------------------
    // txId = hex(SHA-256(canonicalBytes))
    // -------------------------------------------------------------------------

    /**
     * Computes and returns the transaction id as a lowercase hex string.
     * Call this before signing (when building a transaction) and store on the builder.
     */
    public static String computeTxId(Transaction tx) {
        return sha256Hex(canonicalBytes(tx));
    }

    /**
     * Computes the txId directly from the fields (before the Transaction object is fully built).
     * Useful in the Builder flow before calling {@code build()}.
     */
    public static String computeTxIdFromFields(String from, String to,
                                                long value, long nonce,
                                                long gasPrice, long gasLimit,
                                                byte[] input) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(baos);

            writeUtf8(out, from);
            if (to == null) {
                out.writeInt(-1);
            } else {
                writeUtf8(out, to);
            }
            out.writeLong(value);
            out.writeLong(nonce);
            out.writeLong(gasPrice);
            out.writeLong(gasLimit);
            byte[] inp = input != null ? input : new byte[0];
            out.writeInt(inp.length);
            out.write(inp);
            out.flush();

            return sha256Hex(baos.toByteArray());
        } catch (IOException e) {
            throw new RuntimeException("computeTxIdFromFields failed", e);
        }
    }

    // -------------------------------------------------------------------------
    // JSON serialization (wire format)
    // -------------------------------------------------------------------------

    /** Serialize a Transaction to its JSON wire representation. */
    public static String toJson(Transaction tx) {
        return GSON.toJson(new TxJson(tx));
    }

    /** Deserialize a Transaction from its JSON wire representation. */
    public static Transaction fromJson(String json) {
        TxJson dto = GSON.fromJson(json, TxJson.class);
        if (dto == null) throw new IllegalArgumentException("null JSON");
        return dto.toTransaction();
    }

    /** Serialize a TransactionReceipt to its JSON wire representation. */
    public static String receiptToJson(TransactionReceipt receipt) {
        return GSON.toJson(receipt);
    }

    /** Deserialize a TransactionReceipt from its JSON wire representation. */
    public static TransactionReceipt receiptFromJson(String json) {
        return GSON.fromJson(json, TransactionReceipt.class);
    }

    // -------------------------------------------------------------------------
    // Wire message builders (full datagram payload)
    // -------------------------------------------------------------------------

    /**
     * Builds the full wire message a client sends to submit a transaction.
     * Format: {@code SUBMIT_TX\n<txId>\n<tx-json>\n}
     */
    public static String buildSubmitMessage(Transaction tx) {
        return CMD_SUBMIT_TX + "\n" + tx.getTxId() + "\n" + toJson(tx) + "\n";
    }

    /**
     * Serialises an ordered list of transactions for the consensus layer (multi-tx block).
     * Format: {@code SUBMIT_BLOCK\n[<tx-json>,...]\n}
     */
    public static String buildSubmitBlockMessage(List<Transaction> transactions) {
        if (transactions == null || transactions.isEmpty()) {
            throw new IllegalArgumentException("block must contain at least one transaction");
        }
        StringBuilder sb = new StringBuilder();
        sb.append(CMD_SUBMIT_BLOCK).append('\n').append('[');
        for (int i = 0; i < transactions.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(toJson(transactions.get(i)));
        }
        sb.append("]\n");
        return sb.toString();
    }

    /**
     * Parses the JSON array body of a {@link #CMD_SUBMIT_BLOCK} message (not including the command line).
     */
    public static List<Transaction> transactionsFromJsonArray(String jsonArray) {
        JsonArray arr = JsonParser.parseString(jsonArray).getAsJsonArray();
        List<Transaction> out = new ArrayList<>(arr.size());
        for (JsonElement el : arr) {
            out.add(fromJson(el.toString()));
        }
        return out;
    }

    /**
     * Builds the COMMITTED reply the server sends to the client.
     * Format: {@code COMMITTED\n<txId>\n<receipt-json>\n}
     */
    public static String buildCommittedMessage(TransactionReceipt receipt) {
        return CMD_COMMITTED + "\n" + receipt.getTxId() + "\n" + receiptToJson(receipt) + "\n";
    }

    /**
     * Builds the REJECTED reply the server sends to the client.
     * Format: {@code REJECTED\n<txId>\n<receipt-json>\n}
     */
    public static String buildRejectedMessage(TransactionReceipt receipt) {
        return CMD_REJECTED + "\n" + receipt.getTxId() + "\n" + receiptToJson(receipt) + "\n";
    }

    /**
     * Builds the QUERY_BALANCE message a client sends to a node.
     * Format: {@code QUERY_BALANCE\n<address>\n}
     */
    public static String buildQueryBalanceMessage(String address) {
        return CMD_QUERY_BALANCE + "\n" + address + "\n";
    }

    /**
     * Builds the BALANCE_REPLY the server sends back.
     * Format: {@code BALANCE_REPLY\n<address>\n<depCoinBalance>\n<blockHeight>\n<blockHash>\n}
     *
     * <p>Including {@code blockHeight} and {@code blockHash} lets the client verify
     * it is reading from a consistent state and cross-check across multiple nodes.
     */
    public static String buildBalanceReplyMessage(String address, long depCoinBalance,
                                                   long blockHeight, String blockHash) {
        return CMD_BALANCE_REPLY + "\n" + address + "\n" + depCoinBalance
                + "\n" + blockHeight + "\n" + blockHash + "\n";
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(data);
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 not available", e);
        }
    }

    // -------------------------------------------------------------------------
    // Internal DTO for JSON (keeps byte[] as Base64 in JSON)
    // -------------------------------------------------------------------------

    /** JSON-friendly projection of a Transaction. */
    private static final class TxJson {
        String txId;
        String from;
        String to;
        long   value;
        String input;   // Base64
        long   nonce;
        long   gasPrice;
        long   gasLimit;
        String signature; // Base64

        TxJson(Transaction tx) {
            this.txId      = tx.getTxId();
            this.from      = tx.getFrom();
            this.to        = tx.getTo();
            this.value     = tx.getValue();
            this.input     = Base64.getEncoder().encodeToString(tx.getInput());
            this.nonce     = tx.getNonce();
            this.gasPrice  = tx.getGasPrice();
            this.gasLimit  = tx.getGasLimit();
            this.signature = Base64.getEncoder().encodeToString(tx.getSignature());
        }

        Transaction toTransaction() {
            byte[] inputBytes = input != null
                    ? Base64.getDecoder().decode(input) : new byte[0];
            byte[] sigBytes   = signature != null
                    ? Base64.getDecoder().decode(signature) : new byte[0];
            return Transaction.builder()
                    .txId(txId)
                    .from(from)
                    .to(to)
                    .value(value)
                    .input(inputBytes)
                    .nonce(nonce)
                    .gasPrice(gasPrice)
                    .gasLimit(gasLimit)
                    .signature(sigBytes)
                    .build();
        }
    }

    // -------------------------------------------------------------------------
    // Gson adapter: byte[] <-> Base64 string
    // -------------------------------------------------------------------------

    private static final class ByteArrayBase64Adapter
            implements JsonSerializer<byte[]>, JsonDeserializer<byte[]> {

        @Override
        public JsonElement serialize(byte[] src, Type type, JsonSerializationContext ctx) {
            return ctx.serialize(Base64.getEncoder().encodeToString(src));
        }

        @Override
        public byte[] deserialize(JsonElement json, Type type, JsonDeserializationContext ctx)
                throws JsonParseException {
            return Base64.getDecoder().decode(json.getAsString());
        }
    }
}
