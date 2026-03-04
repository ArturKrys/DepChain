package depchain.network.udp;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;

/**
 * A single UDP endpoint bound to a fixed local address/port.
 *
 * This matches the L02 model better than having a separate client socket that
 * uses ephemeral ports, because receivers can identify senders by their known
 * listening port (static membership).
 *
 * This endpoint supports both send and receive over the same socket.
 */
public class UdpEndpoint {

    public interface Listener {
        void onDatagram(byte[] data, InetSocketAddress source);
    }

    private final InetSocketAddress bindAddress;

    private DatagramSocket socket;
    private Thread listenerThread;
    private volatile boolean running;

    public UdpEndpoint(InetSocketAddress bindAddress) {
        this.bindAddress = bindAddress;
    }

    public void start(Listener listener) throws SocketException {
        if (running) {
            return;
        }
        this.socket = new DatagramSocket(bindAddress);
        this.running = true;
        this.listenerThread = new Thread(() -> listenLoop(listener),
                "UdpEndpoint-" + bindAddress.getPort());
        this.listenerThread.setDaemon(true);
        this.listenerThread.start();
    }

    private void listenLoop(Listener listener) {
        byte[] buffer = new byte[64 * 1024];
        while (running) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(packet);
                byte[] payload = new byte[packet.getLength()];
                System.arraycopy(packet.getData(), packet.getOffset(), payload, 0, packet.getLength());
                InetSocketAddress source =
                        new InetSocketAddress(packet.getAddress(), packet.getPort());
                listener.onDatagram(payload, source);
            } catch (IOException e) {
                if (running) {
                    running = false;
                }
            }
        }
    }

    public void send(byte[] payload, InetSocketAddress destination) throws IOException {
        DatagramPacket packet =
                new DatagramPacket(payload, payload.length, destination.getAddress(), destination.getPort());
        socket.send(packet);
    }

    public void stop() {
        running = false;
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
        if (listenerThread != null) {
            try {
                listenerThread.join(1000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }
}

