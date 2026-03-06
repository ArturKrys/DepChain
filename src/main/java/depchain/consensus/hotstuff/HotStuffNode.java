package depchain.consensus.hotstuff;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;
import depchain.crypto.CryptoProvider;
import depchain.failure.FailureDetector;
import depchain.network.ConsensusNetwork;
import depchain.network.authenticated.AuthenticatedPerfectLink;

import java.io.IOException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Basic HotStuff node (Algorithm 2, three-phase, no chaining).
 * Step 5: votes and proposals signed; QCs carry signatures so Byzantine leaders cannot forge QCs.
 */
public class HotStuffNode implements AuthenticatedPerfectLink.Listener {

    private final SystemConfig config;
    private final ConsensusNetwork link;
    private final CryptoProvider crypto;
    private final LeaderElection leaderElection;
    private final int quorumSize;
    private final java.util.function.Consumer<Object> onDecideCallback;

    private volatile int currentView = 0;
    private final Map<Integer, Block> viewToBlock = new ConcurrentHashMap<>();
    private volatile QuorumCertificate lastCommitQc = null;
    /** key: "view:phase:blockHash" -> voterId -> signature (Step 5: collect signatures for QC). */
    private final Map<String, Map<Integer, byte[]>> voteCollector = new ConcurrentHashMap<>();

    public HotStuffNode(SystemConfig config,
                        ConsensusNetwork link,
                        java.util.function.Consumer<Object> onDecideCallback) {
        this(config, link, null, onDecideCallback, null);
    }

    public HotStuffNode(SystemConfig config,
                        ConsensusNetwork link,
                        java.util.function.Consumer<Object> onDecideCallback,
                        FailureDetector failureDetector) {
        this(config, link, null, onDecideCallback, failureDetector);
    }

    public HotStuffNode(SystemConfig config,
                        ConsensusNetwork link,
                        CryptoProvider crypto,
                        java.util.function.Consumer<Object> onDecideCallback,
                        FailureDetector failureDetector) {
        this.config = Objects.requireNonNull(config);
        this.link = Objects.requireNonNull(link);
        this.crypto = crypto; // null: no signing/verification (Step 3 compat)
        this.leaderElection = new LeaderElection(config.getMembers());
        this.quorumSize = 2 * config.getF() + 1;
        this.onDecideCallback = onDecideCallback != null ? onDecideCallback : (v) -> {};
        if (failureDetector != null) {
            failureDetector.addListener(suspected -> advanceViewIfLeaderSuspected(failureDetector));
        }
    }

    @Override
    public void onReceive(NodeInfo source, byte[] payload) {
        try {
            ConsensusWire.Message msg = ConsensusWire.decode(payload);
            if (msg.block != null) {
                handleProposal(source, msg.block, msg.highQc, msg.proposalSignature);
            } else if (msg.vote != null) {
                handleVote(source, msg.vote, msg.voteSignature);
            } else if (msg.qc != null) {
                handleQc(msg.qc);
            }
        } catch (Exception e) {
            // ignore malformed or wrong phase
        }
    }

    public void init() {
        currentView = 0;
        lastCommitQc = null;
        viewToBlock.clear();
        voteCollector.clear();
    }

    /**
     * Propose a value. Only the leader for the current view will broadcast a proposal.
     */
    public void propose(Object value) {
        int view = currentView;
        if (!leaderElection.isLeader(view, config.getLocalId())) {
            return;
        }
        String valueStr = value != null ? value.toString() : "";
        long parentHash = view == 0 ? 0L : viewToBlock.getOrDefault(view - 1, (Block) null) != null
                ? viewToBlock.get(view - 1).getBlockHash() : 0L;
        Block block = new Block(view, valueStr, parentHash);
        viewToBlock.put(view, block);
        // Forward previous view's commit QC as high QC (project_details: leader rotation based on forwarding QC).
        QuorumCertificate highQc = lastCommitQc;
        try {
            byte[] leaderSig = signIfPresent(block.toBytes());
            byte[] payload = ConsensusWire.encodeProposal(block, highQc, leaderSig);
            broadcast(payload);
        } catch (IOException e) {
            throw new RuntimeException("Failed to encode proposal", e);
        }
    }

    private void handleProposal(NodeInfo source, Block block, QuorumCertificate highQc, byte[] proposalSignature) {
        int view = block.getViewNumber();
        if (view != currentView) return;
        if (leaderElection.getLeaderIdForView(view) != source.getId()) return;
        if (crypto != null && proposalSignature != null) {
            PublicKey leaderKey = source.getPublicKey();
            if (leaderKey == null) return;
            try {
                if (!crypto.verify(block.toBytes(), proposalSignature, leaderKey)) return;
            } catch (IOException e) { return; }
        }
        viewToBlock.put(view, block);
        if (leaderElection.isLeader(view, config.getLocalId())) return;
        Vote vote = new Vote(view, Phase.PREPARE, block.getBlockHash(), config.getLocalId());
        sendVoteToLeader(view, vote);
    }

