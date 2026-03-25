package depchain;

import depchain.client.DepChainClientLibrary;
import depchain.config.ClusterConfigLoader;
import depchain.config.SystemConfig;
import depchain.crypto.JavaCryptoProvider;
import depchain.server.ClientRequestHandler;
import depchain.server.NodeServer;
import depchain.util.Log;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Scanner;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;

/**
 * Entry point for DepChain: starts either a consensus server or a client,
 * selected by first argument, with the node id from cluster-config.json as second argument.
 *
 * <p>Usage:
 * <pre>
 *   java -jar depchain.jar server &lt;serverId&gt; [debug]
 *   java -jar depchain.jar client &lt;clientId&gt; [debug]
 * </pre>
 *
 * <p>Config is always loaded from {@code config/cluster-config.json}.
 * <p>If {@code debug} is passed as an extra argument, verbose debug output is enabled for all phases.
 *
 * <p>Server startup follows common practices: load config, register a shutdown hook
 * for graceful stop, start the node, then block the main thread so the process stays alive.
 */
public class Main {

    private static final String DEFAULT_CONFIG = "config/cluster-config.json";
    private static final String DEBUG_FLAG = "debug";
    private static final Log LOG = Log.forClass(Main.class);

    private enum Mode {
        SERVER, CLIENT
    }

    /**
     * Strongly typed view of parsed command-line arguments.
     */
    private record ParsedArgs(Mode mode, int id, boolean debug) {
    }

    public static void main(String[] args) {
        final ParsedArgs parsed;
        try {
            parsed = parseArgs(args);
        } catch (IllegalArgumentException e) {
            LOG.error(e.getMessage());
            printUsage();
            System.exit(1);
            return;
        }

        if (parsed.debug()) {
            Log.setDebugEnabled(true);
            LOG.debug("Debug output enabled");
        }

        switch (parsed.mode()) {
            case SERVER -> runServer(parsed.id(), parsed.debug());
            case CLIENT -> runClient(parsed.id(), parsed.debug());
        }
    }

    private static void printUsage() {
        System.err.println("Usage: depchain server <serverId> [debug]");
        System.err.println("       depchain client <clientId> [debug]");
        System.err.println("Config: " + DEFAULT_CONFIG);
        System.err.println("Pass 'debug' to enable verbose output in each phase.");
    }

    /**
     * Parses and validates CLI arguments into a structured representation.
     *
     * Expected forms:
     * - {@code depchain server <serverId> [debug]}
     * - {@code depchain client <clientId> [debug]}
     *
     * @throws IllegalArgumentException if the arguments are missing or invalid
     */
    private static ParsedArgs parseArgs(String[] args) {
        if (args == null || args.length < 2) {
            throw new IllegalArgumentException("Missing required arguments.");
        }

        String rawMode = nonNullTrim(args[0]);
        String idStr = nonNullTrim(args[1]);

        Mode mode = switch (rawMode.toLowerCase()) {
            case "server" -> Mode.SERVER;
            case "client" -> Mode.CLIENT;
            default -> throw new IllegalArgumentException(
                    "Unknown mode: " + rawMode + ". Use 'server' or 'client'.");
        };

        final int id;
        try {
            id = Integer.parseInt(idStr);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid id: " + idStr, e);
        }

        boolean debug = false;
        for (int i = 2; i < args.length; i++) {
            String flag = nonNullTrim(args[i]).toLowerCase();
            if (DEBUG_FLAG.equals(flag)) {
                debug = true;
                break;
            }
        }

        return new ParsedArgs(mode, id, debug);
    }

    /**
     * Safely trims a possibly-null string, returning an empty string for null.
     */
    private static String nonNullTrim(String value) {
        return value == null ? "" : value.trim();
    }

