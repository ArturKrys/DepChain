package depchain.network;

import java.net.DatagramPacket;

public interface Listener {
    public void deliver(DatagramPacket packet);
}
