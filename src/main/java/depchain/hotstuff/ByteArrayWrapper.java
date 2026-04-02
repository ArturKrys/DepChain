package depchain.hotstuff;

import java.util.Arrays;

class ByteArrayWrapper {
    byte[] data;

    public ByteArrayWrapper(byte[] data) {
        this.data = data;
    }

    public boolean equals(Object o) {
        return Arrays.equals(data, ((ByteArrayWrapper)o).data);
    }

    public int hashCode() {
        return Arrays.hashCode(data);
    }
}