package depchain.demo;

import depchain.blockchain.AbiEncoder;
import depchain.blockchain.BlockRecord;
import depchain.blockchain.EvmBlockchainService;
import depchain.blockchain.BlockStore;
import depchain.blockchain.GenesisLoader;
import depchain.blockchain.GenesisState;
import depchain.crypto.JavaCryptoProvider;
import depchain.tx.Transaction;
import depchain.tx.TransactionCodec;
import depchain.tx.TransactionReceipt;
import depchain.tx.TransactionSigner;
import depchain.tx.TransactionValidator;
import depchain.tx.TxErrorCode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Stage 2 demo application: Byzantine client defences.
 *
 * <p>Runs entirely in-process (no real network). The consensus proposer is wired
 * directly to {@code onDecide} so each submitted transaction is decided synchronously,
 * allowing clear observation of every outcome.
 *
 * <h2>Scenarios demonstrated</h2>
 * <ol>
 *   <li>Honest DepCoin transfer (Alice → Bob) — committed.
 *   <li>Honest IST Coin ERC-20 transfer (Alice → Bob) — committed.
 *   <li>Attack: unknown sender (address not in public-key registry) → INVALID_SIGNATURE,
 *       rejected <em>before</em> reaching consensus.
 *   <li>Attack: tampered signature (MITM bit-flip) → INVALID_SIGNATURE,
 *       rejected <em>before</em> reaching consensus.
 *   <li>Attack: replay / stale nonce → NONCE_MISMATCH,
 *       rejected <em>before</em> reaching consensus.
 *   <li>Attack: fee exhaustion (gasPrice × gasLimit > balance) → INSUFFICIENT_BALANCE,
 *       rejected <em>before</em> reaching consensus.
 *   <li>Attack: Approval Frontrunning — Alice has approved Bob 1000 IST; she tries to
 *       increase the allowance directly to 2000 IST without first resetting to 0.
 *       The frontrun-safe ERC-20 contract reverts this at the EVM level → EXECUTION_FAILED.
 * </ol>
 *
 * <p>Run with:
 * <pre>mvn exec:java "-Dexec.mainClass=depchain.demo.DemoStage2Byzantine"</pre>
 */
public class DemoStage2Byzantine {

    // ── Genesis constants ────────────────────────────────────────────────────
    private static final String IST_COIN_ADDRESS = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final long   INITIAL_DEPCOIN  = 5_000_000L;
    private static final long   INITIAL_IST      = 10_000L;

    // ── In-process state ─────────────────────────────────────────────────────
    private static JavaCryptoProvider   crypto;
    private static TransactionSigner    signer;
    private static EvmBlockchainService service;

    private static KeyPair aliceKeys;
    private static KeyPair bobKeys;
    private static String  alice;
    private static String  bob;

    // ── Result counters ──────────────────────────────────────────────────────
    private static int passed = 0;
    private static int failed = 0;

    // ── Entry point ───────────────────────────────────────────────────────────

    public static void main(String[] args) throws Exception {
        // Use a temp directory so demo data never pollutes data/blocks/
        Path tmpBlocks = Files.createTempDirectory("depchain-demo-stage2-");

        try {
            banner();
            setup(tmpBlocks);

            section("HONEST TRANSACTIONS");
            demoHonestDepCoinTransfer();
            demoHonestIstCoinTransfer();

            section("BYZANTINE CLIENT ATTACKS  (all must be rejected or reverted)");
            demoAttackUnknownSender();
            demoAttackTamperedSignature();
            demoAttackReplayNonce();
            demoAttackInsufficientBalance();
            demoAttackApprovalFrontrunning();

            summary();

        } finally {
            cleanup(tmpBlocks);
        }
    }

    // ── Setup ─────────────────────────────────────────────────────────────────

