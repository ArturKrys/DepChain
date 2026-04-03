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

import com.weavechain.sig.ThresholdSigEd25519;
import com.weavechain.sig.ThresholdSigEd25519Params;

public class SystemConfig {
    private final int n;
    private final int f;
    private final List<NodeInfo> members;
    private List<NodeInfo> clients;
    private final int id;
    private final PrivateKey priv;

    private final Map<Integer, NodeInfo> nodeById;

    /**
     * Threshold-signature support (Ed25519 T-of-N).
     * All nodes within the same in-process cluster share the same params (the
     * full key-material is kept together so the leader can simulate the
     * two-round protocol on behalf of all participants).  In a real distributed
     * deployment each node would hold only its own private share.
     */
    private final ThresholdSigEd25519Params thresholdParams;
    private final ThresholdSigEd25519 thresholdSig;

    // ── Constructors ─────────────────────────────────────────────────────────

    public SystemConfig(int n, int f, List<NodeInfo> members, int id, PrivateKey priv) {
        this(n, f, members, null, id, priv, null, null);
    }

    public SystemConfig(int n, int f, List<NodeInfo> members, List<NodeInfo> clients, int id, PrivateKey priv) {
        this(n, f, members, clients, id, priv, null, null);
    }

    public SystemConfig(int n, int f, List<NodeInfo> members, int id, PrivateKey priv,
                        ThresholdSigEd25519Params thresholdParams, ThresholdSigEd25519 thresholdSig) {
        this(n, f, members, null, id, priv, thresholdParams, thresholdSig);
    }

    public SystemConfig(int n, int f, List<NodeInfo> members, List<NodeInfo> clients, int id, PrivateKey priv,
                        ThresholdSigEd25519Params thresholdParams, ThresholdSigEd25519 thresholdSig) {
        this.n = n;
        this.f = f;
        this.members = List.copyOf(members);
        this.clients = clients != null ? List.copyOf(clients) : List.of();
        this.id = id;
        this.priv = priv;
        this.thresholdParams = thresholdParams;
        this.thresholdSig = thresholdSig;

        // Replicas only — do not merge clients here: client ids may equal replica ids (e.g. client-0 vs node-0).
        Map<Integer, NodeInfo> tmp = new HashMap<>();
        for (NodeInfo member : members) {
            tmp.put(member.getId(), member);
        }
        this.nodeById = Collections.unmodifiableMap(tmp);
    }

    // ── Accessors ─────────────────────────────────────────────────────────────

    public int getN() { return n; }
    public int getF() { return f; }
    public List<NodeInfo> getMembers() { return members; }
    public List<NodeInfo> getClients() { return clients; }
    public int getId() { return id; }
    public PrivateKey getPrivateKey() { return priv; }

    public NodeInfo getNode() { return nodeById.get(id); }

    public NodeInfo getById(int id) { return nodeById.get(id); }

    public NodeInfo getByAddress(InetSocketAddress addr) {
        for (Entry<Integer, NodeInfo> e : nodeById.entrySet()) {
            if (e.getValue().getAddress().equals(addr)) {
                return e.getValue();
            }
        }
        return null;
    }

    /** Returns the shared threshold-signature params, or {@code null} when not available. */
    public ThresholdSigEd25519Params getThresholdParams() { return thresholdParams; }

    /** Returns the T-of-N signer instance, or {@code null} when not available. */
    public ThresholdSigEd25519 getThresholdSig() { return thresholdSig; }

    // ── Factory ───────────────────────────────────────────────────────────────

    /**
     * Creates {@code nodeCount} in-process configs with freshly generated RSA
     * key pairs (for APL authentication) <em>and</em> a single shared set of
     * Ed25519 threshold-signature params (T = 2f+1 out of N = nodeCount).
     *
     * <p>All configs share the same {@link ThresholdSigEd25519Params} reference
     * because all nodes run in the same JVM.  The leader uses the full params to
     * simulate the two-round protocol; in a truly distributed deployment each
     * node would receive only its own private share via a secure channel.
     */
    public static List<SystemConfig> createDemoConfigsWithKeys(int nodeCount, int basePort) {
        try {
            // RSA key pairs (used by APL for per-message authentication)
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
            int t = 2 * f + 1; // threshold (quorum size)

            // Ed25519 threshold-signature params (shared by all nodes)
            ThresholdSigEd25519 tsig = new ThresholdSigEd25519(t, n);
            ThresholdSigEd25519Params thresholdParams = tsig.generate();

            List<SystemConfig> configs = new ArrayList<>();
            for (int localId = 0; localId < nodeCount; localId++) {
                configs.add(new SystemConfig(
                        n, f, members, localId, keyPairs[localId].getPrivate(),
                        thresholdParams, tsig));
            }
            return configs;
        } catch (Exception e) {
            throw new RuntimeException("Failed to create demo configs: " + e.getMessage(), e);
        }
    }
}
