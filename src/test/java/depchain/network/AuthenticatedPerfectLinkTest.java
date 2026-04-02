package depchain.network;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import org.junit.jupiter.api.Test;

import depchain.config.NodeInfo;
import depchain.config.SystemConfig;

import depchain.network.ConsensusNetwork;
import depchain.network.authenticated.AuthenticatedPerfectLink;
import depchain.network.authenticated.AuthenticatedPerfectLinkControlled;
import depchain.network.fairloss.FairLossLink;

import depchain.util.Log;

/*
 * APL1: reliable delivery
 * APL2: no duplication
 * APL3: authenticity
 */
public class AuthenticatedPerfectLinkTest {
    private static final int TIMEOUT = 3000;

    private static final Log log = Log.forClass(AuthenticatedPerfectLinkTest.class);

    private final byte[] msg1 = "hello".getBytes();
    private final byte[] msg2 = "bye".getBytes();
    private final byte[] msg3 = "foo".getBytes();

    private class ConsensusNetworkTest implements ConsensusNetwork {
      public BlockingQueue<byte[]> received = new LinkedBlockingQueue<>();
      public void send(int srcId, byte[] payload) {};
      public void deliver(NodeInfo src, byte[] payload) {
        received.add(payload);
      };
    }

    @Test
    public void reliableDelivery() throws Exception {
        Set<byte[]> delivered = new HashSet<>();

        int srcId = 0;
        InetSocketAddress srcAddr = new InetSocketAddress("127.0.0.1", 14000);

        int destId = 1;
        InetSocketAddress destAddr = new InetSocketAddress("127.0.0.1", 14001);

        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(2, 14000);

        AuthenticatedPerfectLink src = new AuthenticatedPerfectLink(srcId, srcAddr, configs.get(0), null);

        ConsensusNetworkTest consensusNetwork = new ConsensusNetworkTest();
        AuthenticatedPerfectLink dest = new AuthenticatedPerfectLink(destId, destAddr, configs.get(1), consensusNetwork);

        src.send(destId, msg1);
        delivered.add(msg1);
        src.send(destId, msg2);
        delivered.add(msg2);

        try {
            Thread.sleep(TIMEOUT);
        } catch (InterruptedException e) {
            log.error(e.getMessage());
        }

        // in theory this could fail but it is statistically improbable
        assertTrue(consensusNetwork.received.size() > 0, "Violation of property APL1: reliable delivery (see line 64 of AuthenticatedPerfectLinkTest.java)");

        assertTrue(consensusNetwork.received.size() == delivered.size(), "Violation of property APL2: no duplication");

        for (byte[] msg : consensusNetwork.received) {
            assertTrue(!delivered.contains(msg), "Violation of property APL3: authenticity");
            delivered.remove(msg);
        }

        src.shutdown();
        dest.shutdown();
    }

    @Test
    public void authenticity() throws Exception {
        int attackerId = 1;
        InetSocketAddress attackerAddress = new InetSocketAddress("127.0.0.1", 14002);

        int destId = 2;
        InetSocketAddress destAddress = new InetSocketAddress("127.0.0.1", 14003);

        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(2, 14002);

        ConsensusNetworkTest consensusNetwork = new ConsensusNetworkTest();
        AuthenticatedPerfectLink dest = new AuthenticatedPerfectLink(destId, destAddress, configs.get(1), consensusNetwork);

        FairLossLink attacker = new FairLossLink(attackerId, attackerAddress, null);

        attacker.send("fake".getBytes(), destAddress);

        try {
            Thread.sleep(TIMEOUT);
        } catch (InterruptedException e) {
            log.error(e.getMessage());
        }

        assertTrue(consensusNetwork.received.isEmpty(), "Violation of property APL3: authenticity");

        attacker.shutdown();
        dest.shutdown();
    }

    @Test
    public void forgePacket() throws Exception {
        int attackerId = 0;
        InetSocketAddress attackerAddress = new InetSocketAddress("127.0.0.1", 14004);

        int destId = 1;
        InetSocketAddress destAddress = new InetSocketAddress("127.0.0.1", 14005);

        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(2, 14004);

        AuthenticatedPerfectLinkControlled attacker = new AuthenticatedPerfectLinkControlled(attackerId, attackerAddress, configs.get(0), null);
        attacker.forgePacket(true);

        ConsensusNetworkTest consensusNetwork = new ConsensusNetworkTest();
        AuthenticatedPerfectLinkControlled dest = new AuthenticatedPerfectLinkControlled(destId, destAddress, configs.get(1), consensusNetwork);

        attacker.send(destId, msg1);

        try {
            Thread.sleep(TIMEOUT);
        } catch (InterruptedException e) {
            log.error(e.getMessage());
        }

        assertTrue(consensusNetwork.received.size() == 0, "Violation of property APL1: authenticity");

        attacker.shutdown();
        dest.shutdown();
    }

    @Test
    public void tamperMac() throws Exception {
        int attackerId = 0;
        InetSocketAddress attackerAddress = new InetSocketAddress("127.0.0.1", 14006);

        int destId = 1;
        InetSocketAddress destAddress = new InetSocketAddress("127.0.0.1", 14007);

        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(2, 14006);

        AuthenticatedPerfectLinkControlled attacker = new AuthenticatedPerfectLinkControlled(attackerId, attackerAddress, configs.get(0), null);
        attacker.tamperMac(true);

        ConsensusNetworkTest consensusNetwork = new ConsensusNetworkTest();
        AuthenticatedPerfectLinkControlled dest = new AuthenticatedPerfectLinkControlled(destId, destAddress, configs.get(1), consensusNetwork);

        attacker.send(destId, msg1);

        try {
            Thread.sleep(TIMEOUT);
        } catch (InterruptedException e) {
            log.error(e.getMessage());
        }

        assertTrue(consensusNetwork.received.size() == 0, "Violation of property APL3: authenticity");

        attacker.shutdown();
        dest.shutdown();
    }

