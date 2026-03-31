package depchain.blockchain;

import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests WorldStateManager: native DepCoin accounting, EVM contract deployment,
 * ERC-20 calls, gas/nonce mechanics, and state snapshots.
 *
 * <p>Requires {@code src/main/resources/contracts/ISTCoin.bin} on the classpath —
 * compiled from {@code contracts/ISTCoin.sol}.
 */
class WorldStateManagerTest {

    // -------------------------------------------------------------------------
    // Constants
    // -------------------------------------------------------------------------

    private static final String ALICE   = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String BOB     = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String CHARLIE = "cccccccccccccccccccccccccccccccccccccccc";

    /** IST Coin contract address used during genesis-style deployment. */
    private static final String CONTRACT_ADDR = "1234567890abcdef1234567890abcdef12345678";

    // -------------------------------------------------------------------------
    // Fixtures
    // -------------------------------------------------------------------------

    private WorldStateManager wsm;

    @BeforeEach
    void setUp() {
        wsm = new WorldStateManager();
    }

    // -------------------------------------------------------------------------
    // DepCoin balance management
    // -------------------------------------------------------------------------

    @Test
    void newAccountHasZeroBalance() {
        assertEquals(0L, wsm.getDepCoinBalance(ALICE));
    }

    @Test
    void setAndGetDepCoinBalance() {
        wsm.setDepCoinBalance(ALICE, 1_000_000L);
        assertEquals(1_000_000L, wsm.getDepCoinBalance(ALICE));
    }

    @Test
    void transferDepCoin_updatesBalances() {
        wsm.setDepCoinBalance(ALICE, 500L);
        wsm.setDepCoinBalance(BOB,   100L);

        wsm.transferDepCoin(ALICE, BOB, 200L);

        assertEquals(300L, wsm.getDepCoinBalance(ALICE));
        assertEquals(300L, wsm.getDepCoinBalance(BOB));
    }

    @Test
    void transferDepCoin_zeroAmount_isNoOp() {
        wsm.setDepCoinBalance(ALICE, 1000L);
        wsm.transferDepCoin(ALICE, BOB, 0L);
        assertEquals(1000L, wsm.getDepCoinBalance(ALICE));
        assertEquals(0L,    wsm.getDepCoinBalance(BOB));
    }

    // -------------------------------------------------------------------------
    // Nonce management
    // -------------------------------------------------------------------------

    @Test
    void newAccountHasZeroNonce() {
        assertEquals(0L, wsm.getNextNonce(ALICE));
    }

    @Test
    void chargeGasAndIncrementNonce_incrementsNonce() {
        wsm.setDepCoinBalance(ALICE, 100_000L);

        wsm.chargeGasAndIncrementNonce(ALICE, 1L, 21_000L);

        assertEquals(1L, wsm.getNextNonce(ALICE),       "nonce must be 1 after first tx");
        assertEquals(79_000L, wsm.getDepCoinBalance(ALICE), "21000 DepCoin fee must be deducted");
    }

    @Test
    void chargeGasAndIncrementNonce_multipleTimes() {
        wsm.setDepCoinBalance(ALICE, 1_000_000L);

        for (int i = 0; i < 5; i++) {
            wsm.chargeGasAndIncrementNonce(ALICE, 1L, 1_000L);
        }

        assertEquals(5L, wsm.getNextNonce(ALICE));
        assertEquals(995_000L, wsm.getDepCoinBalance(ALICE));
    }

    @Test
    void setNonce_advancesNonce() {
        wsm.setDepCoinBalance(ALICE, 0L); // ensure account exists via touch
        wsm.setNonce(ALICE, 4L);
        assertEquals(4L, wsm.getNextNonce(ALICE));
    }

    @Test
    void setNonce_doesNotDecreaseNonce() {
        wsm.setDepCoinBalance(ALICE, 0L);
        wsm.setNonce(ALICE, 5L);
        wsm.setNonce(ALICE, 2L); // attempt to go back — must stay at 5
        assertEquals(5L, wsm.getNextNonce(ALICE));
    }

