package depchain.server;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import depchain.config.SystemConfig;
import depchain.config.NodeInfo;
import depchain.crypto.JavaCryptoProvider;
import depchain.network.udp.UdpEndpoint;

public class NodeMain {

    public void main(String args[]) {
        if (args.length != 5) {
            System.out.println("Usage: mvn -Dexec.mainClass=\"depchain.server.NodeMain\" -Dexec.args=\"<id> <host> <port> <static> <test>\"");
            return;
        }

        SystemConfig config;
        try {
            config = parseStaticMembership(args);
        } catch (Exception e) {
            e.printStackTrace();
            return;
        }

        int test = Integer.parseInt(args[4]);
        NodeServer server = new NodeServer(config, new JavaCryptoProvider(), test);
        UdpEndpoint udpEndpoint = new UdpEndpoint(new InetSocketAddress(args[1], Integer.parseInt(args[2])));
        Map<String, InetSocketAddress> pendingClients = new ConcurrentHashMap<>();

        try {
            server.start();
            udpEndpoint.start((data, source) -> {
                String s = new String(data);

                String[] parts = s.split(" ");
                if (parts[0].equals("append")) {
                    if (test == 1) return; // simulates a byzantine node that simply ignores client requests
                    String value = parts[1];
                    pendingClients.put(value, source);
                    server.getHotStuffNode().propose(value).thenAccept(v -> {
                        try {
                            udpEndpoint.send(("success").getBytes(), source);
                            pendingClients.remove(value);
                        } catch (IOException e) {
                            e.printStackTrace();
                        }
                    })
                    .exceptionally(ex -> {
                        try {
                            udpEndpoint.send("fail".getBytes(), source);
                            pendingClients.remove(value);
                        } catch (IOException e) {
                            e.printStackTrace();
                        }
                        return null;
                    });
                } else {
                    try {
                        udpEndpoint.send("couldn't understand the message".getBytes(), source);
                    } catch (IOException e) {
                        e.printStackTrace();
                    }   
                }
            });
            while (true) {
                try {
                    Thread.sleep(Long.MAX_VALUE);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private SystemConfig parseStaticMembership(String args[]) throws Exception {
        List<NodeInfo> members = new ArrayList<>();
        BufferedReader br = new BufferedReader(new FileReader(args[3]));
        int n = Integer.parseInt(br.readLine());
        int f = Integer.parseInt(br.readLine());
        for (int i = 0; i < n; i++) {
            int id = Integer.parseInt(br.readLine());
            String host = br.readLine();
            int port = Integer.parseInt(br.readLine());
            PublicKey pubKey = JavaCryptoProvider.readPublicKey("static/" + id + ".pubkey");
            members.add(new NodeInfo(id, new InetSocketAddress(host, port), pubKey));
        }
        br.close();
        return new SystemConfig(n, f, members, Integer.parseInt(args[0]), JavaCryptoProvider.readPrivateKey("static/" + args[0] + ".privkey"));
    }
}
