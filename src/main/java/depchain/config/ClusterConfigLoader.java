package depchain.config;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import depchain.crypto.PemKeyLoader;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Loads cluster-config.json and builds a {@link SystemConfig} for a given server or client id.
 * Key paths in the JSON are resolved relative to the current working directory (project root).
 */
public final class ClusterConfigLoader {

    private final Path configPath;

    public ClusterConfigLoader(Path configPath) {
        this.configPath = Objects.requireNonNull(configPath);
    }

    /**
     * Load cluster config and build SystemConfig for the server with the given id.
     *
     * @param serverId id of this server (must exist in config "servers")
     * @return SystemConfig for that server
     */
    public SystemConfig loadForServer(int serverId) throws IOException {
        ClusterConfigFile file = parseConfig();
        return buildSystemConfig(file.servers, serverId, "server");
    }

    /**
     * Load cluster config and build SystemConfig for the client with the given id.
     * Clients are not consensus members; this is for future client-side config (e.g. which servers to talk to).
     *
     * @param clientId id of this client (must exist in config "clients")
     * @return system config view for that client (e.g. server list only)
     */
    public SystemConfig loadForClient(int clientId) throws IOException {
        ClusterConfigFile file = parseConfig();
        if (file.clients == null || file.clients.isEmpty()) {
            throw new IllegalArgumentException("No clients defined in " + configPath);
        }

        ClusterNodeEntry clientEntry = null;
        for (ClusterNodeEntry c : file.clients) {
            if (c.id == clientId) {
                clientEntry = c;
                break;
            }
        }
        if (clientEntry == null) {
            throw new IllegalArgumentException("No client with id " + clientId + " in " + configPath);
        }

        if (file.servers == null || file.servers.isEmpty()) {
            throw new IllegalArgumentException("No servers defined in " + configPath);
        }

        List<NodeInfo> serverNodes = new ArrayList<>();
        for (ClusterNodeEntry e : file.servers) {
            PublicKey pub = PemKeyLoader.loadPublicKey(Path.of(e.publicKeyPath));
            serverNodes.add(new NodeInfo(e.id,
                    new java.net.InetSocketAddress(e.host, e.port),
                    pub));
        }

        int n = serverNodes.size();
        int f = (n - 1) / 3;
        // For clients we reuse SystemConfig as a read-only view over the server membership.
        // localId/privateKey are not used by the current client implementation, so we pass
        // the client id and a null private key.
        return new SystemConfig(n, f, serverNodes, clientId, null);
    }

    /**
     * Loads all known public keys (servers + clients) and returns a map of
     * {@code address → PublicKey} where each address is derived from the public key via
     * {@code hex(SHA-256(encodedKey)[12..31])}.
     *
     * <p>Used by {@code NodeServer} to build the public-key lookup function for
     * {@link depchain.tx.TransactionValidator}.
     */
    public Map<String, PublicKey> loadAllPublicKeysByAddress() throws IOException {
        ClusterConfigFile file = parseConfig();
        Map<String, PublicKey> result = new HashMap<>();
        if (file.servers != null) {
            for (ClusterNodeEntry e : file.servers) {
                PublicKey pub = PemKeyLoader.loadPublicKey(Path.of(e.publicKeyPath));
                result.put(deriveAddress(pub), pub);
            }
        }
        if (file.clients != null) {
            for (ClusterNodeEntry e : file.clients) {
                if (e.publicKeyPath != null && !e.publicKeyPath.isBlank()) {
                    PublicKey pub = PemKeyLoader.loadPublicKey(Path.of(e.publicKeyPath));
                    result.put(deriveAddress(pub), pub);
                }
            }
        }
        return result;
    }

    /** Derives a 40-char hex address from a public key: hex(SHA-256(encoded)[12..31]). */
    private static String deriveAddress(PublicKey publicKey) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(publicKey.getEncoded());
            StringBuilder sb = new StringBuilder(40);
            for (int i = 12; i < 32; i++) sb.append(String.format("%02x", hash[i]));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 unavailable", e);
        }
    }

    private ClusterConfigFile parseConfig() throws IOException {
        try (Reader r = Files.newBufferedReader(configPath)) {
            return new Gson().fromJson(r, ClusterConfigFile.class);
        }
    }

    private SystemConfig buildSystemConfig(List<ClusterNodeEntry> entries, int localId, String role) throws IOException {
        if (entries == null || entries.isEmpty()) {
            throw new IllegalArgumentException("No " + role + "s defined in " + configPath);
        }
        List<NodeInfo> members = new ArrayList<>();
        PrivateKey localPrivateKey = null;

        for (ClusterNodeEntry e : entries) {
            PublicKey pub = PemKeyLoader.loadPublicKey(Path.of(e.publicKeyPath));
            members.add(new NodeInfo(e.id, new java.net.InetSocketAddress(e.host, e.port), pub));
            if (e.id == localId) {
                localPrivateKey = PemKeyLoader.loadPrivateKey(Path.of(e.privateKeyPath));
            }
        }

        if (localPrivateKey == null) {
            throw new IllegalArgumentException("No " + role + " with id " + localId + " in " + configPath);
        }

        int n = members.size();
        int f = (n - 1) / 3;
        return new SystemConfig(n, f, members, localId, localPrivateKey);
    }

    /** DTO for cluster-config.json root. */
    private static class ClusterConfigFile {
        int n;
        int c;
        @SerializedName("basePort")
        int basePort;
        List<ClusterNodeEntry> servers;
        List<ClusterNodeEntry> clients;
    }

    /** DTO for each server/client entry. */
    private static class ClusterNodeEntry {
        int id;
        String host;
        int port;
        @SerializedName("publicKeyPath")
        String publicKeyPath;
        @SerializedName("privateKeyPath")
        String privateKeyPath;
    }
}