    private static void runServer(int serverId, boolean debug) {
        Path path = Path.of(DEFAULT_CONFIG);
        if (!path.toFile().exists()) {
            LOG.error("Config file not found: {}", path.toAbsolutePath());
            System.exit(1);
            return;
        }

        final SystemConfig config;
        try {
            config = new ClusterConfigLoader(path).loadForServer(serverId);
        } catch (IOException e) {
            LOG.error("Failed to load config", e);
            System.exit(1);
            return;
        }

        JavaCryptoProvider crypto = new JavaCryptoProvider();
        NodeServer server = new NodeServer(config, crypto);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            LOG.info("Shutdown requested, stopping server {} ...", serverId);
            server.shutdown();
            LOG.info("Server {} stopped.", serverId);
        }, "shutdown-hook"));

        try {
            server.start();
        } catch (IOException e) {
            LOG.error("Failed to start server", e);
            System.exit(1);
            return;
        }

        int port = config.getLocalNode().getAddress().getPort();
        LOG.info("Server {} started (port {}). Press Ctrl+C to stop.", serverId, port);
        if (debug) {
            LOG.debug("Server {} config: n={}, f={}, members={}", serverId, config.getN(), config.getF(), config.getMembers().size());
        }

        // Block main thread so the JVM stays alive; shutdown hook handles exit.
        try {
            new CountDownLatch(1).await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.warn("Main thread interrupted");
        }
    }

    private static void runClient(int clientId, boolean debug) {
        Path path = Path.of(DEFAULT_CONFIG);
        if (!path.toFile().exists()) {
            LOG.error("Config file not found: {}", path.toAbsolutePath());
            System.exit(1);
            return;
        }

        final SystemConfig config;
        try {
            config = new ClusterConfigLoader(path).loadForClient(clientId);
        } catch (IOException e) {
            LOG.error("Failed to load client config", e);
            System.exit(1);
            return;
        } catch (IllegalArgumentException e) {
            LOG.error(e.getMessage());
            System.exit(1);
            return;
        }

        // For now we use node 0 as the initial leader to send client requests to.
        // NOTE: CHANGE THIS LATER
        Optional<depchain.config.NodeInfo> leaderOpt = config.getById(0);
        if (leaderOpt.isEmpty()) {
            LOG.error("Leader node with id 0 not found in configuration");
            System.exit(1);
            return;
        }

        InetSocketAddress leaderAddr = leaderOpt.get().getAddress();
        String host = leaderAddr.getHostString();
        int clientPort = leaderAddr.getPort() + ClientRequestHandler.CLIENT_PORT_OFFSET;

        LOG.info("Starting client {} (debug={})", clientId, debug);
        LOG.info("Using leader {} on client port {}", host + ":" + leaderAddr.getPort(), clientPort);

        try (DepChainClientLibrary client = new DepChainClientLibrary(host, clientPort);
             Scanner scanner = new Scanner(System.in)) {

            client.start();
            LOG.info("Client started. Type messages to append, or 'quit' to exit.");

            while (true) {
                System.out.print("> ");
                if (!scanner.hasNextLine()) {
                    LOG.info("Input stream closed, shutting down client.");
                    break;
                }

                String line = scanner.nextLine();
                if (line == null) {
                    continue;
                }
                line = line.trim();

                if (line.isEmpty()) {
                    continue;
                }
                if ("quit".equalsIgnoreCase(line) || "exit".equalsIgnoreCase(line)) {
                    LOG.info("Received '{}' command, exiting client.", line);
                    break;
                }

                try {
                    client.append(line).get();
                    LOG.info("Append decided for value: '{}'", line);
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    String causeName = cause.getClass().getSimpleName();
                    if (causeName.contains("Timeout")) {
                        LOG.warn("Timeout waiting for decision for value: '{}'", line);
                    } else {
                        LOG.error("Error while waiting for decision for value '{}': {}", line, cause.getMessage());
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    LOG.warn("Client interrupted while waiting for decision");
                    break;
                } catch (Exception e) {
                    LOG.error("Unexpected error while sending value '{}': {}", line, e.getMessage());
                }
            }
        } catch (IOException e) {
            LOG.error("Failed to start client networking", e);
            System.exit(1);
        }

        LOG.info("Client {} stopped.", clientId);
    }
}
