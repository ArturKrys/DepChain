package depchain.consensus.hotstuff;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;
import depchain.crypto.CryptoProvider;
import depchain.failure.FailureDetector;
import depchain.network.ConsensusNetwork;
import depchain.network.authenticated.AuthenticatedPerfectLink;
import depchain.util.Log;

import java.io.IOException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Basic HotStuff node (Algorithm 2, three-phase, no chaining).
 * Votes and proposals signed; QCs carry signatures so Byzantine leaders cannot forge QCs.
 */
public class HotStuffNode implements AuthenticatedPerfectLink.Listener {

    private static final Log log = Log.forClass(HotStuffNode.class);

    private final SystemConfig config;
    private final ConsensusNetwork link;
    private final CryptoProvider crypto;
    private final LeaderElection leaderElection;
    private final int quorumSize;
    private final java.util.function.Consumer<Object> onDecideCallback;

    private volatile int currentView = 0;
    private final Map<Integer, Block> viewToBlock = new ConcurrentHashMap<>();
    private volatile QuorumCertificate lastCommitQc = null;
    private volatile QuorumCertificate lastPrepareQc = null;
    private volatile QuorumCertificate leaderHighPrepareQc = null;
    /** key: "view:phase:blockHash" -> voterId -> signature (collect signatures for QC). */
    private final Map<String, Map<Integer, byte[]>> voteCollector = new ConcurrentHashMap<>();
    private final Map<Integer, Set<Integer>> newViewVotes = new ConcurrentHashMap<>();
    private volatile boolean leaderReadyForCurrentView = false;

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
        this.crypto = crypto; // null: no signing/verification (legacy compat)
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
            if (msg.type == ConsensusWire.TYPE_PROPOSAL && msg.block != null) {
                log.debug("received PROPOSAL from node {}: view={}, value={}, blockHash={}, parentHash={}", source.getId(), msg.block.getViewNumber(), msg.block.getValue(), msg.block.getBlockHash(), msg.block.getParentHash());
                handleProposal(source, msg.block, msg.highQc, msg.proposalSignature);
            } else if (msg.type == ConsensusWire.TYPE_VOTE && msg.vote != null) {
                log.debug("received VOTE from node {}: view={}, phase={}, blockHash={}, voterId={}", source.getId(), msg.vote.getViewNumber(), msg.vote.getPhase(), msg.vote.getBlockHash(), msg.vote.getVoterId());
                handleVote(source, msg.vote, msg.voteSignature);
            } else if ((msg.type == ConsensusWire.TYPE_PREPARE_QC
                    || msg.type == ConsensusWire.TYPE_PRECOMMIT_QC
                    || msg.type == ConsensusWire.TYPE_COMMIT_QC) && msg.qc != null) {
                log.debug("received QC from node {}: view={}, phase={}, blockHash={}, signers={}", source.getId(), msg.qc.getViewNumber(), msg.qc.getPhase(), msg.qc.getBlockHash(), msg.qc.getSignatures().keySet());
                handleQc(msg.qc);
            } else if (msg.type == ConsensusWire.TYPE_NEW_VIEW) {
                log.debug("received NEW_VIEW from node {}: view={}, hasPrepareQc={}",
                        source.getId(), currentView, msg.qc != null);
                handleNewView(source, msg.qc);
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
        lastPrepareQc = null;
        newViewVotes.clear();
        leaderHighPrepareQc = null;
        leaderReadyForCurrentView = false;
        sendNewViewForView(currentView);
    }

