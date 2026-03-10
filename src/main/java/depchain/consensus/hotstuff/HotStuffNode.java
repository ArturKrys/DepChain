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
import java.util.concurrent.CompletableFuture;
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

    private final Map<String, CompletableFuture<String>> pendingProposals = new ConcurrentHashMap<>();
    private final Map<String, Integer> tries = new ConcurrentHashMap<>();
    private boolean voted = false;
    private boolean p = false;
    private boolean pc = false;
    private final int test;

    public HotStuffNode(SystemConfig config,
                        ConsensusNetwork link,
                        java.util.function.Consumer<Object> onDecideCallback,
                        int test) {
        this(config, link, null, onDecideCallback, null, test);
    }

    public HotStuffNode(SystemConfig config,
                        ConsensusNetwork link,
                        java.util.function.Consumer<Object> onDecideCallback,
                        FailureDetector failureDetector,
                        int test) {
        this(config, link, null, onDecideCallback, failureDetector, test);
    }

    public HotStuffNode(SystemConfig config,
                        ConsensusNetwork link,
                        CryptoProvider crypto,
                        java.util.function.Consumer<Object> onDecideCallback,
                        FailureDetector failureDetector,
                        int test) {
        this.config = Objects.requireNonNull(config);
        this.link = Objects.requireNonNull(link);
        this.crypto = crypto; // null: no signing/verification (Step 3 compat)
        this.leaderElection = new LeaderElection(config.getMembers());
        this.quorumSize = 2 * config.getF() + 1;
        this.onDecideCallback = onDecideCallback != null ? onDecideCallback : (v) -> {};
        if (failureDetector != null) {
            failureDetector.addListener(suspected -> advanceViewIfLeaderSuspected(failureDetector));
        }
        this.test = test;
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
    public CompletableFuture<String> propose(Object value) {
        CompletableFuture<String> future = new CompletableFuture<>();
        
        int view = currentView;
        String valueStr = value != null ? value.toString() : "";
        if (!leaderElection.isLeader(view, config.getLocalId())) {
            System.out.println("[DEBUG - propose] Not the leader");
            future.completeExceptionally(new IllegalStateException("Not leader"));
            int num_tries = tries.get(valueStr) == null ? 0 : tries.get(valueStr);
            if (num_tries == 0) tries.put(valueStr, 1);
            else {
                num_tries++;
                if (num_tries == 3) {
                    tries.remove(valueStr);
                    System.out.println("[DEBUG - propose] Node " + leaderElection.getLeaderIdForView(view) + " is suspected");
                    advanceView();
                } else {
                    tries.put(valueStr, tries.get(valueStr) + 1);
                }
            } 
            return future;
        }
        pendingProposals.put(valueStr, future);
        long parentHash = view == 0 ? 0L : viewToBlock.getOrDefault(view - 1, (Block) null) != null
                ? viewToBlock.get(view - 1).getBlockHash() : 0L;
        Block block = new Block(view, valueStr, parentHash);
        viewToBlock.put(view, block);
        // Forward previous view's commit QC as high QC (project_details: leader rotation based on forwarding QC).
        QuorumCertificate highQc = lastCommitQc;
        try {
            byte[] leaderSig = signIfPresent(block.toBytes());
            byte[] payload = ConsensusWire.encodeProposal(block, highQc, leaderSig);
            System.out.println("[DEBUG - propose] Broadcasted the proposal");
            broadcast(payload);
        } catch (IOException e) {
            throw new RuntimeException("Failed to encode proposal", e);
        }
        return future;
    }

    private void handleProposal(NodeInfo source, Block block, QuorumCertificate highQc, byte[] proposalSignature) {
        if (test == 2) return; // simulates a byzantine node that does not collaborate with the other members
        int view = block.getViewNumber();
        if (view != currentView) {
            System.out.println("[DEBUG - handleProposal] Wrong view " + view + " " + currentView);
            return;
        }
        if (leaderElection.getLeaderIdForView(view) != source.getId()) {
            System.out.println("[DEBUG - handleProposal] Source is not the leader");
            return;
        }
        if (crypto != null && proposalSignature != null) {
            PublicKey leaderKey = source.getPublicKey();
            if (leaderKey == null) return;
            try {
                if (!crypto.verify(block.toBytes(), proposalSignature, leaderKey)) {
                    System.out.println("[DEBUG - handleProposal] Couldn't verify signature with the leader's key");
                    return;
                }
            } catch (IOException e) { return; }
        }
        viewToBlock.put(view, block);
        if (leaderElection.isLeader(view, config.getLocalId())) {
            if (voted) {
                System.out.println("[DEBUG - handleProposal] Leader");
                return;
            }
            voted = true;
        }
        Vote vote = new Vote(view, Phase.PREPARE, block.getBlockHash(), config.getLocalId());
        sendVoteToLeader(view, vote);
        System.out.println("[DEBUG - handleProposal] Sent vote to the leader");
    }

    private void handleVote(NodeInfo source, Vote vote, byte[] voteSignature) {
        int view = vote.getViewNumber();
        if (view != currentView) {
            System.out.println("[DEBUG - handleVote] Wrong view");
            return;
        }
        if (!leaderElection.isLeader(view, config.getLocalId())) {
            System.out.println("[DEBUG - handleVote] Not the leader");
            return;
        }
        if (source.getId() != vote.getVoterId()) {
            System.out.println("[DEBUG - handleVote] Vote ID and source ID don't match");
            return;
        }
        if (crypto != null && voteSignature != null) {
            Optional<NodeInfo> voter = config.getById(vote.getVoterId());
            if (voter.isEmpty() || voter.get().getPublicKey() == null) return;
            try {
                if (!crypto.verify(vote.toBytes(), voteSignature, voter.get().getPublicKey())){
                    System.out.println("[DEBUG - handleVote] Couldn't verify signature with the voter's key");
                    return;
                }
            } catch (IOException e) { return; }
        }
        String key = key(view, vote.getPhase(), vote.getBlockHash());
        Map<Integer, byte[]> sigs = voteCollector.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
        sigs.put(vote.getVoterId(), (voteSignature != null && voteSignature.length > 0) ? voteSignature : new byte[0]);

        if (sigs.size() < quorumSize) {
            System.out.println("[DEBUG - handleVote] Not enough votes");
            return;
        }
        QuorumCertificate qc = new QuorumCertificate(view, vote.getPhase(), vote.getBlockHash(),
                new HashSet<>(sigs.keySet()), crypto != null ? sigs : null);
        try {
            byte[] payload = ConsensusWire.encodeQc(vote.getPhase(), qc);
            broadcast(payload);
            System.out.println("[DEBUG - handleVote] Broadcasted the QC");
            if (vote.getPhase() == Phase.COMMIT) {
                lastCommitQc = qc;
                decideAndAdvance(view, vote.getBlockHash());
                System.out.println("[DEBUG - handleVote] Decided the value");
            }
        } catch (IOException e) {
            throw new RuntimeException("Failed to encode QC", e);
        }
    }

    private void handleQc(QuorumCertificate qc) {
        if (test == 2) return; // simulates a byzantine node that does not collaborate with the other members
        int view = qc.getViewNumber();
        if (view != currentView) {
            System.out.println("[DEBUG - handleQc] Wrong view: " + view + " " +  currentView);
            return;
        }
        Block block = viewToBlock.get(view);
        if (block == null || block.getBlockHash() != qc.getBlockHash()) {
            System.out.println("[DEBUG - handleQc] Block hash don't match");
            return;
        }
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
            if (valid < quorumSize) {
                System.out.println("[DEBUG - handleQc] Not enough valid signatures");
                return;
            }
        }
        if (qc.getPhase() == Phase.PREPARE) {
            if (leaderElection.isLeader(view, config.getLocalId())) {
                if (p) {
                    System.out.println("[DEBUG - handleQc] Leader on PREPARE phase");
                    return;
                }
                p = true;
            }
            Vote vote = new Vote(view, Phase.PRE_COMMIT, qc.getBlockHash(), config.getLocalId());
            sendVoteToLeader(view, vote);
            System.out.println("[DEBUG - handleQc] Sent vote to the leader (PREPARE)");
        } else if (qc.getPhase() == Phase.PRE_COMMIT) {
            if (leaderElection.isLeader(view, config.getLocalId())) {
                if (pc) {
                    System.out.println("[DEBUG - handleQc] Leader on PRE-COMMIT phase");
                    return;
                }
                pc = true;
            }
            Vote vote = new Vote(view, Phase.COMMIT, qc.getBlockHash(), config.getLocalId());
            sendVoteToLeader(view, vote);
            System.out.println("[DEBUG - handleQc] Sent vote to the leader (PRE-COMMIT)");
        } else if (qc.getPhase() == Phase.COMMIT) {
            lastCommitQc = qc;
            decideAndAdvance(view, qc.getBlockHash());
            System.out.println("[DEBUG - handleQc] Decided the value");
        }
    }

    private void decideAndAdvance(int view, long blockHash) {
        Block block = viewToBlock.get(view);
        if (block == null || block.getBlockHash() != blockHash) {
            return;
        }
        voted = false;
        p = false;
        pc = false;
        onDecideCallback.accept(block.getValue());
        CompletableFuture<String> future = pendingProposals.remove(block.getValue());
        if (future != null) {
            future.complete(block.getValue());
        }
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
            // if (member.getId() == config.getLocalId()) continue;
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
        System.out.println("[DEBUG - advanceView] Advancing the view to " + currentView);
        pendingProposals.clear();
    }
}
