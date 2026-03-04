package depchain.network.udp;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;

/**
 * UDP server wrapper around {@link DatagramSocket}.
 *
 * Higher-level link abstractions (fair-loss, stubborn, authenticated)
 * should build on top of this class.
 */
public class UdpServer {

    public interface Listener {
        void onDatagram(byte[] data, InetSocketAddress source);
    }

    private final int port;
    private DatagramSocket socket;
    private Thread listenerThread;
    private volatile boolean running;

    public UdpServer(int port) {
        this.port = port;
    }

    public void start(Listener listener) throws SocketException {
        if (running) {
            return;
        }
        this.socket = new DatagramSocket(port);
        this.running = true;
        this.listenerThread = new Thread(() -> listenLoop(listener), "UdpServer-" + port);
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
                    // In a real system we might log this; for now just stop the loop on fatal errors.
                    running = false;
                }
            }
        }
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

