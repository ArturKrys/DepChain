package depchain;

import depchain.config.NetworkConfigLoader;
import depchain.config.SystemConfig;
import depchain.crypto.JavaCryptoProvider;
import depchain.server.NodeServer;

import java.io.PrintStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;

public class Main {

    private static final DateTimeFormatter LOG_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static volatile boolean debugEnabled = false;

    public static void main(String[] args) {
        if (args == null || args.length == 0) {
            printUsageAndExit();
        }

        String mode = args[0].toLowerCase(Locale.ROOT);
        switch (mode) {
            case "server" -> {
                ServerArgs serverArgs = parseServerArgs(args);
                debugEnabled = serverArgs.debug();
                runServer(serverArgs);
            }
            case "client" -> {
                logError("Client mode is not wired in Main yet. Please run depchain.client.ClientApp directly.");
                System.exit(1);
            }
            default -> {
                logError("Unknown mode: " + mode);
                printUsageAndExit();
            }
        }
    }

    private static void runServer(ServerArgs serverArgs) {
        int localId = serverArgs.localId();
        boolean debug = serverArgs.debug();

        logInfo("Starting DepChain server with id=" + localId + (debug ? " (debug)" : ""));

        try {
            SystemConfig config = NetworkConfigLoader.loadFromResource("network.json", localId);
            JavaCryptoProvider crypto = new JavaCryptoProvider();
            NodeServer server = new NodeServer(config, crypto);

            Runtime.getRuntime().addShutdownHook(new Thread(server::shutdown));

            server.start();
            logInfo("Server " + localId + " started. Press Ctrl+C to exit.");

            logDebug("Effective config: N=" + config.getN()
                    + ", f=" + config.getF()
                    + ", localNode=" + config.getLocalNode().getId()
                    + ", address=" + config.getLocalNode().getAddress());

            // Keep main thread alive while server and network threads run.
            new CountDownLatch(1).await();
        } catch (Exception e) {
            logError("Failed to start server " + localId + ": " + e.getMessage());
            if (debug) {
                e.printStackTrace(System.err);
            }
            System.exit(1);
        }
    }

    private static ServerArgs parseServerArgs(String[] args) {
        if (args.length < 2) {
            logError("Missing server id argument.");
            printUsageAndExit();
        }

        int localId;
        try {
            localId = Integer.parseInt(args[1]);
        } catch (NumberFormatException e) {
            logError("Invalid server id: " + args[1]);
            printUsageAndExit();
            return null; // unreachable
        }

        boolean debug = false;
        for (int i = 2; i < args.length; i++) {
            String flag = args[i].toLowerCase(Locale.ROOT);
            if ("--debug".equals(flag) || "debug".equals(flag)) {
                debug = true;
            } else {
                logError("Unrecognized flag: " + args[i]);
                printUsageAndExit();
            }
        }

        return new ServerArgs(localId, debug);
    }

    private static void printUsageAndExit() {
        logError("Usage:");
        logError("  server <id> [--debug]    Start a DepChain server with given id (0..N-1, from network.json)");
        logError("  client ...               (client wiring TODO; run depchain.client.ClientApp directly)");
        System.exit(1);
    }

    private static void logInfo(String message) {
        log(Level.INFO, message, false);
    }

    private static void logError(String message) {
        log(Level.ERROR, message, true);
    }

    private static void logDebug(String message) {
        if (!debugEnabled) {
            return;
        }
        log(Level.DEBUG, message, false);
    }

    private static void log(Level level, String message, boolean toError) {
        LocalDateTime now = LocalDateTime.now();
        String timestamp = LOG_TIMESTAMP.format(now);
        PrintStream stream = toError ? System.err : System.out;
        stream.println(timestamp + " [" + level.label + "] " + message);
    }

    private enum Level {
        INFO("INFO "),
        DEBUG("DEBUG"),
        ERROR("ERROR");

        private final String label;

        Level(String label) {
            this.label = label;
        }
    }

    private record ServerArgs(int localId, boolean debug) {}
}
