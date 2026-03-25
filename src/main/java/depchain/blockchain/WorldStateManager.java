package depchain.blockchain;

import depchain.tx.AccountStateView;

import org.apache.tuweni.bytes.Bytes;
import org.hyperledger.besu.datatypes.Address;
import org.hyperledger.besu.datatypes.Wei;
import org.hyperledger.besu.evm.account.MutableAccount;
import org.hyperledger.besu.evm.fluent.EVMExecutor;
import org.hyperledger.besu.evm.fluent.SimpleWorld;
import org.hyperledger.besu.evm.frame.MessageFrame;
import org.hyperledger.besu.evm.internal.EvmConfiguration;
import org.hyperledger.besu.evm.tracing.OperationTracer;
import org.hyperledger.besu.evm.worldstate.WorldUpdater;

import java.util.Objects;

/**
 * Manages the EVM world state for DepChain Stage 2.
 *
 * <p>Wraps a Besu {@link SimpleWorld} (in-memory) and exposes the operations
 * needed by {@link EvmBlockchainService}:
 * <ul>
 *   <li>Account creation and DepCoin balance management.
 *   <li>Contract deployment (via creation bytecode).
 *   <li>Contract calls (via calldata + runtime code lookup).
 *   <li>Direct DepCoin transfers (no EVM needed for native transfers).
 *   <li>Fee deduction and nonce increment after each executed transaction.
 * </ul>
 *
 * <p>DepCoin is stored as the native Wei balance of each EVM account.
 * {@code 1 DepCoin base unit = 1 Wei} (purely a storage convention; both are just integers).
 *
 * <p>The EVM spec used is <b>CANCUN</b>, accessed via
 * {@link EVMExecutor#cancun(EvmConfiguration)}.
 */
public final class WorldStateManager implements AccountStateView {

    // -------------------------------------------------------------------------
    // Constants
    // -------------------------------------------------------------------------

    /** Gas limit for genesis initialisation transactions (very high, no real cost). */
    private static final long GENESIS_GAS = 10_000_000L;

    /**
     * Well-known genesis deployer address used only during genesis setup.
     * Not a real user account; balance/nonce irrelevant after genesis.
     */
    public static final String GENESIS_DEPLOYER = "0000000000000000000000000000000000000001";

    // -------------------------------------------------------------------------
    // State
    // -------------------------------------------------------------------------

    /** Root world state — persists across blocks. Never reverted after commit. */
    private final SimpleWorld world;

    // -------------------------------------------------------------------------
    // Constructor
    // -------------------------------------------------------------------------

    public WorldStateManager() {
        this.world = new SimpleWorld();
    }

    // -------------------------------------------------------------------------
    // AccountStateView (used by TransactionValidator)
    // -------------------------------------------------------------------------

    @Override
    public long getDepCoinBalance(String address) {
        var account = world.get(besuAddress(address));
        if (account == null) return 0L;
        return account.getBalance().toLong();
    }

    @Override
    public long getNextNonce(String address) {
        var account = world.get(besuAddress(address));
        return account == null ? 0L : account.getNonce();
    }

    // -------------------------------------------------------------------------
    // Account management (genesis & direct transfers)
    // -------------------------------------------------------------------------

    /**
     * Creates or updates a DepCoin balance for the given address.
     * Used during genesis bootstrap and for testing.
     */
    public void setDepCoinBalance(String address, long balance) {
        Address addr = besuAddress(address);
        MutableAccount account = world.getAccount(addr);
        if (account == null) {
            world.createAccount(addr, 0L, Wei.of(balance));
        } else {
            account.setBalance(Wei.of(balance));
        }
    }

    /**
     * Transfers DepCoin directly between two accounts (no EVM needed for native transfers).
     * Caller must have already validated that the sender has sufficient balance.
     */
    public void transferDepCoin(String from, String to, long amount) {
        if (amount == 0) return;
        MutableAccount sender    = getOrCreate(besuAddress(from));
        MutableAccount recipient = getOrCreate(besuAddress(to));
        sender.decrementBalance(Wei.of(amount));
        recipient.incrementBalance(Wei.of(amount));
    }

    /**
     * Deducts the gas fee from the sender and increments the account nonce.
     * Called after every transaction (successful or not).
     */
    public void chargeGasAndIncrementNonce(String from, long gasPrice, long gasUsed) {
        MutableAccount account = getOrCreate(besuAddress(from));
        long fee = gasPrice * gasUsed;
        account.decrementBalance(Wei.of(fee));
        account.incrementNonce();
    }

    // -------------------------------------------------------------------------
    // Contract deployment
    // -------------------------------------------------------------------------

    /**
     * Deploys a contract by executing its creation bytecode.
     *
     * <p>After this call, the contract is available at {@code contractAddress} in
     * the world state with its runtime code stored by the ContractCreationProcessor.
     *
     * @param deployerAddress  address that deploys the contract (pays no gas during genesis)
     * @param contractAddress  address where the contract will be stored
     * @param creationBytecode hex-encoded creation bytecode (from {@code ISTCoin.bin})
     * @return execution result containing success flag and gasUsed
     */
    public ExecutionResult deployContract(String deployerAddress,
                                          String contractAddress,
                                          String creationBytecode) {
        Address deployer = besuAddress(deployerAddress);
        Address contract = besuAddress(contractAddress);
        Bytes   initCode = Bytes.fromHexString(
                creationBytecode.startsWith("0x") ? creationBytecode : creationBytecode);

        getOrCreate(deployer);

        ExecutionTracer tracer  = new ExecutionTracer(GENESIS_GAS);
        WorldUpdater    updater = world.updater();

        EVMExecutor.cancun(EvmConfiguration.DEFAULT)
                .worldUpdater(updater)
                .sender(deployer)
                .receiver(contract)
                .contract(contract)
                .gas(GENESIS_GAS)
                .code(initCode)
                .callData(Bytes.EMPTY)
                .ethValue(Wei.ZERO)
                .messageFrameType(MessageFrame.Type.CONTRACT_CREATION)
                .tracer(tracer)
                .commitWorldState(false)
                .execute();

        if (tracer.isSuccess()) {
            updater.commit();
        }

        return new ExecutionResult(tracer.isSuccess(), tracer.getGasUsed(), tracer.getReturnData());
    }

