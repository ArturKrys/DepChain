package depchain.hotstuff;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

public class ClientRequest {
    public int clientId;
    public int reqId;
    public String value;
    public byte[] digitalSignature;

    public ClientRequest(int clientId, int reqId, String value, byte[] digitalSignature) {
        this.clientId = clientId;
        this.reqId = reqId;
        this.value = value;
        this.digitalSignature = digitalSignature;
    }

    public byte[] serialize() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(clientId);
            out.writeInt(reqId);
            out.writeInt(value.length());
            out.writeBytes(value);
            out.writeInt(digitalSignature.length);
            out.write(digitalSignature);
        }
        return baos.toByteArray();
    }

    public static ClientRequest deserialize(byte[] payload) throws Exception {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            int clientId = in.readInt();
            int reqId = in.readInt();
            String value = new String(in.readNBytes(in.readInt()));
            byte[] digitalSignature = in.readNBytes(in.readInt());
            return new ClientRequest(clientId, reqId, value, digitalSignature);
        }
    }
}
