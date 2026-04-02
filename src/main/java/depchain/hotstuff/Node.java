package depchain.hotstuff;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

import depchain.crypto.Crypto;

public class Node {
    public byte[] parentHash = null;
    public ClientRequest clientRequest;

    public Node(ClientRequest clientRequest) {
        this.clientRequest = clientRequest;
    }

    public Node(byte[] parentHash, ClientRequest clientRequest) {
        this.parentHash = parentHash;
        this.clientRequest = clientRequest;
    }

    public byte[] hash() throws Exception {
        return Crypto.hash(serialize());
    }

    public byte[] serialize() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            if (parentHash == null) {
                out.writeByte(0);
            } else {
                out.writeByte(1);
                out.writeInt(parentHash.length);
                out.write(parentHash);
            }
            byte[] serializedClientRequest = clientRequest.serialize();
            out.writeInt(serializedClientRequest.length);
            out.write(serializedClientRequest);
        }
        return baos.toByteArray();
    }

    public static Node deserialize(byte[] payload) throws Exception {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            boolean hasParent = in.readByte() == (byte) 1 ? true : false;
            if (hasParent) {
                byte[] parent = in.readNBytes(in.readInt());
                ClientRequest clientRequest = ClientRequest.deserialize(in.readNBytes(in.readInt()));
                return new Node(parent, clientRequest);
            } else {
                ClientRequest clientRequest = ClientRequest.deserialize(in.readNBytes(in.readInt()));
                return new Node(clientRequest);
            }
        }
    }
}
