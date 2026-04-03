package depchain.blockchain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Genesis file parsing and bootstrap expectations (height 0, prev-hash constant, account funding).
 */
class GenesisLoaderConformanceTest {

    @Test
    void loadFromJson_matchesSpecConstants(@TempDir Path dir) throws Exception {
        Path genesisFile = dir.resolve("genesis.json");
        String json = """
                {
                  "blockHeight": 0,
                  "timestamp": 1700000000000,
                  "prevBlockHash": "0000000000000000000000000000000000000000000000000000000000000000",
                  "istCoinAddress": "1111111111111111111111111111111111111111",
                  "accounts": [
                    {"address": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "depCoinBalance": 2500000, "label": "a"},
                    {"address": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", "depCoinBalance": 1900000, "label": "b"}
                  ],
                  "istCoinBalances": [
                    {"address": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "balance": 4000},
                    {"address": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", "balance": 2000}
                  ],
                  "clientAddresses": {
                    "0": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    "1": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
                  }
                }
                """;
        Files.writeString(genesisFile, json, StandardCharsets.UTF_8);

        GenesisState loaded = GenesisLoader.load(genesisFile);
        loaded.validate();

        assertEquals(0L, loaded.getBlockHeight());
        assertEquals(BlockRecord.GENESIS_PREV_HASH, loaded.getPrevBlockHash());
        assertEquals("1111111111111111111111111111111111111111", loaded.getIstCoinAddress());
        assertEquals(2, loaded.getAccounts().size());
        assertEquals(2_500_000L, loaded.getAccounts().get(0).getDepCoinBalance());

        BlockStore store = new BlockStore(dir.resolve("blocks"));
        EvmBlockchainService service = new EvmBlockchainService(store);
        service.initFromGenesis(loaded);

        assertEquals(0L, service.getBlockHeight());
        assertEquals(BlockRecord.GENESIS_PREV_HASH, service.getLastBlockHash());

        assertEquals(2_500_000L,
                service.getDepCoinBalance("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"));
        assertEquals(1_900_000L,
                service.getDepCoinBalance("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"));
    }

    @Test
    void optionalProjectGenesisFile_loadsIfPresent() throws Exception {
        Path defaultPath = Path.of("config/genesis.json");
        if (!Files.isRegularFile(defaultPath)) {
            return;
        }
        GenesisState g = GenesisLoader.load(defaultPath);
        g.validate();
        assertEquals(0L, g.getBlockHeight());
        assertEquals(BlockRecord.GENESIS_PREV_HASH, g.getPrevBlockHash());
        assertFalse(g.getAccounts().isEmpty());
    }
}
