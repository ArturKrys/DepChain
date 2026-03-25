package depchain.blockchain;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Parsed representation of the genesis block configuration.
 *
 * <p>Produced by {@link GenesisLoader} from {@code config/genesis.json}.
 * Consumed by the {@code EvmBlockchainService} (step 5) to initialise the world state
 * before the first transaction is processed.
 *
 * <p>All nodes MUST load the same genesis file to start with identical state.
 */
public final class GenesisState {

    // -------------------------------------------------------------------------
    // Nested types (mirror of the JSON structure)
    // -------------------------------------------------------------------------

    /**
     * An externally owned account (EOA) defined in the genesis.
     * Holds a DepCoin balance (native currency).
     */
    public static final class AccountEntry {
        /** 40-char hex address (20 bytes, no 0x prefix). */
        private final String address;
        /** Initial DepCoin balance in base units. */
        private final long depCoinBalance;
        /** Human-readable label (e.g. "client-0"); informational only. */
        private final String label;

        public AccountEntry(String address, long depCoinBalance, String label) {
            this.address        = Objects.requireNonNull(address);
            this.depCoinBalance = depCoinBalance;
            this.label          = label != null ? label : "";
        }

        public String getAddress()        { return address; }
        public long   getDepCoinBalance() { return depCoinBalance; }
        public String getLabel()          { return label; }

        @Override
        public String toString() {
            return "AccountEntry{address=" + address + ", depCoin=" + depCoinBalance + ", label=" + label + "}";
        }
    }

    /**
     * Initial IST Coin token balance for one address.
     * These are injected directly into the contract's storage during genesis
     * (no EVM transfer is needed — bootstrapped by the world-state initialiser).
     */
    public static final class IstCoinBalanceEntry {
        /** 40-char hex address. */
        private final String address;
        /** Balance in IST base units (1 IST = 100 units, 2 decimals). */
        private final long balance;

        public IstCoinBalanceEntry(String address, long balance) {
            this.address = Objects.requireNonNull(address);
            this.balance = balance;
        }

        public String getAddress() { return address; }
        public long   getBalance() { return balance; }

        @Override
        public String toString() {
            return "IstCoinBalanceEntry{address=" + address + ", balance=" + balance + "}";
        }
    }

    // -------------------------------------------------------------------------
    // Fields
    // -------------------------------------------------------------------------

    private final long                    blockHeight;
    private final long                    timestamp;
    private final String                  prevBlockHash;
    private final String                  istCoinAddress;
    private final List<AccountEntry>      accounts;
    private final List<IstCoinBalanceEntry> istCoinBalances;

    /**
     * Maps client id (as String, matching cluster-config.json) -> blockchain address.
     * Used by clients to know their own address without re-deriving it from the public key.
     */
    private final Map<String, String> clientAddresses;

    // -------------------------------------------------------------------------
    // Constructor
    // -------------------------------------------------------------------------

    public GenesisState(long blockHeight,
                        long timestamp,
                        String prevBlockHash,
                        String istCoinAddress,
                        List<AccountEntry> accounts,
                        List<IstCoinBalanceEntry> istCoinBalances,
                        Map<String, String> clientAddresses) {
        this.blockHeight      = blockHeight;
        this.timestamp        = timestamp;
        this.prevBlockHash    = Objects.requireNonNull(prevBlockHash);
        this.istCoinAddress   = Objects.requireNonNull(istCoinAddress);
        this.accounts         = Collections.unmodifiableList(Objects.requireNonNull(accounts));
        this.istCoinBalances  = Collections.unmodifiableList(Objects.requireNonNull(istCoinBalances));
        this.clientAddresses  = Collections.unmodifiableMap(Objects.requireNonNull(clientAddresses));
    }

    // -------------------------------------------------------------------------
    // Accessors
    // -------------------------------------------------------------------------

    public long                       getBlockHeight()      { return blockHeight; }
    public long                       getTimestamp()        { return timestamp; }
    public String                     getPrevBlockHash()    { return prevBlockHash; }
    public String                     getIstCoinAddress()   { return istCoinAddress; }
    public List<AccountEntry>         getAccounts()         { return accounts; }
    public List<IstCoinBalanceEntry>  getIstCoinBalances()  { return istCoinBalances; }
    public Map<String, String>        getClientAddresses()  { return clientAddresses; }

    /**
     * Returns the blockchain address for the given client id, or {@code null} if not found.
     *
     * @param clientId numeric client id from cluster-config.json
     */
    public String getAddressForClient(int clientId) {
        return clientAddresses.get(String.valueOf(clientId));
    }

    // -------------------------------------------------------------------------
    // Validation
    // -------------------------------------------------------------------------

    /**
     * Checks basic consistency of the genesis state.
     * Throws {@link IllegalStateException} if any invariant is violated.
     */
    public void validate() {
        if (blockHeight != 0) {
            throw new IllegalStateException("Genesis blockHeight must be 0, got: " + blockHeight);
        }
        if (!BlockRecord.GENESIS_PREV_HASH.equals(prevBlockHash)) {
            throw new IllegalStateException("Genesis prevBlockHash must be all zeros");
        }

        // IST Coin total supply = 100_000_000 * 10^2 = 10_000_000_000
        final long MAX_SUPPLY = 10_000_000_000L;
        long totalIst = 0;
        for (IstCoinBalanceEntry e : istCoinBalances) {
            if (e.getBalance() < 0) {
                throw new IllegalStateException("Negative IST balance for: " + e.getAddress());
            }
            totalIst += e.getBalance();
        }
        if (totalIst > MAX_SUPPLY) {
            throw new IllegalStateException(
                    "Total IST genesis balances (" + totalIst + ") exceed max supply (" + MAX_SUPPLY + ")");
        }

        for (AccountEntry a : accounts) {
            if (a.getDepCoinBalance() < 0) {
                throw new IllegalStateException("Negative DepCoin balance for: " + a.getAddress());
            }
            if (a.getAddress() == null || a.getAddress().length() != 40) {
                throw new IllegalStateException("Invalid address (must be 40 hex chars): " + a.getAddress());
            }
        }
    }

    @Override
    public String toString() {
        return "GenesisState{blockHeight=" + blockHeight
                + ", accounts=" + accounts.size()
                + ", istCoinAddress=" + istCoinAddress
                + ", istCoinBalances=" + istCoinBalances.size()
                + "}";
    }
}
