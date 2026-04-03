package depchain.hotstuff;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Vector;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.util.HashSet;
import java.util.Set;

import com.weavechain.curve25519.EdwardsPoint;
import com.weavechain.curve25519.Scalar;
import com.weavechain.sig.ThresholdSigEd25519;
import com.weavechain.sig.ThresholdSigEd25519Params;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;
import depchain.crypto.Crypto;
import depchain.failure.FailureDetector;
import depchain.network.ConsensusNetwork;
import depchain.util.Log;

public class HotStuffNode {
    private static final byte NEW_VIEW = 0;
    private static final byte PREPARE = 1;
    private static final byte PRE_COMMIT = 2;
    private static final byte COMMIT = 3;
    private static final byte DECIDE = 4;
    public static final byte NORMAL = 0;
    public static final byte PROPOSAL = 1;
    private static final long TIMEOUT = 10000;

    private static final Log log = new Log(HotStuffNode.class, true);

    private final SystemConfig config;
    private final ConsensusNetwork link;
    private final LeaderElection leaderElection;
    private final int quorumSize;
    private final Consumer<Object> onDecideCallback;
    private volatile boolean running = true;

    private int curView = 1;
    /** Set by advanceViewIfLeaderSuspected; causes waitForCount to return false. */
    private volatile boolean viewChangePending = false;
    private QuorumCertificate prepareQC = null;
    private QuorumCertificate preCommitQC = null;
    private QuorumCertificate commitQC = null;
    private QuorumCertificate lockedQC = null;
    // Initialised to 0 so any stray countDown() before the first waitForCount() is a no-op
    private volatile CountDownLatch latch = new CountDownLatch(0);
    private byte currentPhase = PREPARE;
    private List<Message> collected = new Vector<>();
    // LinkedBlockingQueue so the leader can do a timed blocking poll in prepare()
    private final BlockingQueue<ClientRequest> pendingClientRequests = new LinkedBlockingQueue<>();
    private Map<ByteArrayWrapper, Node> nodeStore = new HashMap<>();
    private Map<String, Map<Integer, byte[]>> collectedVotes = new HashMap<>();

    public HotStuffNode(SystemConfig config, ConsensusNetwork link, Consumer<Object> onDecideCallback,
            FailureDetector failureDetector) {
        this.config = Objects.requireNonNull(config);
        this.link = Objects.requireNonNull(link);
        this.leaderElection = new LeaderElection(config.getMembers());
        this.quorumSize = 2 * config.getF() + 1;
        this.onDecideCallback = onDecideCallback != null ? onDecideCallback : (v) -> {};
        if (failureDetector != null) {
            failureDetector.addListener(suspected -> advanceViewIfLeaderSuspected(failureDetector));
        }
    }

    public void run() {
        try {
            Message msg = new Message(NEW_VIEW, 0, null, this.prepareQC);
            if (this.leaderElection.getLeaderIdForView(1) != this.config.getId()) {
                this.link.send(this.leaderElection.getLeaderIdForView(1), msg.serialize());
            }
        } catch (Exception e) {
            log.error(config.getId(), e.getMessage());
        }

        while (running) {
            try {
                if (!prepare()) {
                    continue;
                }
                this.currentPhase = PRE_COMMIT;
                if (!preCommit()) {
                    continue;
                }
                this.currentPhase = COMMIT;
                if (!commit()) {
                    continue;
                }
                this.currentPhase = DECIDE;
                decide();
            } catch (Exception e) {
                log.error(e.getMessage());
            }
        }
    }

