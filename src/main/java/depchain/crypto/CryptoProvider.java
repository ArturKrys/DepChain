package depchain.crypto;

import java.security.PrivateKey;
import java.security.PublicKey;

/**
 * Structural placeholder for cryptographic operations (Step 5).
 *
 * Must be backed by Java Crypto APIs, and optionally a threshold signature
 * implementation, but no concrete logic is provided here.
 */
public interface CryptoProvider {

    byte[] sign(byte[] data, PrivateKey privateKey);

    boolean verify(byte[] data, byte[] signature, PublicKey publicKey);

    // TODO: extend with threshold signature primitives if/when needed.
}

