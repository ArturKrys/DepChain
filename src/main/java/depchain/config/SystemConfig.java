package depchain.config;

import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Static membership and PKI for DepChain (project_details, L02).
 * Membership and keys are well-known before start; N>3f for Byzantine quorums (L03/L04).
 */
public class SystemConfig {

    private final int n;
    private final int f;
    private final List<NodeInfo> members;
    private final int localId;
    private final PrivateKey localPrivateKey;

    private final Map<Integer, NodeInfo> nodeById;

    public SystemConfig(int n,
                        int f,
                        List<NodeInfo> members,
                        int localId,
                        PrivateKey localPrivateKey) {
        this.n = n;
        this.f = f;
        this.members = List.copyOf(members);
        this.localId = localId;
        this.localPrivateKey = localPrivateKey;

        Map<Integer, NodeInfo> tmp = new HashMap<>();
        for (NodeInfo member : members) {
            tmp.put(member.getId(), member);
        }
        this.nodeById = Collections.unmodifiableMap(tmp);
    }

    public int getN() {
        return n;
    }

    public int getF() {
        return f;
    }

    public List<NodeInfo> getMembers() {
        return members;
    }

    public int getLocalId() {
        return localId;
    }

    public PrivateKey getLocalPrivateKey() {
        return localPrivateKey;
    }

    public Optional<NodeInfo> getById(int id) {
        return Optional.ofNullable(nodeById.get(id));
    }

    public NodeInfo getLocalNode() {
        NodeInfo local = nodeById.get(localId);
        if (local == null) {
            throw new IllegalStateException("Local node id " + localId + " not present in members");
        }
        return local;
    }

    /**
     * Convenience factory for small local demos and tests.
     *
     * This uses localhost addresses and null keys; proper key loading should
     * be implemented later by the group.
     */
    public static SystemConfig demo() {
        List<NodeInfo> nodes = new ArrayList<>();
        // Example: 4 nodes on localhost using consecutive ports.
        int basePort = 9000;
        for (int id = 0; id < 4; id++) {
            nodes.add(new NodeInfo(id,
                    new InetSocketAddress("127.0.0.1", basePort + id),
                    /* publicKey= */ null));
        }
        int n = nodes.size();
        int f = (n - 1) / 3;
        // localId = 0 for demo; localPrivateKey is null until crypto is wired.
        return new SystemConfig(n, f, nodes, 0, null);
    }

    /**
     * Creates one SystemConfig per node with generated RSA keypairs, for local demos/tests.
     * Each config has the same membership and addresses; localId and keys differ per config.
     */
    public static List<SystemConfig> createDemoConfigsWithKeys(int nodeCount, int basePort) {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            List<NodeInfo> members = new ArrayList<>();
            KeyPair[] keyPairs = new KeyPair[nodeCount];
            for (int id = 0; id < nodeCount; id++) {
                keyPairs[id] = gen.generateKeyPair();
                members.add(new NodeInfo(id,
                        new InetSocketAddress("127.0.0.1", basePort + id),
                        keyPairs[id].getPublic()));
            }
            int n = nodeCount;
            int f = (n - 1) / 3;
            List<SystemConfig> configs = new ArrayList<>();
            for (int localId = 0; localId < nodeCount; localId++) {
                configs.add(new SystemConfig(n, f, members, localId, keyPairs[localId].getPrivate()));
            }
            return configs;
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("RSA not available", e);
        }
    }
}

