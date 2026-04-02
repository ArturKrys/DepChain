package depchain.config;

import java.net.InetSocketAddress;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

public class SystemConfig {
    private final int n;
    private final int f;
    private final List<NodeInfo> members;
    private List<NodeInfo> clients;
    private final int id;
    private final PrivateKey priv;

    private final Map<Integer, NodeInfo> nodeById;

    public SystemConfig(int n, int f, List<NodeInfo> members, int id, PrivateKey priv) {
        this.n = n;
        this.f = f;
        this.members = List.copyOf(members);
        this.id = id;
        this.priv = priv;

        Map<Integer, NodeInfo> tmp = new HashMap<>();
        for (NodeInfo member : members) {
            tmp.put(member.getId(), member);
        }
        this.nodeById = Collections.unmodifiableMap(tmp);
    }

    public SystemConfig(int n, int f, List<NodeInfo> members, List<NodeInfo> clients, int id, PrivateKey priv) {
        this.n = n;
        this.f = f;
        this.members = List.copyOf(members);
        this.clients = List.copyOf(clients);
        this.id = id;
        this.priv = priv;

        Map<Integer, NodeInfo> tmp = new HashMap<>();
        for (NodeInfo member : members) {
            tmp.put(member.getId(), member);
        }
        for (NodeInfo client : clients) {
            tmp.put(client.getId(), client);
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

    public List<NodeInfo> getClients() {
        return clients;
    }

    public int getId() {
        return id;
    }

    public PrivateKey getPrivateKey() {
        return priv;
    }

    public NodeInfo getNode() {
        return nodeById.get(id);
    }

    public NodeInfo getById(int id) {
        return nodeById.get(id);
    }

    public NodeInfo getByAddress(InetSocketAddress addr) {
        for (Entry<Integer, NodeInfo> e : nodeById.entrySet()) {
            if (e.getValue().getAddress().equals(addr)) {
                return e.getValue();
            }
        }

        return null;
    }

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
