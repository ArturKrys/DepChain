package depchain.config;

import java.net.InetSocketAddress;

import java.security.PublicKey;

public class NodeInfo {
    private final int id;
    private final InetSocketAddress address;
    private final PublicKey pubKey;

    public NodeInfo(int id, InetSocketAddress address, PublicKey pubKey) {
        this.id = id;
        this.address = address;
        this.pubKey = pubKey;
    }

    public int getId() {
        return id;
    }

    public InetSocketAddress getAddress() {
        return address;
    }

    public PublicKey getPublicKey() {
        return pubKey;
    }

    public String addressToString() {
        return address.getHostName() + ":" + address.getPort();
    }
}
