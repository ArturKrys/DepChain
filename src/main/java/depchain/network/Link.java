package depchain.network;

import java.io.IOException;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;

import depchain.util.Log;

public class Link {
    private static final int BUFFER_SIZE = 64 * 1024;

    private final Log log = new Log(Link.class, false);

    private final int nodeId;
    private InetSocketAddress nodeAddress;
    private DatagramSocket socket;
    private volatile boolean running = false;
    private Thread thread;

    public Link(int nodeId, InetSocketAddress nodeAddress) {
        this.nodeId = nodeId;
        this.nodeAddress = nodeAddress;
    }

    public void start(Listener listener) throws SocketException {
        log.debug(this.nodeId, "Starting a new UDP link with address " + this.nodeAddress.getHostName() + ":" + this.nodeAddress.getPort());
        this.socket = new DatagramSocket(this.nodeAddress);
        this.running = true;
        this.thread = new Thread(() -> listen(listener));
        this.thread.setDaemon(true);
        this.thread.start();
    }

    public void listen(Listener listener) {
        byte[] buffer = new byte[BUFFER_SIZE];
        while (this.running) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                this.socket.receive(packet);
                log.debug(this.nodeId, "Received a message from " + packet.getAddress().getHostName() + ":" + packet.getPort());
                if (listener != null) {
                    listener.deliver(packet);
                }
            } catch (IOException e) {
                log.error(this.nodeId, "Something went wrong while the UDP link was listening: " + e.getMessage());
                this.running = false;
            }
        }
        this.socket.close();
    }

    public void shutdown() {
        log.debug(this.nodeId, "Shutting down the UDP link with address " + this.nodeAddress.getHostName() + ":" + this.nodeAddress.getPort());
        this.running = false;
    }

    public void send(byte[] msg, InetSocketAddress destAddress) throws IOException {
        DatagramPacket packet = new DatagramPacket(msg, msg.length, destAddress.getAddress(), destAddress.getPort());
        log.debug(this.nodeId, "Sending a message to " + destAddress.getHostName() + ":" + destAddress.getPort());
        this.socket.send(packet);
    }
}