    private void handleVote(NodeInfo source, Vote vote, byte[] voteSignature) {
        int view = vote.getViewNumber();
        if (view != currentView) return;
        if (!leaderElection.isLeader(view, config.getLocalId())) return;
        if (source.getId() != vote.getVoterId()) return;
        if (crypto != null && voteSignature != null) {
            Optional<NodeInfo> voter = config.getById(vote.getVoterId());
            if (voter.isEmpty() || voter.get().getPublicKey() == null) return;
            try {
                if (!crypto.verify(vote.toBytes(), voteSignature, voter.get().getPublicKey())) return;
            } catch (IOException e) { return; }
        }
        String key = key(view, vote.getPhase(), vote.getBlockHash());
        Map<Integer, byte[]> sigs = voteCollector.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
        sigs.put(vote.getVoterId(), (voteSignature != null && voteSignature.length > 0) ? voteSignature : new byte[0]);

        if (sigs.size() < quorumSize) return;
        QuorumCertificate qc = new QuorumCertificate(view, vote.getPhase(), vote.getBlockHash(),
                new HashSet<>(sigs.keySet()), crypto != null ? sigs : null);
        try {
            byte[] payload = ConsensusWire.encodeQc(vote.getPhase(), qc);
            broadcast(payload);
            if (vote.getPhase() == Phase.COMMIT) {
                lastCommitQc = qc;
                decideAndAdvance(view, vote.getBlockHash());
            }
        } catch (IOException e) {
            throw new RuntimeException("Failed to encode QC", e);
        }
    }

    private void handleQc(QuorumCertificate qc) {
        int view = qc.getViewNumber();
        if (view != currentView) return;
        Block block = viewToBlock.get(view);
        if (block == null || block.getBlockHash() != qc.getBlockHash()) return;
        if (crypto != null && !qc.getSignatures().isEmpty()) {
            int valid = 0;
            try {
                for (Map.Entry<Integer, byte[]> e : qc.getSignatures().entrySet()) {
                    int id = e.getKey();
                    byte[] sig = e.getValue();
                    if (sig == null || sig.length == 0) continue;
                    Optional<NodeInfo> node = config.getById(id);
                    if (node.isEmpty() || node.get().getPublicKey() == null) continue;
                    Vote v = new Vote(qc.getViewNumber(), qc.getPhase(), qc.getBlockHash(), id);
                    if (crypto.verify(v.toBytes(), sig, node.get().getPublicKey())) valid++;
                }
            } catch (IOException ignored) { }
            if (valid < quorumSize) return;
        }
        if (qc.getPhase() == Phase.PREPARE) {
            if (leaderElection.isLeader(view, config.getLocalId())) return;
            Vote vote = new Vote(view, Phase.PRE_COMMIT, qc.getBlockHash(), config.getLocalId());
            sendVoteToLeader(view, vote);
        } else if (qc.getPhase() == Phase.PRE_COMMIT) {
            if (leaderElection.isLeader(view, config.getLocalId())) return;
            Vote vote = new Vote(view, Phase.COMMIT, qc.getBlockHash(), config.getLocalId());
            sendVoteToLeader(view, vote);
        } else if (qc.getPhase() == Phase.COMMIT) {
            lastCommitQc = qc;
            decideAndAdvance(view, qc.getBlockHash());
        }
    }

    private void decideAndAdvance(int view, long blockHash) {
        Block block = viewToBlock.get(view);
        if (block == null || block.getBlockHash() != blockHash) {
            return;
        }
        onDecideCallback.accept(block.getValue());
        currentView = view + 1;
        viewToBlock.remove(view);
        voteCollector.keySet().removeIf(k -> k.startsWith(view + ":"));
    }

    private void sendVoteToLeader(int view, Vote vote) {
        try {
            int leaderId = leaderElection.getLeaderIdForView(view);
            Optional<NodeInfo> leader = config.getById(leaderId);
            if (leader.isEmpty()) return;
            byte[] sig = signIfPresent(vote.toBytes());
            byte[] payload = ConsensusWire.encodeVote(vote, sig);
            link.send(leader.get(), payload);
        } catch (IOException e) {
            throw new RuntimeException("Failed to encode vote", e);
        }
    }

    private byte[] signIfPresent(byte[] data) {
        if (crypto == null) return null;
        PrivateKey key = config.getLocalPrivateKey();
        if (key == null) return null;
        return crypto.sign(data, key);
    }

    private void broadcast(byte[] payload) {
        for (NodeInfo member : config.getMembers()) {
            if (member.getId() == config.getLocalId()) continue;
            link.send(member, payload);
        }
    }

    private static String key(int view, Phase phase, long blockHash) {
        return view + ":" + phase.name() + ":" + blockHash;
    }

    public int getCurrentView() {
        return currentView;
    }

    /** Leader id for current view (for Step 4: advance when leader suspected). */
    public int getCurrentLeaderId() {
        return leaderElection.getLeaderIdForView(currentView);
    }

    /** Step 4: when leader is suspected (crashed), advance to next view so a new leader takes over. */
    private void advanceViewIfLeaderSuspected(FailureDetector fd) {
        int leaderId = getCurrentLeaderId();
        if (fd.isSuspected(leaderId)) {
            advanceView();
        }
    }

    /** Advance to the next view (new leader); clear state for previous view. */
    public void advanceView() {
        int oldView = currentView;
        currentView = oldView + 1;
        viewToBlock.remove(oldView);
        voteCollector.keySet().removeIf(k -> k.startsWith(oldView + ":"));
    }
}
