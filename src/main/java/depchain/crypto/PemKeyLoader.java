package depchain.crypto;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * Loads RSA keys from PEM files (PKCS#8 private, SubjectPublicKeyInfo public).
 * Uses only the Java standard library.
 */
public final class PemKeyLoader {

    private static final String RSA = "RSA";
    private static final Pattern PEM_STRIP = Pattern.compile("-----BEGIN.*?-----|-----END.*?-----|\\s");

    public static PublicKey loadPublicKey(Path path) throws IOException {
        String pem = Files.readString(path);
        byte[] der = decodePem(pem);
        try {
            return KeyFactory.getInstance(RSA).generatePublic(new X509EncodedKeySpec(der));
        } catch (Exception e) {
            throw new IOException("Failed to parse public key from " + path, e);
        }
    }

    public static PrivateKey loadPrivateKey(Path path) throws IOException {
        String pem = Files.readString(path);
        byte[] der = decodePem(pem);
        try {
            return KeyFactory.getInstance(RSA).generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception e) {
            throw new IOException("Failed to parse private key from " + path, e);
        }
    }

    public static PublicKey loadPublicKey(String path) throws IOException {
        return loadPublicKey(Path.of(path));
    }

    public static PrivateKey loadPrivateKey(String path) throws IOException {
        return loadPrivateKey(Path.of(path));
    }

    private static byte[] decodePem(String pem) {
        String base64 = PEM_STRIP.matcher(pem).replaceAll("");
        return Base64.getMimeDecoder().decode(base64);
    }
}