    // -------------------------------------------------------------------------
    // State snapshot
    // -------------------------------------------------------------------------

    @Test
    void stateSnapshot_capturesNonZeroAccounts() {
        wsm.setDepCoinBalance(ALICE, 1_000L);
        wsm.setDepCoinBalance(BOB,   500L);

        Map<String, WorldStateManager.AccountSnapshot> snap = wsm.getStateSnapshot();

        assertTrue(snap.containsKey(ALICE.toLowerCase()), "Alice must appear in snapshot");
        assertEquals(1_000L, snap.get(ALICE.toLowerCase()).balance);
        assertTrue(snap.containsKey(BOB.toLowerCase()), "Bob must appear in snapshot");
        assertEquals(500L,   snap.get(BOB.toLowerCase()).balance);
    }

    @Test
    void stateSnapshot_skipsEmptyAccounts() {
        // CHARLIE was never touched — must not appear
        Map<String, WorldStateManager.AccountSnapshot> snap = wsm.getStateSnapshot();
        assertFalse(snap.containsKey(CHARLIE.toLowerCase()));
    }

    @Test
    void stateSnapshot_reflectsNonce() {
        wsm.setDepCoinBalance(ALICE, 100_000L);
        wsm.chargeGasAndIncrementNonce(ALICE, 1L, 21_000L);

        var snap = wsm.getStateSnapshot();
        assertEquals(1L, snap.get(ALICE.toLowerCase()).nonce);
    }

    // -------------------------------------------------------------------------
    // EVM contract deployment (requires ISTCoin.bin on classpath)
    // -------------------------------------------------------------------------

    /**
     * Loads ISTCoin creation bytecode from the classpath resource.
     * Returns null if the .bin file is not present (test is skipped in that case).
     */
    private static String loadIstCoinBytecode() {
        try (InputStream is = WorldStateManagerTest.class.getClassLoader()
                .getResourceAsStream("contracts/ISTCoin.bin")) {
            if (is == null) return null;
            String hex = new String(is.readAllBytes(), StandardCharsets.UTF_8).trim();
            return hex.isEmpty() ? null : hex;
        } catch (IOException e) {
            return null;
        }
    }

    @Test
    void deployContract_succeeds() {
        String bytecode = loadIstCoinBytecode();
        if (bytecode == null) {
            System.out.println("[SKIP] WorldStateManagerTest.deployContract_succeeds — ISTCoin.bin not found");
            return;
        }

        WorldStateManager.ExecutionResult result = wsm.deployContract(
                WorldStateManager.GENESIS_DEPLOYER, CONTRACT_ADDR, bytecode);

        assertTrue(result.isSuccess(), "Contract deployment must succeed: " + result.getErrorMessage());
        assertTrue(result.getGasUsed() > 0, "Deployment must consume gas");
    }

    @Test
    void deployContract_storesCodeAtAddress() {
        String bytecode = loadIstCoinBytecode();
        if (bytecode == null) {
            System.out.println("[SKIP] WorldStateManagerTest.deployContract_storesCodeAtAddress — ISTCoin.bin not found");
            return;
        }

        wsm.deployContract(WorldStateManager.GENESIS_DEPLOYER, CONTRACT_ADDR, bytecode);

        // The contract address must have non-empty code in the world state
        var contractAccount = wsm.getStateSnapshot(); // account appears because nonce > 0
        // Alternatively verify via a balanceOf call returning a valid result (not failure)
        WorldStateManager.ExecutionResult balCall = wsm.callContract(
                ALICE, CONTRACT_ADDR,
                AbiEncoder.encodeBalanceOf(ALICE),
                0L, 200_000L);
        assertFalse(balCall.getErrorMessage().contains("not deployed"),
                "Contract must be deployed and callable");
    }

    // -------------------------------------------------------------------------
    // ERC-20 calls via EVM
    // -------------------------------------------------------------------------

