package depchain.network.udp;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;

/**
 * UDP client wrapper around {@link DatagramSocket}.
 */
public class UdpClient implements AutoCloseable {

    private final DatagramSocket socket;

    public UdpClient() throws SocketException {
        this.socket = new DatagramSocket(); // OS chooses an ephemeral port.
    }

    public void send(byte[] payload, InetSocketAddress destination) throws IOException {
        DatagramPacket packet =
                new DatagramPacket(payload, payload.length, destination.getAddress(), destination.getPort());
        socket.send(packet);
    }

    @Override
    public void close() {
        if (!socket.isClosed()) {
            socket.close();
        }
    }
}

