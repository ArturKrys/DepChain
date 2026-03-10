package depchain.crypto;

import java.security.*;
import java.util.Base64;

/**
 * Minimal CryptoProvider using Java's RSA (SHA-256 with RSA).
 * Suitable for integration tests; may be replaced with threshold sigs for production.
 */
public class JavaCryptoProvider implements CryptoProvider {

    private static final String ALG = "SHA256withRSA";
    private static final int KEY_SIZE = 2048;

    @Override
    public byte[] sign(byte[] data, PrivateKey privateKey) {
        try {
            Signature sig = Signature.getInstance(ALG);
            sig.initSign(privateKey);
            sig.update(data);
            return sig.sign();
        } catch (GeneralSecurityException e) {
            throw new RuntimeException("Sign failed", e);
        }
    }

    @Override
    public boolean verify(byte[] data, byte[] signature, PublicKey publicKey) {
        try {
            Signature sig = Signature.getInstance(ALG);
            sig.initVerify(publicKey);
            sig.update(data);
            return sig.verify(signature);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    /** Generate a new key pair for testing/demo. */
    public static KeyPair generateKeyPair() {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(KEY_SIZE);
            return gen.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("RSA not available", e);
        }
    }
}
