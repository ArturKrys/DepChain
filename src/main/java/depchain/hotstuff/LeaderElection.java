package depchain.hotstuff;

import depchain.config.NodeInfo;

import java.util.List;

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
