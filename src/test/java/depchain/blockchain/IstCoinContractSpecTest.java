package depchain.blockchain;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ERC-20 metadata: verifies that the deployed IST Coin contract reports the correct
 * total supply (100 million × 10^2 base units) and 2 decimals.
 */
class IstCoinContractSpecTest {

    private static final String CONTRACT = "1234567890abcdef1234567890abcdef12345678";

    private WorldStateManager wsm;

    @BeforeEach
    void setUp() {
        wsm = new WorldStateManager();
    }

    private static String loadBytecode() {
        try (InputStream is = IstCoinContractSpecTest.class.getClassLoader()
                .getResourceAsStream("contracts/ISTCoin.bin")) {
            if (is == null) return null;
            String hex = new String(is.readAllBytes(), StandardCharsets.UTF_8).trim();
            return hex.isEmpty() ? null : hex;
        } catch (IOException e) {
            return null;
        }
    }

    @Test
    void totalSupply_and_decimals_matchSpec() {
        String hex = loadBytecode();
        if (hex == null) {
            System.out.println("[SKIP] IstCoinContractSpecTest — ISTCoin.bin not on classpath");
            return;
        }

        wsm.deployContract(WorldStateManager.GENESIS_DEPLOYER, CONTRACT, hex);

        WorldStateManager.ExecutionResult sup = wsm.callContract(
                WorldStateManager.GENESIS_DEPLOYER, CONTRACT,
                AbiEncoder.encodeTotalSupply(), 0L, 200_000L);
        assertTrue(sup.isSuccess(), sup.getErrorMessage());
        assertEquals(10_000_000_000L, AbiEncoder.decodeUint256(sup.getReturnData()),
                "100_000_000 IST × 10^2 base units");

        WorldStateManager.ExecutionResult dec = wsm.callContract(
                WorldStateManager.GENESIS_DEPLOYER, CONTRACT,
                AbiEncoder.encodeDecimals(), 0L, 200_000L);
        assertTrue(dec.isSuccess(), dec.getErrorMessage());
        assertEquals(2L, AbiEncoder.decodeUint256(dec.getReturnData()),
                "two decimals");
    }
}
