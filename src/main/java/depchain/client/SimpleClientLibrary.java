package depchain.client;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import depchain.network.udp.UdpEndpoint;

public class SimpleClientLibrary implements ClientLibrary {

    private final int NUM_TRIES = 4;
    private final UdpEndpoint udpEndpoint;
    private ArrayList<InetSocketAddress> addresses = new ArrayList<>();
    private CountDownLatch done;
    private boolean success = false;

    SimpleClientLibrary(String host, int port, ArrayList<String> hosts, ArrayList<Integer> ports) {
        this.udpEndpoint = new UdpEndpoint(new InetSocketAddress(host, port));
        // Start listening immediately (same socket used for send/receive).
        try {
            this.udpEndpoint.start((data, sourceAddress) -> {
                String s = new String(data);
                if (s.equals("success")) {
                    success = true;
                    while (done.getCount() > 0) {
                        done.countDown();
                    }
                }
                done.countDown();
            });
        } catch (Exception e) {
            e.printStackTrace();
        }
        for (int i = 0; i < hosts.size(); i++) {
            addresses.add(new InetSocketAddress(hosts.get(i), ports.get(i)));
        }
    }

    @Override
    public void append(String value) {
        try {
            for (int i = 0; i < NUM_TRIES; i++) {
                done = new CountDownLatch(addresses.size());
                for (InetSocketAddress address : addresses) {
                    udpEndpoint.send(("append " + value).getBytes(), address);
                }
                if (done.await(10L, TimeUnit.SECONDS) && success) {
                    System.out.println("Appended " + value + " successfully");
                    break;
                }
            }
            if (!success) System.out.println("Couldn't append " + value);
            success = false;
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public UdpEndpoint getUdpEndpoint() {
        return udpEndpoint;
    }
}

