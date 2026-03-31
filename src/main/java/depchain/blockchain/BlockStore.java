package depchain.blockchain;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.annotations.SerializedName;
import depchain.tx.Transaction;
import depchain.tx.TransactionCodec;
import depchain.tx.TransactionReceipt;
import depchain.tx.TxErrorCode;
import depchain.util.Log;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Persists and loads {@link BlockRecord}s in a genesis-compatible JSON format.
 *
 * <h2>On-disk format (one file per block)</h2>
 * Each block is written as {@code data/blocks/block-XXXXXXXXXX.json} where
 * the number is zero-padded to 10 digits for lexicographic ordering.
 *
 * <p>JSON structure mirrors the genesis block format required by the spec:
 * <pre>
 * {
 *   "block_hash":          "abcd…",
 *   "previous_block_hash": "0000…",
 *   "height":              1,
 *   "timestamp":           1700000001000,
 *   "transactions": [
 *     { "txId": "…", "from": "…", "to": "…", "value": 0,
 *       "input": "<base64>", "nonce": 0, "gasPrice": 1, "gasLimit": 50000,
 *       "signature": "<base64>" }
 *   ],
 *   "receipts": [
 *     { "txId": "…", "status": "COMMITTED", "gasUsed": 21000, … }
 *   ],
 *   "state": {
 *     "<address>": { "balance": 1000000, "nonce": 1 },
 *     …
 *   }
 * }
 * </pre>
 */
public final class BlockStore {

    private static final Log log = Log.forClass(BlockStore.class);

    private static final String BLOCKS_DIR   = "data/blocks";
    private static final String FILE_PREFIX  = "block-";
    private static final String FILE_SUFFIX  = ".json";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path blocksDir;

    // -------------------------------------------------------------------------
    // Construction
    // -------------------------------------------------------------------------

    public BlockStore() {
        this(Path.of(BLOCKS_DIR));
    }

    public BlockStore(Path blocksDir) {
        this.blocksDir = blocksDir;
    }

    // -------------------------------------------------------------------------
    // Write
    // -------------------------------------------------------------------------

    /**
     * Persists a committed block and its associated world-state snapshot to disk.
     *
     * @param block    the committed block (transactions + receipts + hashes)
     * @param snapshot the world state immediately after executing all transactions
     *                 in this block (from {@link WorldStateManager#getStateSnapshot()})
     * @throws IOException if the file cannot be written
     */
    public void persist(BlockRecord block,
                        Map<String, WorldStateManager.AccountSnapshot> snapshot)
            throws IOException {
        Files.createDirectories(blocksDir);
        Path file = blocksDir.resolve(fileName(block.getHeight()));

        JsonObject root = new JsonObject();
        root.addProperty("block_hash",          block.getBlockHash());
        root.addProperty("previous_block_hash", block.getPrevBlockHash());
        root.addProperty("height",              block.getHeight());
        root.addProperty("timestamp",           block.getTimestamp());

        // transactions array
        JsonArray txArray = new JsonArray();
        for (Transaction tx : block.getTransactions()) {
            txArray.add(txToJson(tx));
        }
        root.add("transactions", txArray);

        // receipts array
        JsonArray rcptArray = new JsonArray();
        for (TransactionReceipt r : block.getReceipts()) {
            rcptArray.add(receiptToJson(r));
        }
        root.add("receipts", rcptArray);

        // state snapshot
        JsonObject stateObj = new JsonObject();
        if (snapshot != null) {
            for (Map.Entry<String, WorldStateManager.AccountSnapshot> e : snapshot.entrySet()) {
                JsonObject acct = new JsonObject();
                acct.addProperty("balance", e.getValue().balance);
                acct.addProperty("nonce",   e.getValue().nonce);
                stateObj.add(e.getKey(), acct);
            }
        }
        root.add("state", stateObj);

        try (Writer w = Files.newBufferedWriter(file)) {
            GSON.toJson(root, w);
        }
        log.info("Persisted block {} → {}", block.getHeight(), file.getFileName());
    }

    // -------------------------------------------------------------------------
    // Read
    // -------------------------------------------------------------------------

    /**
     * Loads all persisted blocks from disk in ascending height order.
     *
     * @return list of {@link PersistedBlock} wrappers (block + state snapshot)
     * @throws IOException if any block file cannot be read
     */
    public List<PersistedBlock> loadAll() throws IOException {
        if (!Files.exists(blocksDir)) {
            return List.of();
        }
        List<Path> files;
        try (Stream<Path> stream = Files.list(blocksDir)) {
            files = stream
                    .filter(p -> p.getFileName().toString().startsWith(FILE_PREFIX)
                              && p.getFileName().toString().endsWith(FILE_SUFFIX))
                    .sorted()
                    .toList();
        }
        List<PersistedBlock> result = new ArrayList<>(files.size());
        for (Path f : files) {
            result.add(loadOne(f));
        }
        log.info("Loaded {} persisted blocks from {}", result.size(), blocksDir);
        return result;
    }