    @Test
    void balanceOf_returnsZeroForNewAccount() {
        String bytecode = loadIstCoinBytecode();
        if (bytecode == null) {
            System.out.println("[SKIP] ERC-20 tests — ISTCoin.bin not found");
            return;
        }
        wsm.deployContract(WorldStateManager.GENESIS_DEPLOYER, CONTRACT_ADDR, bytecode);

        WorldStateManager.ExecutionResult result = wsm.callContract(
                ALICE, CONTRACT_ADDR,
                AbiEncoder.encodeBalanceOf(ALICE),
                0L, 200_000L);

        assertTrue(result.isSuccess(), "balanceOf must succeed: " + result.getErrorMessage());
        long balance = AbiEncoder.decodeUint256(result.getReturnData());
        assertEquals(0L, balance, "New account IST balance must be 0");
    }

    @Test
    void deployerHasTotalSupplyAfterDeploy() {
        String bytecode = loadIstCoinBytecode();
        if (bytecode == null) {
            System.out.println("[SKIP] ERC-20 tests — ISTCoin.bin not found");
            return;
        }
        wsm.deployContract(WorldStateManager.GENESIS_DEPLOYER, CONTRACT_ADDR, bytecode);

        WorldStateManager.ExecutionResult r = wsm.callContract(
                WorldStateManager.GENESIS_DEPLOYER, CONTRACT_ADDR,
                AbiEncoder.encodeBalanceOf(WorldStateManager.GENESIS_DEPLOYER),
                0L, 200_000L);

        assertTrue(r.isSuccess(), "balanceOf(deployer) must succeed");
        long deployerBal = AbiEncoder.decodeUint256(r.getReturnData());
        // TOTAL_SUPPLY = 100_000_000 * 10^2 = 10_000_000_000
        assertEquals(10_000_000_000L, deployerBal,
                "Constructor must mint TOTAL_SUPPLY to deployer");
    }

    @Test
    void transfer_istCoin_updatesBalances() {
        String bytecode = loadIstCoinBytecode();
        if (bytecode == null) {
            System.out.println("[SKIP] ERC-20 tests — ISTCoin.bin not found");
            return;
        }

        // Deploy — constructor mints total supply to GENESIS_DEPLOYER
        wsm.deployContract(WorldStateManager.GENESIS_DEPLOYER, CONTRACT_ADDR, bytecode);

        // Diagnostic: deployer must have tokens before transfer
        long deployerBefore = AbiEncoder.decodeUint256(wsm.callContract(
                WorldStateManager.GENESIS_DEPLOYER, CONTRACT_ADDR,
                AbiEncoder.encodeBalanceOf(WorldStateManager.GENESIS_DEPLOYER),
                0L, 200_000L).getReturnData());
        assertTrue(deployerBefore >= 1_000L,
                "Deployer must have at least 1000 IST before transfer; got " + deployerBefore);

        // Deployer transfers some IST to Alice
        WorldStateManager.ExecutionResult transferResult = wsm.callContract(
                WorldStateManager.GENESIS_DEPLOYER, CONTRACT_ADDR,
                AbiEncoder.encodeTransfer(ALICE, 1_000L),
                0L, 200_000L);

        assertTrue(transferResult.isSuccess(), "IST transfer must succeed");
        // transfer() returns bool true → ABI-encoded as 32 bytes with last byte 0x01
        assertEquals(1L, AbiEncoder.decodeUint256(transferResult.getReturnData()),
                "transfer() must return true (ABI-encoded 1)");

        // Verify Alice received the tokens
        WorldStateManager.ExecutionResult aliceBal = wsm.callContract(
                ALICE, CONTRACT_ADDR,
                AbiEncoder.encodeBalanceOf(ALICE),
                0L, 200_000L);

        assertEquals(1_000L, AbiEncoder.decodeUint256(aliceBal.getReturnData()),
                "Alice must have 1000 IST after transfer");
    }

