package depchain.consensus.hotstuff;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;
import depchain.network.authenticated.AuthenticatedPerfectLink;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Basic HotStuff node (Algorithm 2, three-phase, no chaining). Step 3: no faults.
 * Aligns with project_details (leader rotation based on forwarding QC) and L02/L03/L04:
 * - Leader for view v is process rank (v mod N) — L02 rotating leader election.
 * - Quorum size 2f+1 — L03/L04 Byzantine quorum (N>3f, Q=2f+1).
 * - Proposals carry high QC from previous view when available (forwarding QC).
 */
public class HotStuffNode implements AuthenticatedPerfectLink.Listener {

    private final SystemConfig config;
    private final AuthenticatedPerfectLink link;
    private final LeaderElection leaderElection;
    /** Byzantine quorum size 2f+1 (L03/L04: every two quorums intersect in ≥1 correct process). */
    private final int quorumSize;
    private final java.util.function.Consumer<Object> onDecideCallback;

    private volatile int currentView = 0;
    private final Map<Integer, Block> viewToBlock = new ConcurrentHashMap<>();
    /** Last commit QC for this view; forwarded as high QC in next proposal (project_details). */
    private volatile QuorumCertificate lastCommitQc = null;
    // key: "view:phase:blockHash" -> set of voter ids
    private final Map<String, Set<Integer>> voteCollector = new ConcurrentHashMap<>();

    public HotStuffNode(SystemConfig config,
                        AuthenticatedPerfectLink link,
                        java.util.function.Consumer<Object> onDecideCallback) {
        this.config = Objects.requireNonNull(config);
        this.link = Objects.requireNonNull(link);
        this.leaderElection = new LeaderElection(config.getMembers());
        this.quorumSize = 2 * config.getF() + 1; // L03/L04: Q = 2f+1
        this.onDecideCallback = onDecideCallback != null ? onDecideCallback : (v) -> {};
    }

    @Override
    public void onReceive(NodeInfo source, byte[] payload) {
        try {
            ConsensusWire.Message msg = ConsensusWire.decode(payload);
            if (msg.block != null) {
                handleProposal(source, msg.block, msg.highQc);
            } else if (msg.vote != null) {
                handleVote(source, msg.vote);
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
            byte[] payload = ConsensusWire.encodeProposal(block, highQc);
            broadcast(payload);
        } catch (IOException e) {
            throw new RuntimeException("Failed to encode proposal", e);
        }
    }

    private void handleProposal(NodeInfo source, Block block, QuorumCertificate highQc) {
        int view = block.getViewNumber();
        if (view != currentView) {
            return;
        }
        if (leaderElection.getLeaderIdForView(view) != source.getId()) {
            return;
        }
        viewToBlock.put(view, block);
        if (leaderElection.isLeader(view, config.getLocalId())) {
            return;
        }
        // Replica: vote PREPARE and send to leader
        Vote vote = new Vote(view, Phase.PREPARE, block.getBlockHash(), config.getLocalId());
        sendVoteToLeader(view, vote);
    }

    private void handleVote(NodeInfo source, Vote vote) {
        int view = vote.getViewNumber();
        if (view != currentView) {
            return;
        }
        if (!leaderElection.isLeader(view, config.getLocalId())) {
            return;
        }
        String key = key(view, vote.getPhase(), vote.getBlockHash());
        voteCollector.computeIfAbsent(key, k -> ConcurrentHashMap.newKeySet()).add(vote.getVoterId());

        if (voteCollector.get(key).size() < quorumSize) {
            return;
        }
        QuorumCertificate qc = new QuorumCertificate(view, vote.getPhase(), vote.getBlockHash(), voteCollector.get(key));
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
        if (view != currentView) {
            return;
        }
        Block block = viewToBlock.get(view);
        if (block == null || block.getBlockHash() != qc.getBlockHash()) {
            return;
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
            byte[] payload = ConsensusWire.encodeVote(vote);
            link.send(leader.get(), payload);
        } catch (IOException e) {
            throw new RuntimeException("Failed to encode vote", e);
        }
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
}