    /**
     * Propose a value. Only the leader for the current view will broadcast a proposal.
     */
    public void propose(Object value) {
        int view = currentView;
        if (!leaderElection.isLeader(view, config.getLocalId())) {
            return;
        }
        if (!leaderReadyForCurrentView) {
            log.debug("not ready to propose in view {} yet: waiting for {} new-view messages", view, quorumSize);
            return;
        }
        String valueStr = value != null ? value.toString() : "";
        long parentHash = view == 0 ? 0L : viewToBlock.getOrDefault(view - 1, (Block) null) != null
                ? viewToBlock.get(view - 1).getBlockHash() : 0L;
        Block block = new Block(view, valueStr, parentHash);
        viewToBlock.put(view, block);

        QuorumCertificate highQc = leaderHighPrepareQc != null ? leaderHighPrepareQc : lastCommitQc;
        try {
            log.debug("sending PROPOSAL to all replicas: view={}, value={}, blockHash={}, parentHash={}", view, valueStr, block.getBlockHash(), parentHash);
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

        if (qc.getPhase() == Phase.PREPARE) {
            QuorumCertificate prev = lastPrepareQc;
            if (prev == null || qc.getViewNumber() > prev.getViewNumber()) {
                lastPrepareQc = qc;
            }
        }
        try {
            log.debug("sending QC to all replicas: view={}, phase={}, blockHash={}, signers={}", view, vote.getPhase(), vote.getBlockHash(), qc.getSignatures().keySet());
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
            QuorumCertificate prev = lastPrepareQc;
            if (prev == null || qc.getViewNumber() > prev.getViewNumber()) {
                lastPrepareQc = qc;
            }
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
        log.info("decided view={}, value={}", view, block.getValue());
        onDecideCallback.accept(block.getValue());
        advanceView();
    }

    private void sendVoteToLeader(int view, Vote vote) {
        try {
            int leaderId = leaderElection.getLeaderIdForView(view);
            Optional<NodeInfo> leader = config.getById(leaderId);
            if (leader.isEmpty()) return;
            log.debug("sending VOTE to leader node {}: view={}, phase={}, blockHash={}, voterId={}", leaderId, view, vote.getPhase(), vote.getBlockHash(), config.getLocalId());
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

    /** Leader id for current view (advance when leader suspected). */
    public int getCurrentLeaderId() {
        return leaderElection.getLeaderIdForView(currentView);
    }

    /** When leader is suspected (crashed), advance to next view so a new leader takes over. */
    private void advanceViewIfLeaderSuspected(FailureDetector fd) {
        int leaderId = getCurrentLeaderId();
        if (fd.isSuspected(leaderId)) {
            advanceView();
        }
    }

    public void advanceView() {
        int oldView = currentView;
        int newView = oldView + 1;
        currentView = newView;
        viewToBlock.remove(oldView);
        voteCollector.keySet().removeIf(k -> k.startsWith(oldView + ":"));
        newViewVotes.remove(oldView);
        if (!leaderElection.isLeader(newView, config.getLocalId())) {
            leaderHighPrepareQc = null;
        }
        leaderReadyForCurrentView = false;

        sendNewViewForView(newView);
    }

    private void handleNewView(NodeInfo source, QuorumCertificate highestPrepareQcFromReplica) {
        int view = currentView;
        int senderId = source.getId();
        int leaderId = leaderElection.getLeaderIdForView(view);
        if (leaderId != config.getLocalId()) {
            return;
        }
        Set<Integer> senders = newViewVotes.computeIfAbsent(view, v -> ConcurrentHashMap.newKeySet());
        senders.add(senderId);

        if (highestPrepareQcFromReplica != null) {
            QuorumCertificate currentHigh = leaderHighPrepareQc;
            if (currentHigh == null || highestPrepareQcFromReplica.getViewNumber() > currentHigh.getViewNumber()) {
                leaderHighPrepareQc = highestPrepareQcFromReplica;
            }
        }

        int count = senders.size();
        log.debug("leader {} collected NEW_VIEW for view {}: count={}/{}", leaderId, view, count, quorumSize);
        if (count >= quorumSize && !leaderReadyForCurrentView) {
            leaderReadyForCurrentView = true;
            log.info("leader {} is ready to propose in view {} after collecting {} NEW_VIEW messages (quorum={})",
                    leaderId, view, count, quorumSize);
        }
    }

    private void sendNewViewForView(int view) {
        try {
            int leaderId = leaderElection.getLeaderIdForView(view);
            Optional<NodeInfo> leader = config.getById(leaderId);
            if (leader.isEmpty()) {
                return;
            }
            QuorumCertificate prepareQcForNewView = lastPrepareQc;
            log.debug("sending NEW_VIEW to leader node {}: view={}, hasPrepareQc={}", leaderId, view, prepareQcForNewView != null);
            byte[] payload = ConsensusWire.encodeNewView(prepareQcForNewView);
            link.send(leader.get(), payload);
        } catch (IOException e) {
            throw new RuntimeException("Failed to encode NEW_VIEW", e);
        }
    }
}
