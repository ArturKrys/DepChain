package depchain.blockchain;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Loads and parses {@code config/genesis.json} into a {@link GenesisState}.
 *
 * <h2>Usage</h2>
 * <pre>{@code
 * GenesisState genesis = GenesisLoader.load(Path.of("config/genesis.json"));
 * genesis.validate();
 * // pass to EvmBlockchainService to initialise world state
 * }</pre>
 *
 * <h2>Address derivation</h2>
 * Addresses in the genesis are 40-char hex strings. The static helper
 * {@link #deriveAddress(PublicKey)} can be used to compute the address for a
 * given RSA public key: {@code hex(SHA-256(encoded key bytes)[12..31])}.
 * This lets you map cluster-config.json public keys to genesis addresses
 * without modifying any existing files.
 */
public final class GenesisLoader {

    private static final String DEFAULT_GENESIS_PATH = "config/genesis.json";

    private GenesisLoader() {}

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Loads genesis from the default path ({@code config/genesis.json}).
     */
    public static GenesisState loadDefault() throws IOException {
        return load(Path.of(DEFAULT_GENESIS_PATH));
    }

    /**
     * Loads genesis from the given path, parses it, and returns a {@link GenesisState}.
     * Does NOT validate the state — call {@link GenesisState#validate()} afterwards.
     */
    public static GenesisState load(Path genesisPath) throws IOException {
        Objects.requireNonNull(genesisPath, "genesisPath must not be null");
        try (Reader reader = Files.newBufferedReader(genesisPath)) {
            GenesisJson dto = new Gson().fromJson(reader, GenesisJson.class);
            return toGenesisState(dto);
        }
    }

    // -------------------------------------------------------------------------
    // Address derivation utility
    // -------------------------------------------------------------------------

    /**
     * Derives a 40-char hex blockchain address from an RSA public key.
     *
     * <p>Algorithm: {@code hex(SHA-256(publicKey.getEncoded())[12..31])}
     * — takes the last 20 bytes of the SHA-256 hash of the DER-encoded key,
     * which gives a 40-char hex address. This is deterministic and consistent
     * with how the genesis.json addresses should be computed.
     *
     * @param publicKey the RSA public key (from cluster-config.json)
     * @return 40-char lowercase hex address
     */
    public static String deriveAddress(PublicKey publicKey) {
        Objects.requireNonNull(publicKey, "publicKey must not be null");
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] hash = sha256.digest(publicKey.getEncoded());
            // Take last 20 bytes (bytes 12..31 of 32-byte SHA-256 hash)
            StringBuilder sb = new StringBuilder(40);
            for (int i = 12; i < 32; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 not available", e);
        }
    }

    // -------------------------------------------------------------------------
    // DTO -> domain mapping
    // -------------------------------------------------------------------------

    private static GenesisState toGenesisState(GenesisJson dto) {
        if (dto == null) throw new IllegalArgumentException("genesis.json is empty or invalid");

        List<GenesisState.AccountEntry> accounts = new ArrayList<>();
        if (dto.accounts != null) {
            for (AccountJson a : dto.accounts) {
                accounts.add(new GenesisState.AccountEntry(
                        normalizeAddress(a.address),
                        a.depCoinBalance,
                        a.label));
            }
        }

        List<GenesisState.IstCoinBalanceEntry> istBalances = new ArrayList<>();
        if (dto.istCoinBalances != null) {
            for (IstCoinBalanceJson b : dto.istCoinBalances) {
                istBalances.add(new GenesisState.IstCoinBalanceEntry(
                        normalizeAddress(b.address),
                        b.balance));
            }
        }

        Map<String, String> clientAddresses = new HashMap<>();
        if (dto.clientAddresses != null) {
            for (Map.Entry<String, String> e : dto.clientAddresses.entrySet()) {
                clientAddresses.put(e.getKey(), normalizeAddress(e.getValue()));
            }
        }

        String prevHash = dto.prevBlockHash != null
                ? dto.prevBlockHash
                : BlockRecord.GENESIS_PREV_HASH;

        return new GenesisState(
                dto.blockHeight,
                dto.timestamp,
                prevHash,
                normalizeAddress(dto.istCoinAddress),
                accounts,
                istBalances,
                clientAddresses);
    }

    /**
     * Normalises an address to lowercase, strips optional "0x" prefix.
     */
    private static String normalizeAddress(String address) {
        if (address == null) throw new IllegalArgumentException("null address in genesis.json");
        String stripped = address.startsWith("0x") || address.startsWith("0X")
                ? address.substring(2)
                : address;
        return stripped.toLowerCase();
    }

    // -------------------------------------------------------------------------
    // Gson DTOs (mirror of genesis.json structure)
    // -------------------------------------------------------------------------

    private static final class GenesisJson {
        @SerializedName("blockHeight")    long blockHeight;
        @SerializedName("timestamp")      long timestamp;
        @SerializedName("prevBlockHash")  String prevBlockHash;
        @SerializedName("istCoinAddress") String istCoinAddress;
        @SerializedName("accounts")       List<AccountJson> accounts;
        @SerializedName("istCoinBalances") List<IstCoinBalanceJson> istCoinBalances;
        @SerializedName("clientAddresses") Map<String, String> clientAddresses;
    }

    private static final class AccountJson {
        String address;
        @SerializedName("depCoinBalance") long depCoinBalance;
        String label;
    }

    private static final class IstCoinBalanceJson {
        String address;
        long balance;
    }
}