    public void deliver(NodeInfo src, byte[] payload) {
        log.debug(config.getId(), "here");
        try {
            Message msg = Message.deserialize(payload);
            if (msg instanceof ProposalMessage) {
                ProposalMessage pm = (ProposalMessage) msg;
                Node node = Node.deserialize(pm.nodeBytes);
                nodeStore.put(new ByteArrayWrapper(pm.nodeHash), node);
            }

            switch (currentPhase) {
                case PREPARE:
                    if (this.leaderElection.isLeader(this.curView, this.config.getId())) {
                        log.debug(config.getId(), "PREPARE - Leader");
                        if (!matchingMessage(msg, NEW_VIEW, this.curView - 1)) {
                            log.debug(config.getId(), "Message does not match");
                            return;
                        }
                        collected.add(msg);
                        latch.countDown();
                    } else {
                        log.debug(config.getId(), "PREPARE - Replica");
                        if (!this.leaderElection.isLeader(this.curView, src.getId())) {
                            log.debug(config.getId(), "Not the leader");
                            return;
                        }
                        if (!matchingMessage(msg, PREPARE, this.curView)) {
                            log.debug(config.getId(), "Message does not match");
                            return;
                        }
                        collected.add(msg);
                        latch.countDown();
                    }
                    break;

                case PRE_COMMIT:
                    if (this.leaderElection.isLeader(this.curView, this.config.getId())) {
                        log.debug(config.getId(), "PRE-COMMIT - Leader");
                        // Collecting PREPARE votes from replicas
                        if (!matchingMessage(msg, PREPARE, this.curView)) {
                            log.debug(config.getId(), "Message does not match");
                            return;
                        }
                        // Verify the sender's RSA signature over (PREPARE, viewNumber, nodeHash)
                        NodeInfo voter1 = config.getById(src.getId());
                        if (voter1 != null && !verifyVote(msg.type, msg.viewNumber, msg.nodeHash,
                                msg.partialSig, voter1.getPublicKey())) {
                            log.warn(config.getId(), "Invalid PREPARE vote sig from node {}, ignoring", src.getId());
                            return;
                        }
                        String key = getVoteKey(msg);
                        if (key == null) return;
                        Map<Integer, byte[]> votes =
                                this.collectedVotes.computeIfAbsent(key, k -> new HashMap<>());
                        votes.put(src.getId(), msg.partialSig);
                        if (votes.size() >= this.quorumSize) {
                            // Build a T-of-N threshold signature over the quorum
                            byte[] qcSig = buildThresholdQCSig(
                                    msg.type, msg.viewNumber, msg.nodeHash, votes.keySet());
                            this.prepareQC = new QuorumCertificate(
                                    msg.type, msg.viewNumber, msg.nodeHash, qcSig);
                            latch.countDown();
                        }
                    } else {
                        log.debug(config.getId(), "PRE-COMMIT - Replica");
                        if (!this.leaderElection.isLeader(this.curView, src.getId())) {
                            log.debug(config.getId(), "Not the leader");
                            return;
                        }
                        if (!matchingQC(msg.justify, PREPARE, this.curView)) {
                            log.debug(config.getId(), "Message does not match");
                            return;
                        }
                        // Verify the threshold QC signature (falls back to RSA if no params)
                        int leaderId1 = leaderElection.getLeaderIdForView(this.curView);
                        NodeInfo leaderInfo1 = config.getById(leaderId1);
                        PublicKey rsa1 = leaderInfo1 != null ? leaderInfo1.getPublicKey() : null;
                        if (!verifyThresholdQC(msg.justify.type, msg.justify.viewNumber,
                                msg.justify.nodeHash, msg.justify.signature, rsa1)) {
                            log.warn(config.getId(), "Invalid prepareQC signature from leader {}, ignoring", leaderId1);
                            return;
                        }
                        collected.add(msg);
                        latch.countDown();
                    }
                    break;

                case COMMIT:
                    if (this.leaderElection.isLeader(this.curView, this.config.getId())) {
                        log.debug(config.getId(), "COMMIT - Leader");
                        // Collecting PRE_COMMIT votes from replicas
                        if (!matchingMessage(msg, PRE_COMMIT, this.curView)) {
                            log.debug(config.getId(), "Message does not match");
                            return;
                        }
                        // Verify the sender's RSA signature over (PRE_COMMIT, viewNumber, nodeHash)
                        NodeInfo voter2 = config.getById(src.getId());
                        if (voter2 != null && !verifyVote(msg.type, msg.viewNumber, msg.nodeHash,
                                msg.partialSig, voter2.getPublicKey())) {
                            log.warn(config.getId(), "Invalid PRE_COMMIT vote sig from node {}, ignoring", src.getId());
                            return;
                        }
                        String key = getVoteKey(msg);
                        if (key == null) return;
                        Map<Integer, byte[]> votes =
                                this.collectedVotes.computeIfAbsent(key, k -> new HashMap<>());
                        votes.put(src.getId(), msg.partialSig);
                        if (votes.size() >= this.quorumSize) {
                            byte[] qcSig = buildThresholdQCSig(
                                    msg.type, msg.viewNumber, msg.nodeHash, votes.keySet());
                            this.preCommitQC = new QuorumCertificate(
                                    msg.type, msg.viewNumber, msg.nodeHash, qcSig);
                            latch.countDown();
                        }
                    } else {
                        log.debug(config.getId(), "COMMIT - Replica");
                        if (!this.leaderElection.isLeader(this.curView, src.getId())) {
                            log.debug(config.getId(), "Not the leader");
                            return;
                        }
                        if (!matchingQC(msg.justify, PRE_COMMIT, this.curView)) {
                            log.debug(config.getId(), "Message does not match");
                            return;
                        }
                        // Verify the threshold QC signature
                        int leaderId2 = leaderElection.getLeaderIdForView(this.curView);
                        NodeInfo leaderInfo2 = config.getById(leaderId2);
                        PublicKey rsa2 = leaderInfo2 != null ? leaderInfo2.getPublicKey() : null;
                        if (!verifyThresholdQC(msg.justify.type, msg.justify.viewNumber,
                                msg.justify.nodeHash, msg.justify.signature, rsa2)) {
                            log.warn(config.getId(), "Invalid preCommitQC signature from leader {}, ignoring", leaderId2);
                            return;
                        }
                        collected.add(msg);
                        latch.countDown();
                    }
                    break;

                case DECIDE:
                    if (this.leaderElection.isLeader(this.curView, this.config.getId())) {
                        log.debug(config.getId(), "DECIDE - Leader");
                        // Collecting COMMIT votes from replicas
                        if (!matchingMessage(msg, COMMIT, this.curView)) {
                            log.debug(config.getId(), "Message does not match");
                            return;
                        }
                        // Verify the sender's RSA signature over (COMMIT, viewNumber, nodeHash)
                        NodeInfo voter3 = config.getById(src.getId());
                        if (voter3 != null && !verifyVote(msg.type, msg.viewNumber, msg.nodeHash,
                                msg.partialSig, voter3.getPublicKey())) {
                            log.warn(config.getId(), "Invalid COMMIT vote sig from node {}, ignoring", src.getId());
                            return;
                        }
                        String key = getVoteKey(msg);
                        if (key == null) return;
                        Map<Integer, byte[]> votes =
                                this.collectedVotes.computeIfAbsent(key, k -> new HashMap<>());
                        votes.put(src.getId(), msg.partialSig);
                        if (votes.size() >= this.quorumSize) {
                            byte[] qcSig = buildThresholdQCSig(
                                    msg.type, msg.viewNumber, msg.nodeHash, votes.keySet());
                            this.commitQC = new QuorumCertificate(
                                    msg.type, msg.viewNumber, msg.nodeHash, qcSig);
                            latch.countDown();
                        }
                    } else {
                        log.debug(config.getId(), "DECIDE - Replica");
                        if (!this.leaderElection.isLeader(this.curView, src.getId())) {
                            log.debug(config.getId(), "Not the leader");
                            return;
                        }
                        if (!matchingQC(msg.justify, COMMIT, this.curView)) {
                            log.debug(config.getId(), "Message does not match");
                            return;
                        }
                        // Verify the threshold QC signature
                        int leaderId3 = leaderElection.getLeaderIdForView(this.curView);
                        NodeInfo leaderInfo3 = config.getById(leaderId3);
                        PublicKey rsa3 = leaderInfo3 != null ? leaderInfo3.getPublicKey() : null;
                        if (!verifyThresholdQC(msg.justify.type, msg.justify.viewNumber,
                                msg.justify.nodeHash, msg.justify.signature, rsa3)) {
                            log.warn(config.getId(), "Invalid commitQC signature from leader {}, ignoring", leaderId3);
                            return;
                        }
                        collected.add(msg);
                        latch.countDown();
                    }
                    break;

                default:
                    break;
            }
        } catch (Exception e) {
            log.error(config.getId(), e.getMessage());
        }
    }

