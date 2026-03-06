package depchain.consensus.hotstuff;

import depchain.config.NodeInfo;

import java.util.List;

/**
 * Round-robin leader election (L02: rotating Byzantine leader election).
 * Leader at round r is process with rank r mod N; matches project_details and HotStuff Algorithm 2.
 */
public class LeaderElection {

    private final List<NodeInfo> members;
    private final int n;

    public LeaderElection(List<NodeInfo> members) {
        this.members = List.copyOf(members);
        this.n = members.size();
    }

    public int getLeaderIdForView(int viewNumber) {
        return members.get(Math.floorMod(viewNumber, n)).getId();
    }

    public boolean isLeader(int viewNumber, int nodeId) {
        return getLeaderIdForView(viewNumber) == nodeId;
    }
}
