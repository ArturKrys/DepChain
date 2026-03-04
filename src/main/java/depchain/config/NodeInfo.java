package depchain.config;

import java.net.InetSocketAddress;
import java.security.PublicKey;

/**
 * Static description of a blockchain member.
 *
 * This follows the structure suggested in the project notes:
 * id, host/port, and public key.
 */
public class NodeInfo {

    private final int id;
    private final InetSocketAddress address;
    private final PublicKey publicKey;

    public NodeInfo(int id, InetSocketAddress address, PublicKey publicKey) {
        this.id = id;
        this.address = address;
        this.publicKey = publicKey;
    }

    public int getId() {
        return id;
    }

    public InetSocketAddress getAddress() {
        return address;
    }

    public PublicKey getPublicKey() {
        return publicKey;
    }
}