    public void deliverClientRequest(NodeInfo src, byte[] payload) {
        try {
            ClientRequest clientRequest = ClientRequest.deserialize(payload);
            pendingClientRequests.add(clientRequest);
        } catch (Exception e) {
            log.error(config.getId(), e.getMessage());
        }
    }

    /** Convenience method for tests and Stage-1 compatibility. */
    public void propose(String value) {
        try {
            int reqId = (int) (System.nanoTime() & 0x7FFF_FFFF);
            ClientRequest req = new ClientRequest(config.getId(), reqId, value, new byte[0]);
            deliverClientRequest(config.getNode(), req.serialize());
        } catch (Exception e) {
            log.error(config.getId(), e.getMessage());
        }
    }

    public boolean prepare() throws Exception {
        if (this.leaderElection.isLeader(this.curView, this.config.getId())) {
            // Wait for n-1 NEW_VIEW messages (quorumSize-1 from other nodes + self is implicit)
            if (waitForCount(this.quorumSize - 1)) {
                QuorumCertificate highQC = null;
                int max = 0;
                for (Message msg : collected) {
                    if (msg.justify != null && msg.justify.viewNumber > max) {
                        highQC = msg.justify;
                        max = msg.justify.viewNumber;
                    }
                }

                // Block (up to TIMEOUT) so a proposal submitted just after start()
                // is not missed by a too-fast poll() returning null.
                ClientRequest clientRequest;
                try {
                    clientRequest = pendingClientRequests.poll(TIMEOUT, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    clientRequest = null;
                }
                if (clientRequest == null) {
                    log.debug(config.getId(), "No pending client request, advancing view");
                    advanceView();
                    return false;
                }

                Node curProposal = (highQC == null)
                        ? new Node(clientRequest)
                        : new Node(highQC.nodeHash, clientRequest);
                byte[] curProposalHash = curProposal.hash();
                this.nodeStore.put(new ByteArrayWrapper(curProposalHash), curProposal);

                Message msg = new ProposalMessage(
                        PREPARE, this.curView, curProposalHash, highQC, curProposal.serialize());

                // Reset vote map; seed it with the leader's own PREPARE vote
                this.collectedVotes = new HashMap<>();
                String key = getVoteKey(PREPARE, this.curView, curProposalHash);
                byte[] leaderSig = signVote(PREPARE, this.curView, curProposalHash);
                HashMap<Integer, byte[]> votes = new HashMap<>();
                votes.put(config.getId(), leaderSig);
                this.collectedVotes.put(key, votes);
                this.prepareQC = highQC; // will be replaced once quorum of PREPARE votes is collected

                broadcast(msg.serialize());
            } else {
                advanceView();
                return false;
            }
        } else {
            if (waitForCount(1)) {
                Message msg = collected.get(collected.size() - 1);

                if (msg.justify != null) {
                    Node node = nodeStore.get(new ByteArrayWrapper(msg.nodeHash));
                    if (node != null) {
                        if (extendsFrom(msg.nodeHash, msg.justify.nodeHash)
                                && safeNode(node, msg.justify)) {
                            byte[] sig = signVote(PREPARE, this.curView, msg.nodeHash);
                            Message voteMessage = new Message(PREPARE, this.curView, msg.nodeHash, null, sig);
                            link.send(this.leaderElection.getLeaderIdForView(this.curView),
                                    voteMessage.serialize());
                        }
                    }
                } else {
                    // First view: no justify — vote unconditionally
                    byte[] sig = signVote(PREPARE, this.curView, msg.nodeHash);
                    Message voteMessage = new Message(PREPARE, this.curView, msg.nodeHash, null, sig);
                    link.send(this.leaderElection.getLeaderIdForView(this.curView), voteMessage.serialize());
                }
            } else {
                advanceView();
                return false;
            }
        }
        return true;
    }

    public boolean preCommit() throws Exception {
        if (this.leaderElection.isLeader(this.curView, this.config.getId())) {
            // waitForCount(1): unblocked in deliver() when quorum of PREPARE votes arrives
            if (waitForCount(1)) {
                // prepareQC was just updated by deliver(); add leader's PRE_COMMIT self-vote
                // for the subsequent COMMIT-phase collection
                if (this.prepareQC != null) {
                    String key = getVoteKey(PRE_COMMIT, this.curView, this.prepareQC.nodeHash);
                    byte[] leaderSig = signVote(PRE_COMMIT, this.curView, this.prepareQC.nodeHash);
                    this.collectedVotes.computeIfAbsent(key, k -> new HashMap<>())
                            .put(config.getId(), leaderSig);
                }
                Message msg = new Message(PRE_COMMIT, this.curView, null, this.prepareQC);
                broadcast(msg.serialize());
            } else {
                advanceView();
                return false;
            }
        } else {
            if (waitForCount(1)) {
                Message msg = collected.get(collected.size() - 1);
                this.prepareQC = msg.justify;
                byte[] sig = signVote(PRE_COMMIT, this.curView, msg.justify.nodeHash);
                Message voteMessage = new Message(PRE_COMMIT, this.curView, msg.justify.nodeHash, null, sig);
                link.send(this.leaderElection.getLeaderIdForView(this.curView), voteMessage.serialize());
            } else {
                advanceView();
                return false;
            }
        }
        return true;
    }

    public boolean commit() throws Exception {
        if (this.leaderElection.isLeader(this.curView, this.config.getId())) {
            // waitForCount(1): unblocked when quorum of PRE_COMMIT votes arrives
            if (waitForCount(1)) {
                // preCommitQC just updated; add COMMIT self-vote for DECIDE phase
                if (this.preCommitQC != null) {
                    String key = getVoteKey(COMMIT, this.curView, this.preCommitQC.nodeHash);
                    byte[] leaderSig = signVote(COMMIT, this.curView, this.preCommitQC.nodeHash);
                    this.collectedVotes.computeIfAbsent(key, k -> new HashMap<>())
                            .put(config.getId(), leaderSig);
                }
                Message msg = new Message(COMMIT, this.curView, null, this.preCommitQC);
                broadcast(msg.serialize());
            } else {
                advanceView();
                return false;
            }
        } else {
            if (waitForCount(1)) {
                Message msg = collected.get(collected.size() - 1);
                this.lockedQC = msg.justify;
                byte[] sig = signVote(COMMIT, this.curView, msg.justify.nodeHash);
                Message voteMessage = new Message(COMMIT, this.curView, msg.justify.nodeHash, null, sig);
                link.send(this.leaderElection.getLeaderIdForView(this.curView), voteMessage.serialize());
            } else {
                advanceView();
                return false;
            }
        }
        return true;
    }

    public void decide() throws Exception {
        if (this.leaderElection.isLeader(this.curView, this.config.getId())) {
            // waitForCount(1): unblocked when quorum of COMMIT votes arrives
            if (waitForCount(1)) {
                byte[] nodeHash = (this.commitQC != null) ? this.commitQC.nodeHash : null;
                // Pass nodeHash explicitly so replicas can look up the ClientRequest
                Message msg = new Message(DECIDE, this.curView, nodeHash, this.commitQC);
                broadcast(msg.serialize());

                if (nodeHash != null) {
                    Node node = this.nodeStore.get(new ByteArrayWrapper(nodeHash));
                    if (node != null) {
                        onDecideCallback.accept(node.clientRequest);
                    }
                }
            }
        } else {
            if (waitForCount(1)) {
                Message msg = collected.get(collected.size() - 1);
                // nodeHash carried directly in the DECIDE message; fall back to justify if absent
                byte[] nodeHash = msg.nodeHash;
                if (nodeHash == null && msg.justify != null) {
                    nodeHash = msg.justify.nodeHash;
                }
                if (nodeHash != null) {
                    Node node = this.nodeStore.get(new ByteArrayWrapper(nodeHash));
                    if (node != null) {
                        onDecideCallback.accept(node.clientRequest);
                    }
                }
            }
        }
        advanceView();
    }

    /**
     * Creates a fresh latch for {@code count} countdowns, clears the collected-message list,
     * then blocks until the latch reaches zero or the timeout elapses.
     * Returns {@code true} if the required count was reached, {@code false} on timeout or
     * when the failure-detector triggers a view change (viewChangePending).
     *
     * <p>The FD-triggered case is distinguished from a real message by checking whether
     * {@code collected} is still empty after the latch unblocks.  In leader phases the
     * latch is unblocked by {@code collectedVotes} logic (collected stays empty), so
     * {@code viewChangePending} alone decides there.
     */
    public boolean waitForCount(int count) {
        viewChangePending = false;
        this.latch = new CountDownLatch(count);
        this.collected.clear();
        try {
            boolean reached = this.latch.await(TIMEOUT, TimeUnit.MILLISECONDS);
            // FD unblocked the latch but no real message arrived — treat as timeout.
            if (viewChangePending && collected.isEmpty()) {
                return false;
            }
            return reached;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Returns the current HotStuff view number (useful for demos and tests). */
    public int getCurrentView() {
        return curView;
    }

    public void advanceView() {
        try {
            log.debug(this.config.getId(), "Advancing view to {}", this.curView + 1);
            Message msg = new Message(NEW_VIEW, this.curView, null, this.prepareQC);
            this.link.send(this.leaderElection.getLeaderIdForView(this.curView + 1), msg.serialize());
            this.curView += 1;
            this.currentPhase = PREPARE;
        } catch (Exception e) {
            log.error(config.getId(), e.getMessage());
        }
    }

    /**
     * Called by the failure detector when the current view's leader is suspected.
     * Marks {@code viewChangePending} so {@code waitForCount} returns {@code false},
     * then unblocks the latch so the main loop exits quickly and calls advanceView().
     */
    private void advanceViewIfLeaderSuspected(FailureDetector fd) {
        if (fd.isSuspected(this.leaderElection.getLeaderIdForView(this.curView))) {
            viewChangePending = true;
            CountDownLatch current = this.latch;
            if (current != null) {
                while (current.getCount() > 0) {
                    current.countDown();
                }
            }
        }
    }

    public boolean matchingMessage(Message msg, byte type, int viewNumber) {
        if (msg == null) return false;
        return msg.type == type && msg.viewNumber == viewNumber;
    }

    public boolean matchingQC(QuorumCertificate qc, byte type, int viewNumber) {
        if (qc == null) return false;
        return qc.type == type && qc.viewNumber == viewNumber;
    }

    public boolean extendsFrom(byte[] childHash, byte[] ancestorHash) {
        while (childHash != null) {
            if (Arrays.equals(childHash, ancestorHash)) return true;
            Node node = nodeStore.get(new ByteArrayWrapper(childHash));
            if (node == null) return false;
            childHash = node.parentHash;
        }
        return false;
    }

    public boolean safeNode(Node node, QuorumCertificate qc) {
        if (node == null || qc == null) return false;
        if (this.lockedQC == null) return true;
        return extendsFrom(node.parentHash, this.lockedQC.nodeHash)
                || qc.viewNumber > lockedQC.viewNumber;
    }

    private void broadcast(byte[] payload) {
        for (NodeInfo member : config.getMembers()) {
            if (member.getId() == config.getId()) continue;
            link.send(member.getId(), payload);
        }
    }

    /**
     * Computes the vote-aggregation key from a received vote message.
     * The key is {@code type:viewNumber:base64(nodeHash)}.
     * Returns {@code null} if nodeHash is absent (message cannot be aggregated).
     */
    private String getVoteKey(Message msg) {
        if (msg.nodeHash == null) {
            log.debug(config.getId(), "Vote has no nodeHash");
            return null;
        }
        return msg.type + ":" + msg.viewNumber + ":"
                + Base64.getEncoder().encodeToString(msg.nodeHash);
    }

    private String getVoteKey(byte type, int viewNumber, byte[] nodeHash) {
        if (nodeHash == null) return null;
        return type + ":" + viewNumber + ":" + Base64.getEncoder().encodeToString(nodeHash);
    }

    /**
     * Serialises the (type, viewNumber, nodeHash) triple that is signed/verified for votes and QCs.
     */
    private byte[] buildVoteContent(byte type, int viewNumber, byte[] nodeHash) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeByte(type);
        out.writeInt(viewNumber);
        if (nodeHash != null) out.write(nodeHash);
        out.flush();
        return baos.toByteArray();
    }

    /**
     * Signs the (type, viewNumber, nodeHash) triple with this node's private RSA key.
     * Used to produce the {@code partialSig} field of vote messages and the combined
     * signature stored in a {@link QuorumCertificate}.
     */
    private byte[] signVote(byte type, int viewNumber, byte[] nodeHash) {
        try {
            return Crypto.sign(buildVoteContent(type, viewNumber, nodeHash), config.getPrivateKey());
        } catch (Exception e) {
            log.error(config.getId(), "Failed to sign vote: " + e.getMessage());
            return new byte[0];
        }
    }

    /**
     * Verifies that {@code sig} is a valid RSA signature over the (type, viewNumber, nodeHash)
     * triple produced by the holder of {@code pubKey}.
     * Used only for individual vote authenticity; QC verification uses the threshold scheme.
     */
    private boolean verifyVote(byte type, int viewNumber, byte[] nodeHash, byte[] sig, PublicKey pubKey) {
        try {
            if (sig == null || sig.length == 0 || pubKey == null) return false;
            return Crypto.verify(buildVoteContent(type, viewNumber, nodeHash), sig, pubKey);
        } catch (Exception e) {
            log.error(config.getId(), "Vote verification error: " + e.getMessage());
            return false;
        }
    }

    /**
     * Builds a T-of-N Ed25519 threshold signature over (type, viewNumber, nodeHash)
     * using exactly {@code quorumSize} signer IDs from {@code voterIds}.
     *
     * <p>This simulates the two-round distributed protocol in-process (the leader
     * holds the full {@link ThresholdSigEd25519Params} and acts as coordinator).
     * In a truly distributed deployment, Rounds 1 and 2 would involve network
     * messages between the leader and the signers.
     *
     * <p>Falls back to the leader's individual RSA signature when threshold
     * params are not available (e.g., configs loaded from config files).
     */
    private byte[] buildThresholdQCSig(byte type, int viewNumber, byte[] nodeHash, Set<Integer> voterIds) {
        ThresholdSigEd25519Params params = config.getThresholdParams();
        ThresholdSigEd25519 tsig = config.getThresholdSig();
        if (params == null || tsig == null) {
            return signVote(type, viewNumber, nodeHash); // fallback
        }
        try {
            // Pick exactly quorumSize participants (Shamir reconstruction needs exactly T shares)
            Set<Integer> signers = new HashSet<>();
            for (Integer id : voterIds) {
                signers.add(id);
                if (signers.size() >= quorumSize) break;
            }
            if (signers.size() < quorumSize) {
                return signVote(type, viewNumber, nodeHash); // fallback: not enough signers
            }

            // The message is the Base64 encoding of the canonical vote content bytes
            String toSign = Base64.getEncoder()
                    .encodeToString(buildVoteContent(type, viewNumber, nodeHash));

            // Round 1 (simulated in-process): collect nonce commitments from each signer
            List<EdwardsPoint> Ri = tsig.gatherRi(params, toSign, signers);
            EdwardsPoint R = tsig.computeR(Ri);

            // Round 2 (simulated in-process): collect partial signatures from each signer
            Scalar k = tsig.computeK(params.getPublicKey(), R, toSign);
            List<Scalar> partials = tsig.gatherSignatures(params, k, signers);

            // Combine into a single threshold signature
            return tsig.computeSignature(R, partials);
        } catch (Exception e) {
            log.error(config.getId(), "Threshold QC signature failed: " + e.getMessage());
            return signVote(type, viewNumber, nodeHash); // fallback
        }
    }

    /**
     * Verifies a threshold QC signature over (type, viewNumber, nodeHash) using
     * the shared Ed25519 public key.  Any {@code 2f+1} honest nodes that
     * participated in building the QC suffice to produce a valid signature.
     *
     * <p>Falls back to the RSA individual-vote check when threshold params are
     * unavailable, for backward compatibility with file-based configs.
     */
    private boolean verifyThresholdQC(byte type, int viewNumber, byte[] nodeHash,
                                      byte[] sig, PublicKey rsaFallbackKey) {
        ThresholdSigEd25519Params params = config.getThresholdParams();
        if (params == null) {
            // No threshold params — fallback to RSA verification
            return verifyVote(type, viewNumber, nodeHash, sig, rsaFallbackKey);
        }
        if (sig == null || sig.length == 0) return false;
        try {
            String toSign = Base64.getEncoder()
                    .encodeToString(buildVoteContent(type, viewNumber, nodeHash));
            return ThresholdSigEd25519.verify(
                    params.getPublicKey(), sig, toSign.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            log.error(config.getId(), "Threshold QC verification error: " + e.getMessage());
            return false;
        }
    }
}