    // -------------------------------------------------------------------------
    // Contract calls
    // -------------------------------------------------------------------------

    /**
     * Calls a deployed contract.
     *
     * <p>Loads the contract's runtime code from the world state, then executes
     * the call via the EVM. State changes are committed only on success.
     *
     * @param sender          caller address
     * @param contractAddress target contract address (must already be deployed)
     * @param calldata        ABI-encoded function selector + arguments
     * @param value           DepCoin value transferred with the call (usually 0 for ERC-20)
     * @param gasLimit        max gas for this call
     * @return execution result (success, gasUsed, returnData with ABI-encoded result)
     */
    public ExecutionResult callContract(String sender,
                                        String contractAddress,
                                        Bytes calldata,
                                        long value,
                                        long gasLimit) {
        Address from     = besuAddress(sender);
        Address contract = besuAddress(contractAddress);

        var contractAccount = world.get(contract);
        if (contractAccount == null) {
            return ExecutionResult.failure(gasLimit, "contract not deployed: " + contractAddress);
        }
        Bytes code = contractAccount.getCode();

        getOrCreate(from);

        ExecutionTracer tracer  = new ExecutionTracer(gasLimit);
        WorldUpdater    updater = world.updater();

        EVMExecutor.cancun(EvmConfiguration.DEFAULT)
                .worldUpdater(updater)
                .sender(from)
                .receiver(contract)
                .contract(contract)
                .gas(gasLimit)
                .code(code)
                .callData(calldata)
                .ethValue(Wei.of(value))
                .messageFrameType(MessageFrame.Type.MESSAGE_CALL)
                .tracer(tracer)
                .commitWorldState(false)
                .execute();

        if (tracer.isSuccess()) {
            updater.commit();
        }

        return new ExecutionResult(tracer.isSuccess(), tracer.getGasUsed(), tracer.getReturnData());
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private MutableAccount getOrCreate(Address address) {
        MutableAccount account = world.getAccount(address);
        if (account == null) {
            account = world.createAccount(address, 0L, Wei.ZERO);
        }
        return account;
    }

    /**
     * Converts a 40-char hex string (with or without 0x prefix) to a Besu {@link Address}.
     */
    static Address besuAddress(String hex40) {
        Objects.requireNonNull(hex40, "address must not be null");
        String normalised = hex40.startsWith("0x") ? hex40 : "0x" + hex40;
        return Address.fromHexString(normalised);
    }

    // -------------------------------------------------------------------------
    // ExecutionResult
    // -------------------------------------------------------------------------

    /**
     * Result of an EVM execution: success flag, gas consumed, and return data.
     */
    public static final class ExecutionResult {
        private final boolean success;
        private final long    gasUsed;
        private final Bytes   returnData;
        private final String  errorMessage;

        public ExecutionResult(boolean success, long gasUsed, Bytes returnData) {
            this.success      = success;
            this.gasUsed      = gasUsed;
            this.returnData   = returnData != null ? returnData : Bytes.EMPTY;
            this.errorMessage = success ? "" : "EVM execution failed";
        }

        private ExecutionResult(boolean success, long gasUsed, String errorMessage) {
            this.success      = success;
            this.gasUsed      = gasUsed;
            this.returnData   = Bytes.EMPTY;
            this.errorMessage = errorMessage;
        }

        public static ExecutionResult failure(long gasUsed, String reason) {
            return new ExecutionResult(false, gasUsed, reason);
        }

        public boolean isSuccess()       { return success; }
        public long    getGasUsed()      { return gasUsed; }
        public Bytes   getReturnData()   { return returnData; }
        public String  getErrorMessage() { return errorMessage; }
    }

    // -------------------------------------------------------------------------
    // Gas-capturing OperationTracer
    // -------------------------------------------------------------------------

    /**
     * Captures the final gas remaining and execution state from the top-level
     * message frame when it completes.
     */
    private static final class ExecutionTracer implements OperationTracer {

        private final long initialGas;
        private long    gasUsed   = 0;
        private boolean success   = false;
        private Bytes   returnData = Bytes.EMPTY;
        private int     depth     = 0;

        ExecutionTracer(long initialGas) {
            this.initialGas = initialGas;
        }

        @Override
        public void traceContextEnter(MessageFrame frame) {
            depth++;
        }

        @Override
        public void traceContextExit(MessageFrame frame) {
            depth--;
            if (depth == 0) {
                long remaining  = frame.getRemainingGas();
                this.gasUsed    = initialGas - remaining;
                this.returnData = frame.getReturnData();
                MessageFrame.State state = frame.getState();
                this.success    = (state == MessageFrame.State.COMPLETED_SUCCESS
                                || state == MessageFrame.State.CODE_SUCCESS);
            }
        }

        public boolean isSuccess()     { return success; }
        public long    getGasUsed()    { return gasUsed; }
        public Bytes   getReturnData() { return returnData; }
    }
}