    private static void setup(Path tmpBlocks) throws Exception {
        crypto    = new JavaCryptoProvider();
        signer    = new TransactionSigner(crypto);

        aliceKeys = JavaCryptoProvider.generateKeyPair();
        bobKeys   = JavaCryptoProvider.generateKeyPair();
        alice     = GenesisLoader.deriveAddress(aliceKeys.getPublic());
        bob       = GenesisLoader.deriveAddress(bobKeys.getPublic());

        // Build genesis: funded EOA accounts + IST Coin distributed to Alice
        GenesisState genesis = new GenesisState(
                0L,
                System.currentTimeMillis(),
                BlockRecord.GENESIS_PREV_HASH,
                IST_COIN_ADDRESS,
                List.of(
                        new GenesisState.AccountEntry(alice, INITIAL_DEPCOIN, "alice"),
                        new GenesisState.AccountEntry(bob,   INITIAL_DEPCOIN, "bob")
                ),
                List.of(new GenesisState.IstCoinBalanceEntry(alice, INITIAL_IST)),
                Map.of("0", alice, "1", bob)
        );

        // Wire service with a temp BlockStore so no files survive the demo
        service = new EvmBlockchainService(new BlockStore(tmpBlocks));
        service.initFromGenesis(genesis);

        Map<String, PublicKey> keyMap = Map.of(
                alice, aliceKeys.getPublic(),
                bob,   bobKeys.getPublic()
        );
        service.setValidator(new TransactionValidator(crypto, keyMap::get, service));

        // Wire proposer to onDecide synchronously — simulates single-node consensus
        // Each submitTransaction() returns immediately; receipt is available instantly.
        service.setProposer(value -> service.onDecide(value));

        System.out.println("Genesis initialised:");
        System.out.printf("  alice = ...%s  DepCoin=%,d  IST=%,d%n",
                alice.substring(32), INITIAL_DEPCOIN, INITIAL_IST);
        System.out.printf("  bob   = ...%s  DepCoin=%,d%n",
                bob.substring(32), INITIAL_DEPCOIN);
        System.out.printf("  ISTCoin contract = ...%s%n%n", IST_COIN_ADDRESS.substring(32));
    }

    // ── Honest scenarios ──────────────────────────────────────────────────────

    /** Scenario 1 — plain DepCoin transfer. */
    private static void demoHonestDepCoinTransfer() {
        System.out.println("[1] Honest DepCoin transfer: Alice → Bob  (100 DepCoin)");
        try {
            long balBefore = service.getDepCoinBalance(alice);
            long nonce     = service.getNextNonce(alice);

            Transaction tx = signer.signTransfer(
                    alice, bob, 100L, nonce, 1L, 21_000L, aliceKeys.getPrivate());

            TransactionReceipt r = submitAndWait(tx);

            if (r != null && r.isCommitted()) {
                System.out.printf("  PASS — committed. gasUsed=%d feePaid=%d  "
                        + "Alice balance: %,d → %,d%n",
                        r.getGasUsed(), r.getFeePaid(),
                        balBefore, service.getDepCoinBalance(alice));
                pass();
            } else {
                fail("Expected COMMITTED, got " + status(r));
            }
        } catch (Exception e) {
            fail("Exception: " + e.getMessage());
        }
    }

    /** Scenario 2 — ERC-20 IST Coin transfer via smart contract call. */
    private static void demoHonestIstCoinTransfer() {
        System.out.println("[2] Honest IST Coin transfer: Alice → Bob  (500 IST)");
        try {
            long nonce    = service.getNextNonce(alice);
            byte[] calldata = AbiEncoder.encodeTransfer(bob, 500L).toArrayUnsafe();

            Transaction tx = signer.signContractCall(
                    alice, IST_COIN_ADDRESS, calldata,
                    nonce, 1L, 200_000L, aliceKeys.getPrivate());

            TransactionReceipt r = submitAndWait(tx);

            if (r != null && r.isCommitted()) {
                System.out.printf("  PASS — committed. gasUsed=%d feePaid=%d%n",
                        r.getGasUsed(), r.getFeePaid());
                pass();
            } else {
                fail("Expected COMMITTED, got " + status(r));
            }
        } catch (Exception e) {
            fail("Exception: " + e.getMessage());
        }
    }

    // ── Byzantine attack scenarios ────────────────────────────────────────────

    /**
     * Attack 3 — Mallory generates fresh keys but her address is unknown to the node.
     * The validator finds no public key registered for her address → INVALID_SIGNATURE.
     */
    private static void demoAttackUnknownSender() {
        System.out.println("[3] ATTACK — unknown sender (address not in key registry)");
        System.out.println("    Mallory generates fresh keys and attempts a DepCoin transfer.");
        try {
            KeyPair malloryKeys = JavaCryptoProvider.generateKeyPair();
            String  mallory     = GenesisLoader.deriveAddress(malloryKeys.getPublic());

            Transaction tx = signer.signTransfer(
                    mallory, bob, 100L, 0L, 1L, 21_000L, malloryKeys.getPrivate());

            expectPreConsensusRejection(service.submitTransaction(tx),
                    TxErrorCode.INVALID_SIGNATURE);
        } catch (Exception e) {
            fail("Exception: " + e.getMessage());
        }
    }