    @Test
    void approve_thenTransferFrom_succeeds() {
        String bytecode = loadIstCoinBytecode();
        if (bytecode == null) {
            System.out.println("[SKIP] ERC-20 tests — ISTCoin.bin not found");
            return;
        }

        wsm.deployContract(WorldStateManager.GENESIS_DEPLOYER, CONTRACT_ADDR, bytecode);

        // Deployer → Alice: 5000 IST
        wsm.callContract(WorldStateManager.GENESIS_DEPLOYER, CONTRACT_ADDR,
                AbiEncoder.encodeTransfer(ALICE, 5_000L), 0L, 200_000L);

        // Alice approves Bob to spend 1000
        WorldStateManager.ExecutionResult approveResult = wsm.callContract(
                ALICE, CONTRACT_ADDR,
                AbiEncoder.encodeApprove(BOB, 1_000L),
                0L, 200_000L);
        assertTrue(approveResult.isSuccess(), "approve must succeed");

        // Bob calls transferFrom(Alice, Charlie, 500)
        WorldStateManager.ExecutionResult tfResult = wsm.callContract(
                BOB, CONTRACT_ADDR,
                AbiEncoder.encodeTransferFrom(ALICE, CHARLIE, 500L),
                0L, 200_000L);
        assertTrue(tfResult.isSuccess(), "transferFrom must succeed");

        // Charlie should now have 500 IST
        long charlieBal = AbiEncoder.decodeUint256(wsm.callContract(
                CHARLIE, CONTRACT_ADDR,
                AbiEncoder.encodeBalanceOf(CHARLIE),
                0L, 200_000L).getReturnData());
        assertEquals(500L, charlieBal);
    }

    @Test
    void approve_frontRunSafe_requiresZeroBeforeNonZero() {
        String bytecode = loadIstCoinBytecode();
        if (bytecode == null) {
            System.out.println("[SKIP] ERC-20 tests — ISTCoin.bin not found");
            return;
        }

        wsm.deployContract(WorldStateManager.GENESIS_DEPLOYER, CONTRACT_ADDR, bytecode);

        // Deployer → Alice: tokens
        wsm.callContract(WorldStateManager.GENESIS_DEPLOYER, CONTRACT_ADDR,
                AbiEncoder.encodeTransfer(ALICE, 10_000L), 0L, 200_000L);

        // First approve: 1000
        wsm.callContract(ALICE, CONTRACT_ADDR,
                AbiEncoder.encodeApprove(BOB, 1_000L), 0L, 200_000L);

        // Second approve to non-zero without resetting to 0 — must REVERT
        WorldStateManager.ExecutionResult badApprove = wsm.callContract(
                ALICE, CONTRACT_ADDR,
                AbiEncoder.encodeApprove(BOB, 2_000L),
                0L, 200_000L);
        assertFalse(badApprove.isSuccess(),
                "Approve to non-zero while current allowance is non-zero must revert (front-run protection)");

        // Reset to 0, then set to 2000 — must succeed
        wsm.callContract(ALICE, CONTRACT_ADDR,
                AbiEncoder.encodeApprove(BOB, 0L), 0L, 200_000L);
        WorldStateManager.ExecutionResult goodApprove = wsm.callContract(
                ALICE, CONTRACT_ADDR,
                AbiEncoder.encodeApprove(BOB, 2_000L), 0L, 200_000L);
        assertTrue(goodApprove.isSuccess(), "Approve to non-zero after reset to 0 must succeed");
    }

    @Test
    void callContract_failsForUndeployedContract() {
        WorldStateManager.ExecutionResult result = wsm.callContract(
                ALICE, "deadbeefdeadbeefdeadbeefdeadbeefdeadbeef",
                Bytes.EMPTY, 0L, 50_000L);
        assertFalse(result.isSuccess(), "Call to non-existent contract must fail");
        assertTrue(result.getErrorMessage().contains("not deployed"),
                "Error message must indicate contract is not deployed");
    }
}
