import java.io.File;
import java.io.FileOutputStream;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Base64;

public class KeyGeneratorUtil {
    public static void main(String[] args) throws Exception {
        // "EC" (Elliptic Curve) keys are used for Threshold Signatures
        String algorithm = "EC";
        KeyPairGenerator keyGen = KeyPairGenerator.getInstance(algorithm);
        keyGen.initialize(256);

        int numberOfServers = 4; // default

        if (args != null && args.length > 0) {
            try {
                numberOfServers = Integer.parseInt(args[0]);
            } catch (NumberFormatException e) {
                System.err.println("Invalid number of servers: " + args[0]);
                System.err.println("Usage: java KeyGeneratorUtil [numberOfServers]");
                return;
            }
        }

        for (int i = 0; i < numberOfServers; i++) {
            KeyPair pair = keyGen.generateKeyPair();
            savePemKey("keys/server/server_" + i + ".priv", "PRIVATE KEY", pair.getPrivate().getEncoded());
            savePemKey("keys/server/server_" + i + ".pub", "PUBLIC KEY", pair.getPublic().getEncoded());
        }
        System.out.println("EC Keys generated successfully in PEM format!");
    }

    private static void savePemKey(String path, String type, byte[] keyBytes) throws Exception {
        String encoded = Base64.getEncoder().encodeToString(keyBytes);

        File file = new File(path);
        File parent = file.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }

        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(("-----BEGIN " + type + "-----\n").getBytes());
            // Split base64 into chunks of 64 characters (industry standard PEM format)
            out.write(encoded.replaceAll("(.{64})", "$1\n").getBytes());
            out.write(("\n-----END " + type + "-----\n").getBytes());
        }
    }
}