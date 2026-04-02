package depchain.hotstuff;

import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;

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
    private final java.util.function.Consumer<Object> onDecideCallback;
    private boolean running = true;

    private int curView = 1;
    private QuorumCertificate prepareQC = null;
    private QuorumCertificate preCommitQC = null;
    private QuorumCertificate commitQC = null;
    private QuorumCertificate lockedQC = null;
    private CountDownLatch latch;
    private byte currentPhase = PREPARE;
    private List<Message> collected = new Vector<>();
    private Queue<ClientRequest> pendingClientRequests = new ConcurrentLinkedQueue<>();
    private Map<ByteArrayWrapper, Node> nodeStore = new HashMap<>();
    private Map<String, Map<Integer, byte[]>> collectedVotes = new HashMap<>();

    public HotStuffNode(SystemConfig config, ConsensusNetwork link, Consumer<Object> onDecideCallback, FailureDetector failureDetector) {
        this.config = Objects.requireNonNull(config);
        this.link = Objects.requireNonNull(link);
        this.leaderElection = new LeaderElection(config.getMembers());
        this.quorumSize = 2 * config.getF() + 1;
        this.onDecideCallback = onDecideCallback != null ? onDecideCallback : (v) -> {};
        if (failureDetector != null) {
            failureDetector.addListener(suspected -> advanceViewIfLeaderSuspected(failureDetector));
        }
        // Log.setDebugEnabled(true);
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
                        if (!matchingMessage(msg, PREPARE, this.curView)) {
                            log.debug(config.getId(), "Message does not match");
                            return;
                        }

                        // TODO verify sig

                        String key = getVoteKey(msg);
                        if (key == null) {
                            return;
                        }

                        Map<Integer, byte[]> votes = this.collectedVotes.get(key);
                        if (votes == null) {
                            votes = new HashMap<>();
                            votes.put(src.getId(), msg.partialSig);
                            this.collectedVotes.put(key, votes);
                        } else {
                            votes.put(src.getId(), msg.partialSig);
                            if (votes.size() >= this.quorumSize) {
                                latch.countDown();
                                List<byte[]> partialSigs = new ArrayList<>();
                                for (byte[] partialSig : votes.values()) {
                                    partialSigs.add(partialSig);
                                }
                                this.prepareQC = new QuorumCertificate(msg.type, msg.viewNumber, msg.nodeHash, partialSigs);
                            }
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

                        collected.add(msg);
                        latch.countDown();
                    }
                    break;

                    case COMMIT:
                    if (this.leaderElection.isLeader(this.curView, this.config.getId())) {
                        log.debug(config.getId(), "COMMIT - Leader");
                        if (!matchingMessage(msg, PRE_COMMIT, this.curView)) {
                            log.debug(config.getId(), "Message does not match");
                            return;
                        }

                        // TODO verify sig

                        String key = getVoteKey(msg);
                        if (key == null) {
                            return;
                        }

                        Map<Integer, byte[]> votes = this.collectedVotes.get(key);
                        if (votes == null) {
                            votes = new HashMap<>();
                            votes.put(src.getId(), msg.partialSig);
                            this.collectedVotes.put(key, votes);
                        } else {
                            votes.put(src.getId(), msg.partialSig);
                            if (votes.size() >= this.quorumSize) {
                                latch.countDown();
                                List<byte[]> partialSigs = new ArrayList<>();
                                for (byte[] partialSig : votes.values()) {
                                    partialSigs.add(partialSig);
                                }
                                this.preCommitQC = new QuorumCertificate(msg.type, msg.viewNumber, msg.nodeHash, partialSigs);
                            }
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

                        collected.add(msg);
                        latch.countDown();
                    }
                    break;

                    case DECIDE:
                    if (this.leaderElection.isLeader(this.curView, this.config.getId())) {
                        log.debug(config.getId(), "DECIDE - Leader");
                        if (!matchingMessage(msg, COMMIT, this.curView)) {
                            log.debug(config.getId(), "Message does not match");
                            return;
                        }

                        // TODO verify sig

                        String key = getVoteKey(msg);
                        if (key == null) {
                            return;
                        }

                        Map<Integer, byte[]> votes = this.collectedVotes.get(key);
                        if (votes == null) {
                            votes = new HashMap<>();
                            votes.put(src.getId(), msg.partialSig);
                            this.collectedVotes.put(key, votes);
                        } else {
                            votes.put(src.getId(), msg.partialSig);
                            if (votes.size() >= this.quorumSize) {
                                latch.countDown();
                                List<byte[]> partialSigs = new ArrayList<>();
                                for (byte[] partialSig : votes.values()) {
                                    partialSigs.add(partialSig);
                                }
                                this.commitQC = new QuorumCertificate(msg.type, msg.viewNumber, msg.nodeHash, partialSigs);
                            }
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
            // TODO verify
            pendingClientRequests.add(clientRequest);
        } catch (Exception e) {
            log.error(config.getId(), e.getMessage());
        }
    }

    public boolean prepare() throws Exception {
        if (this.leaderElection.isLeader(this.curView, this.config.getId())) {
            if (waitForCount(this.quorumSize - 1)) {
                QuorumCertificate highQC = null;
                int max = 0;
                for (Message msg : collected) {
                    if (msg.justify != null && msg.justify.viewNumber > max) {
                        highQC = msg.justify;
                        max = msg.justify.viewNumber;
                    }
                }

                ClientRequest clientRequest = pendingClientRequests.poll();
                if (clientRequest == null) {
                    log.debug(config.getId(), "No pending client request");
                    return false; // TODO
                }
                Node curProposal;
                if (highQC == null) {
                    curProposal = new Node(clientRequest);
                } else {
                    curProposal = new Node(highQC.nodeHash, clientRequest);
                }
                byte[] curProposalHash = curProposal.hash();
                this.nodeStore.put(new ByteArrayWrapper(curProposalHash), curProposal);

                Message msg = new ProposalMessage(PREPARE, this.curView, curProposalHash, highQC, curProposal.serialize());

                this.collectedVotes = new HashMap<>();
                String key = getVoteKey(PRE_COMMIT, this.curView, highQC.nodeHash);
                if (key == null) {
                    log.debug(config.getId(), "Key is null");
                }
                HashMap<Integer, byte[]> votes = new HashMap<>();
                // TODO generate partialSig
                votes.put(config.getId(), null);
                this.collectedVotes.put(key, votes);
                this.prepareQC = highQC;

                broadcast(msg.serialize());
            } else {
                advanceView();
                return false;
            }
        } else {
            if (waitForCount(1)) {
                Message msg = collected.get(0);

                if (msg.justify != null) {
                    Node node = nodeStore.get(new ByteArrayWrapper(msg.nodeHash));
                    if (node != null) {
                        if (extendsFrom(msg.nodeHash, msg.justify.nodeHash) && safeNode(node, msg.justify)) {
                            Message voteMessage = new Message(PREPARE, this.curView, msg.nodeHash);
                            link.send(this.leaderElection.getLeaderIdForView(this.curView), voteMessage.serialize());
                        }
                    }
                } else {
                    Message voteMessage = new Message(PREPARE, this.curView, msg.nodeHash);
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
            if (waitForCount(1)) {
                Message msg = new Message(PRE_COMMIT, this.curView, null, this.prepareQC);
                broadcast(msg.serialize());
            } else {
                advanceView();
                return false;
            }
        } else {
            if (waitForCount(1)) {
                Message msg = collected.get(0);

                this.prepareQC = msg.justify;

                Message voteMessage = new Message(PRE_COMMIT, this.curView, msg.justify.nodeHash);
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
            if (waitForCount(1)) {
                Message msg = new Message(COMMIT, this.curView, null, this.preCommitQC);
                broadcast(msg.serialize());
            } else {
                advanceView();
                return false;
            }
        } else {
            if (waitForCount(1)) {
                Message msg = collected.get(0);

                this.lockedQC = msg.justify;

                Message voteMessage = new Message(COMMIT, this.curView, msg.justify.nodeHash);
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
            if (waitForCount(1)) {
                Message msg = new Message(DECIDE, this.curView, null, this.commitQC);
                broadcast(msg.serialize());

                if (onDecideCallback != null) {
                    Node node = this.nodeStore.get(new ByteArrayWrapper(msg.nodeHash));
                    if (node != null) {
                        onDecideCallback.accept(node.clientRequest);
                    }
                }
            }

        } else {
            if (waitForCount(1)) {
                Message msg = collected.get(0);

                if (onDecideCallback != null) {
                    Node node = this.nodeStore.get(new ByteArrayWrapper(msg.nodeHash));
                    if (node != null) {
                        onDecideCallback.accept(node.clientRequest);
                    }
                }
            }
        }

        advanceView();
    }

    public boolean waitForCount(int count) {
        this.latch = new CountDownLatch(count);
        while (true) {
            try {
                return this.latch.await(TIMEOUT, TimeUnit.MILLISECONDS);
            } catch (Exception e) {
                return false;
            }
        }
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

    private void advanceViewIfLeaderSuspected(FailureDetector fd) {
        // if (fd.isSuspected(this.leaderElection.getLeaderIdForView(this.curView))) {
        //     try {
        //         advanceView();
        //     } catch (Exception e) {
        //         log.error(config.getId(), e.getMessage());
        //     }
        // }
    }

    public boolean matchingMessage(Message msg, byte type, int viewNumber) {
        if (msg == null) {
            return false;
        }

        return msg.type == type && msg.viewNumber == viewNumber;
    }

    public boolean matchingQC(QuorumCertificate qc, byte type, int viewNumber) {
        if (qc == null) {
            return false;
        }

        return qc.type == type && qc.viewNumber == viewNumber;
    }

    public boolean extendsFrom(byte[] childHash, byte[] ancestorHash) {
        while (childHash != null) {
            if (Arrays.equals(childHash, ancestorHash)) {
                return true;
            }

            Node node = nodeStore.get(new ByteArrayWrapper(childHash));
            if (node == null) return false;

            childHash = node.parentHash;
        }

        return false;
    }

    public boolean safeNode(Node node, QuorumCertificate qc) {
        if (node == null || qc == null) {
            return false;
        }

        if (this.lockedQC == null) {
            return true;
        }

        return extendsFrom(node.parentHash, this.lockedQC.nodeHash) || qc.viewNumber > lockedQC.viewNumber;
    }

    private void broadcast(byte[] payload) {
        for (NodeInfo member : config.getMembers()) {
            if (member.getId() == config.getId()) continue;
            link.send(member.getId(), payload);
        }
    }

    private String getVoteKey(Message msg) {
        if (msg.partialSig == null) {
            log.debug(config.getId(), "Vote has no signature");
            return null;
        }

        return new String(msg.type + ":" + msg.viewNumber + ":" + Base64.getEncoder().encodeToString(msg.nodeHash));
    }

    private String getVoteKey(byte type, int viewNumber, byte[] nodeHash) {
        return new String(type + ":" + viewNumber + ":" + Base64.getEncoder().encodeToString(nodeHash));
    }
}
