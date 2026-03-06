package depchain.consensus.hotstuff;

import java.io.*;
import java.util.Objects;

/**
 * HotStuff block: value to be decided in a view, with optional parent reference.
 */
public class Block {

    private final int viewNumber;
    private final String value;
    private final long parentHash;

    public Block(int viewNumber, String value, long parentHash) {
        this.viewNumber = viewNumber;
        this.value = Objects.requireNonNull(value);
        this.parentHash = parentHash;
    }

    public int getViewNumber() {
        return viewNumber;
    }

    public String getValue() {
        return value;
    }

    public long getParentHash() {
        return parentHash;
    }

    /** Unique id for this block (used as blockHash in votes and QCs). */
    public long getBlockHash() {
        return (long) viewNumber << 32 | (value.hashCode() & 0xFFFF_FFFFL);
    }

    public byte[] toBytes() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(viewNumber);
            out.writeUTF(value);
            out.writeLong(parentHash);
        }
        return baos.toByteArray();
    }

    public static Block fromBytes(byte[] data) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            int view = in.readInt();
            String value = in.readUTF();
            long parent = in.readLong();
            return new Block(view, value, parent);
        }
    }
}
