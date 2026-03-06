package depchain.crypto;

import java.security.PrivateKey;
import java.security.PublicKey;

/**
 * Cryptographic operations for APL and consensus (Step 5).
 *
 * Used to sign/verify proposals (block by leader), votes (by each replica), and to
 * verify QCs (2f+1 valid vote signatures). Threshold signatures for compact QCs are optional.
 */
public interface CryptoProvider {

    byte[] sign(byte[] data, PrivateKey privateKey);

    boolean verify(byte[] data, byte[] signature, PublicKey publicKey);
}