    private PersistedBlock loadOne(Path file) throws IOException {
        try (Reader r = Files.newBufferedReader(file)) {
            JsonObject root = JsonParser.parseReader(r).getAsJsonObject();

            String blockHash  = root.get("block_hash").getAsString();
            String prevHash   = root.get("previous_block_hash").getAsString();
            long   height     = root.get("height").getAsLong();
            long   timestamp  = root.get("timestamp").getAsLong();

            List<Transaction> txs = new ArrayList<>();
            if (root.has("transactions")) {
                for (JsonElement e : root.getAsJsonArray("transactions")) {
                    txs.add(jsonToTx(e.getAsJsonObject()));
                }
            }

            List<TransactionReceipt> receipts = new ArrayList<>();
            if (root.has("receipts")) {
                for (JsonElement e : root.getAsJsonArray("receipts")) {
                    receipts.add(jsonToReceipt(e.getAsJsonObject()));
                }
            }

            Map<String, WorldStateManager.AccountSnapshot> state = new LinkedHashMap<>();
            if (root.has("state")) {
                for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("state").entrySet()) {
                    JsonObject acct = e.getValue().getAsJsonObject();
                    long balance = acct.get("balance").getAsLong();
                    long nonce   = acct.get("nonce").getAsLong();
                    state.put(e.getKey(), new WorldStateManager.AccountSnapshot(balance, nonce));
                }
            }

            BlockRecord.Builder builder = BlockRecord.builder()
                    .height(height)
                    .prevBlockHash(prevHash)
                    .blockHash(blockHash)
                    .timestamp(timestamp)
                    .transactions(txs)
                    .receipts(receipts);

            return new PersistedBlock(builder.build(), state);
        }
    }

    // -------------------------------------------------------------------------
    // File naming
    // -------------------------------------------------------------------------

    private String fileName(long height) {
        return FILE_PREFIX + String.format("%010d", height) + FILE_SUFFIX;
    }

    // -------------------------------------------------------------------------
    // JSON helpers — Transaction
    // -------------------------------------------------------------------------

    private static JsonObject txToJson(Transaction tx) {
        JsonObject o = new JsonObject();
        o.addProperty("txId",      tx.getTxId());
        o.addProperty("from",      tx.getFrom());
        if (tx.getTo() != null) {
            o.addProperty("to", tx.getTo());
        }
        o.addProperty("value",     tx.getValue());
        o.addProperty("input",     Base64.getEncoder().encodeToString(tx.getInput()));
        o.addProperty("nonce",     tx.getNonce());
        o.addProperty("gasPrice",  tx.getGasPrice());
        o.addProperty("gasLimit",  tx.getGasLimit());
        o.addProperty("signature", Base64.getEncoder().encodeToString(tx.getSignature()));
        return o;
    }

    private static Transaction jsonToTx(JsonObject o) {
        String txId  = o.get("txId").getAsString();
        String from  = o.get("from").getAsString();
        String to    = o.has("to") && !o.get("to").isJsonNull() ? o.get("to").getAsString() : null;
        long   value = o.get("value").getAsLong();
        byte[] input = Base64.getDecoder().decode(o.get("input").getAsString());
        long   nonce = o.get("nonce").getAsLong();
        long   gasPrice = o.get("gasPrice").getAsLong();
        long   gasLimit = o.get("gasLimit").getAsLong();
        byte[] sig   = Base64.getDecoder().decode(o.get("signature").getAsString());

        return Transaction.builder()
                .txId(txId).from(from).to(to).value(value).input(input)
                .nonce(nonce).gasPrice(gasPrice).gasLimit(gasLimit).signature(sig)
                .build();
    }

    // -------------------------------------------------------------------------
    // JSON helpers — TransactionReceipt
    // -------------------------------------------------------------------------

    private static JsonObject receiptToJson(TransactionReceipt r) {
        JsonObject o = new JsonObject();
        o.addProperty("txId",        r.getTxId());
        o.addProperty("status",      r.getStatus().name());
        o.addProperty("gasUsed",     r.getGasUsed());
        o.addProperty("feePaid",     r.getFeePaid());
        o.addProperty("blockHeight", r.getBlockHeight());
        o.addProperty("blockHash",   r.getBlockHash());
        o.addProperty("errorCode",   r.getErrorCode().name());
        o.addProperty("returnData",  Base64.getEncoder().encodeToString(r.getReturnData()));
        return o;
    }

    private static TransactionReceipt jsonToReceipt(JsonObject o) {
        String txId        = o.get("txId").getAsString();
        TransactionReceipt.Status status =
                TransactionReceipt.Status.valueOf(o.get("status").getAsString());
        long   gasUsed     = o.get("gasUsed").getAsLong();
        long   feePaid     = o.get("feePaid").getAsLong();
        long   blockHeight = o.get("blockHeight").getAsLong();
        String blockHash   = o.get("blockHash").getAsString();
        TxErrorCode errCode = TxErrorCode.valueOf(o.get("errorCode").getAsString());
        byte[] returnData  = Base64.getDecoder().decode(o.get("returnData").getAsString());

        return TransactionReceipt.builder()
                .txId(txId).status(status).gasUsed(gasUsed).feePaid(feePaid)
                .blockHeight(blockHeight).blockHash(blockHash)
                .errorCode(errCode).returnData(returnData)
                .build();
    }

    // -------------------------------------------------------------------------
    // PersistedBlock wrapper
    // -------------------------------------------------------------------------

    /** A loaded block together with its world-state snapshot. */
    public static final class PersistedBlock {
        private final BlockRecord block;
        private final Map<String, WorldStateManager.AccountSnapshot> state;

        public PersistedBlock(BlockRecord block,
                              Map<String, WorldStateManager.AccountSnapshot> state) {
            this.block = block;
            this.state = state;
        }

        public BlockRecord                                        getBlock() { return block; }
        public Map<String, WorldStateManager.AccountSnapshot>   getState() { return state; }
    }
}