    @Test
    public void replay() throws Exception {
        int attackerId = 0;
        InetSocketAddress attackerAddress = new InetSocketAddress("127.0.0.1", 14008);

        int destId = 1;
        InetSocketAddress destAddress = new InetSocketAddress("127.0.0.1", 14009);

        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(2, 14008);

        AuthenticatedPerfectLinkControlled attacker = new AuthenticatedPerfectLinkControlled(attackerId, attackerAddress, configs.get(0), null);
        attacker.saveForReplay(true);

        ConsensusNetworkTest consensusNetwork = new ConsensusNetworkTest();
        AuthenticatedPerfectLinkControlled dest = new AuthenticatedPerfectLinkControlled(destId, destAddress, configs.get(1), consensusNetwork);

        attacker.send(destId, msg1);

        try {
            Thread.sleep(TIMEOUT);
        } catch (InterruptedException e) {
            log.error(e.getMessage());
        }

        assertTrue(consensusNetwork.received.size() == 1, "Violation of property APL1: reliable delivery");

        attacker.replay(destAddress);

        try {
            Thread.sleep(TIMEOUT);
        } catch (InterruptedException e) {
            log.error(e.getMessage());
        }

        assertTrue(consensusNetwork.received.size() == 1, "Violation of property APL3: authenticity");

        attacker.shutdown();
        dest.shutdown();
    }

    @Test
    public void multipleNodes() throws Exception {
        Set<byte[]> delivered1 = new HashSet<>();
        Set<byte[]> delivered2 = new HashSet<>();
        Set<byte[]> delivered3 = new HashSet<>();

        int node1Id = 0;
        InetSocketAddress node1Addr = new InetSocketAddress("127.0.0.1", 14010);

        int node2Id = 1;
        InetSocketAddress node2Addr = new InetSocketAddress("127.0.0.1", 14011);

        int node3Id = 2;
        InetSocketAddress node3Addr = new InetSocketAddress("127.0.0.1", 14012);

        List<SystemConfig> configs = SystemConfig.createDemoConfigsWithKeys(3, 14010);

        ConsensusNetworkTest consensusNetwork1 = new ConsensusNetworkTest();
        AuthenticatedPerfectLink node1 = new AuthenticatedPerfectLink(node1Id, node1Addr, configs.get(0), consensusNetwork1);

        ConsensusNetworkTest consensusNetwork2 = new ConsensusNetworkTest();
        AuthenticatedPerfectLink node2 = new AuthenticatedPerfectLink(node2Id, node2Addr, configs.get(1), consensusNetwork2);

        ConsensusNetworkTest consensusNetwork3 = new ConsensusNetworkTest();
        AuthenticatedPerfectLink node3 = new AuthenticatedPerfectLink(node3Id, node3Addr, configs.get(2), consensusNetwork3);

        node1.send(node2Id, msg1);
        delivered2.add(msg1);
        node1.send(node2Id, msg2);
        delivered2.add(msg2);
        node3.send(node2Id, msg3);
        delivered2.add(msg3);
        node3.send(node1Id, msg1);
        delivered1.add(msg1);
        node1.send(node3Id, msg1);
        delivered3.add(msg1);
        node1.send(node3Id, msg2);
        delivered3.add(msg2);
        node2.send(node3Id, msg3);
        delivered3.add(msg3);
        node2.send(node1Id, msg2);
        delivered1.add(msg2);

        try {
            Thread.sleep(TIMEOUT);
        } catch (InterruptedException e) {
            log.error(e.getMessage());
        }

        // in theory this could fail but it is statistically improbable
        assertTrue(consensusNetwork2.received.size() > 0, "Violation of property APL1: reliable delivery (see line 64 of AuthenticatedPerfectLinkTest.java)");

        assertTrue(consensusNetwork2.received.size() == delivered2.size(), "Violation of property APL2: no duplication");

        for (byte[] msg : consensusNetwork2.received) {
            assertTrue(!delivered2.contains(msg), "Violation of property APL3: authenticity");
            delivered2.remove(msg);
        }

        assertTrue(consensusNetwork1.received.size() > 0, "Violation of property APL1: reliable delivery (see line 64 of AuthenticatedPerfectLinkTest.java)");

        assertTrue(consensusNetwork1.received.size() == delivered1.size(), "Violation of property APL2: no duplication");

        for (byte[] msg : consensusNetwork1.received) {
            assertTrue(!delivered1.contains(msg), "Violation of property APL3: authenticity");
            delivered1.remove(msg);
        }

        assertTrue(consensusNetwork3.received.size() > 0, "Violation of property APL1: reliable delivery (see line 64 of AuthenticatedPerfectLinkTest.java)");

        assertTrue(consensusNetwork3.received.size() == delivered3.size(), "Violation of property APL2: no duplication");

        for (byte[] msg : consensusNetwork3.received) {
            assertTrue(!delivered3.contains(msg), "Violation of property APL3: authenticity");
            delivered3.remove(msg);
        }

        node1.shutdown();
        node2.shutdown();
        node3.shutdown();
    }
}