    /**
     * Attack 4 — An honest transaction from Alice is intercepted in-transit and
     * a bit is flipped in the signature. The validator rejects it → INVALID_SIGNATURE.
     */
    private static void demoAttackTamperedSignature() {
        System.out.println("[4] ATTACK — tampered signature (MITM bit-flip)");
        System.out.println("    Attacker intercepts Alice's tx and modifies one signature byte.");
        try {
            long nonce = service.getNextNonce(alice);
            Transaction original = signer.signTransfer(
                    alice, bob, 10L, nonce, 1L, 21_000L, aliceKeys.getPrivate());

            byte[] badSig = original.getSignature().clone();
            badSig[0] ^= (byte) 0xFF;

            Transaction tampered = Transaction.builder()
                    .txId(original.getTxId())
                    .from(original.getFrom())
                    .to(original.getTo())
                    .value(original.getValue())
                    .input(original.getInput())
                    .nonce(original.getNonce())
                    .gasPrice(original.getGasPrice())
                    .gasLimit(original.getGasLimit())
                    .signature(badSig)
                    .build();

            expectPreConsensusRejection(service.submitTransaction(tampered),
                    TxErrorCode.INVALID_SIGNATURE);
        } catch (Exception e) {
            fail("Exception: " + e.getMessage());
        }
    }

    /**
     * Attack 5 — Replay attack: Alice's nonce 0 was already consumed by the first honest
     * transaction. Resending a tx with nonce 0 must be rejected → NONCE_MISMATCH.
     */
    private static void demoAttackReplayNonce() {
        System.out.println("[5] ATTACK — replay attack (stale nonce)");
        long expected = service.getNextNonce(alice);
        System.out.printf("    Alice's current expected nonce = %d; "
                + "attacker replays nonce 0 (already consumed).%n", expected);
        try {
            // Nonce 0 was used by scenario 1; expected is >= 2.
            Transaction replay = signer.signTransfer(
                    alice, bob, 10L, 0L, 1L, 21_000L, aliceKeys.getPrivate());

            expectPreConsensusRejection(service.submitTransaction(replay),
                    TxErrorCode.NONCE_MISMATCH);
        } catch (Exception e) {
            fail("Exception: " + e.getMessage());
        }
    }

    /**
     * Attack 6 — Fee exhaustion: gasPrice × gasLimit is orders of magnitude larger
     * than Alice's entire balance → INSUFFICIENT_BALANCE.
     */
    private static void demoAttackInsufficientBalance() {
        System.out.println("[6] ATTACK — fee exhaustion (gasPrice × gasLimit ≫ balance)");
        long balance = service.getDepCoinBalance(alice);
        long nonce   = service.getNextNonce(alice);
        System.out.printf("    Alice balance = %,d DepCoin; "
                + "attacker sets gasPrice=1,000,000 gasLimit=10,000,000.%n", balance);
        try {
            Transaction tx = signer.signTransfer(
                    alice, bob, 0L, nonce, 1_000_000L, 10_000_000L, aliceKeys.getPrivate());

            expectPreConsensusRejection(service.submitTransaction(tx),
                    TxErrorCode.INSUFFICIENT_BALANCE);
        } catch (Exception e) {
            fail("Exception: " + e.getMessage());
        }
    }

