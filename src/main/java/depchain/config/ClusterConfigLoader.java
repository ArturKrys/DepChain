package depchain.config;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

import java.io.IOException;
import java.io.Reader;

import java.nio.file.Files;
import java.nio.file.Path;

import java.security.PrivateKey;
import java.security.PublicKey;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import depchain.crypto.PemKeyLoader;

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
    public SystemConfig loadForServer(int serverId) throws Exception {
        ClusterConfigFile file = parseConfig();
        return buildSystemConfigWithClients(file.servers, file.clients, serverId);
    }

    /**
     * Load cluster config and build SystemConfig for the client with the given id.
     * Clients are not consensus members; this is for future client-side config (e.g. which servers to talk to).
     *
     * @param clientId id of this client (must exist in config "clients")
     * @return system config view for that client (e.g. server list only)
     */
    public SystemConfig loadForClient(int clientId) throws Exception {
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
            PublicKey pub = PemKeyLoader.loadPublicKey(e.publicKeyPath);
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

    public SystemConfig loadClusterView() throws Exception {
        ClusterConfigFile file = parseConfig();
        if (file.servers == null || file.servers.isEmpty()) {
            throw new IllegalArgumentException("No servers defined in " + configPath);
        }

        List<NodeInfo> serverNodes = new ArrayList<>();
        for (ClusterNodeEntry e : file.servers) {
            PublicKey pub = PemKeyLoader.loadPublicKey(e.publicKeyPath);
            serverNodes.add(new NodeInfo(e.id,
                    new java.net.InetSocketAddress(e.host, e.port),
                    pub));
        }

        int n = serverNodes.size();
        int f = (n - 1) / 3;
        return new SystemConfig(n, f, serverNodes, -1, null);
    }

    private ClusterConfigFile parseConfig() throws IOException {
        try (Reader r = Files.newBufferedReader(configPath)) {
            return new Gson().fromJson(r, ClusterConfigFile.class);
        }
    }

    private SystemConfig buildSystemConfigWithClients(
            List<ClusterNodeEntry> serverEntries,
            List<ClusterNodeEntry> clientEntries,
            int localId) throws Exception {
        if (serverEntries == null || serverEntries.isEmpty()) {
            throw new IllegalArgumentException("No servers defined in " + configPath);
        }

        List<NodeInfo> members = new ArrayList<>();
        PrivateKey localPrivateKey = null;
        for (ClusterNodeEntry e : serverEntries) {
            PublicKey pub = PemKeyLoader.loadPublicKey(e.publicKeyPath);
            members.add(new NodeInfo(e.id, new java.net.InetSocketAddress(e.host, e.port), pub));
            if (e.id == localId) {
                localPrivateKey = PemKeyLoader.loadPrivateKey(e.privateKeyPath);
            }
        }
        if (localPrivateKey == null) {
            throw new IllegalArgumentException("No server with id " + localId + " in " + configPath);
        }

        List<NodeInfo> clients = new ArrayList<>();
        if (clientEntries != null) {
            for (ClusterNodeEntry e : clientEntries) {
                PublicKey pub = PemKeyLoader.loadPublicKey(e.publicKeyPath);
                clients.add(new NodeInfo(e.id, new java.net.InetSocketAddress(e.host, e.port), pub));
            }
        }

        int n = members.size();
        int f = (n - 1) / 3;
        return new SystemConfig(n, f, members, clients, localId, localPrivateKey);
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