    /**
     * Attack 7 — Approval Frontrunning.
     *
     * <p>Step A: Alice approves Bob to spend 1000 IST → committed.
     * <p>Step B: Alice then immediately calls {@code approve(bob, 2000)} to increase the
     * allowance WITHOUT first resetting it to 0. A malicious Bob would have been able to
     * call {@code transferFrom} between Step A and the reset, stealing 1000 IST before
     * Alice's new approval took effect. The frontrun-safe contract blocks this by
     * requiring the existing allowance to be 0 when setting a new non-zero value.
     * The EVM reverts → EXECUTION_FAILED (post-consensus defence).
     */
    private static void demoAttackApprovalFrontrunning() {
        System.out.println("[7] ATTACK — Approval Frontrunning");
        System.out.println("    Step A: Alice approves Bob to spend 1000 IST (should commit).");
        try {
            // Step A: approve 1000
            long nonce = service.getNextNonce(alice);
            Transaction approve1000 = signer.signContractCall(
                    alice, IST_COIN_ADDRESS,
                    AbiEncoder.encodeApprove(bob, 1_000L).toArrayUnsafe(),
                    nonce, 1L, 200_000L, aliceKeys.getPrivate());
            TransactionReceipt rA = submitAndWait(approve1000);

            if (rA == null || !rA.isCommitted()) {
                fail("Step A expected COMMITTED, got " + status(rA));
                return;
            }
            System.out.println("    Step A: PASS — approved. allowance[Alice→Bob] = 1000 IST.");

            // Step B: attempt approve 2000 without first resetting to 0
            System.out.println("    Step B: Alice calls approve(bob, 2000) without resetting"
                    + " — frontrunning attempt.");
            nonce = service.getNextNonce(alice);
            Transaction approve2000 = signer.signContractCall(
                    alice, IST_COIN_ADDRESS,
                    AbiEncoder.encodeApprove(bob, 2_000L).toArrayUnsafe(),
                    nonce, 1L, 200_000L, aliceKeys.getPrivate());
            // submitTransaction accepts this (valid sig/nonce/balance) → enters consensus
            service.submitTransaction(approve2000);
            TransactionReceipt rB = service.getReceipt(approve2000.getTxId());

            if (rB != null
                    && rB.getStatus() == TransactionReceipt.Status.REJECTED
                    && rB.getErrorCode() == TxErrorCode.EXECUTION_FAILED) {
                System.out.println("    Step B: PASS — EVM reverted the double-approve. "
                        + "Frontrunning blocked. Allowance unchanged.");
                pass();
            } else {
                fail("Step B expected EVM revert (EXECUTION_FAILED), got " + status(rB));
            }
        } catch (Exception e) {
            fail("Exception: " + e.getMessage());
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * Submits a transaction and returns the receipt.
     * For honest txs the in-process proposer calls onDecide synchronously,
     * so the receipt is stored by the time submitTransaction returns.
     */
    private static TransactionReceipt submitAndWait(Transaction tx) {
        TransactionReceipt r = service.submitTransaction(tx);
        if (r != null) return r;                      // immediate rejection
        return service.getReceipt(tx.getTxId());       // committed via sync proposer
    }

    private static void expectPreConsensusRejection(TransactionReceipt r, TxErrorCode expected) {
        if (r != null
                && r.getStatus() == TransactionReceipt.Status.REJECTED
                && r.getErrorCode() == expected) {
            System.out.printf("  PASS — rejected pre-consensus: %s%n", expected);
            pass();
        } else {
            fail("Expected pre-consensus REJECTED/" + expected + ", got " + status(r));
        }
    }

    private static String status(TransactionReceipt r) {
        if (r == null) return "null";
        return r.getStatus() + (r.getErrorCode() != TxErrorCode.NONE
                ? "/" + r.getErrorCode() : "");
    }

    private static void pass()            { passed++; }
    private static void fail(String msg)  { System.out.println("  FAIL — " + msg); failed++; }

    private static void banner() {
        System.out.println("=================================================================");
        System.out.println("  DepChain Stage 2 Demo — Byzantine Client Defence");
        System.out.println("=================================================================");
        System.out.println();
    }

    private static void section(String title) {
        System.out.println();
        System.out.println("-----------------------------------------------------------------");
        System.out.println("  " + title);
        System.out.println("-----------------------------------------------------------------");
    }

    private static void summary() {
        System.out.println();
        System.out.println("=================================================================");
        System.out.printf("  Results: %d/%d scenarios passed.%n", passed, passed + failed);
        System.out.println("=================================================================");
        if (failed > 0) {
            System.err.println("DEMO FAILED: " + failed + " scenario(s) did not behave as expected.");
            System.exit(1);
        }
        System.out.println("=== Demo finished successfully ===");
    }

    private static void cleanup(Path tmpDir) {
        try (var walk = Files.walk(tmpDir)) {
            walk.sorted(Comparator.reverseOrder())
                .forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
        } catch (IOException ignored) {}
    }
}
