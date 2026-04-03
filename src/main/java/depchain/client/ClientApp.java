package depchain.client;

import depchain.blockchain.AbiEncoder;
import depchain.config.ClusterConfigLoader;
import depchain.config.NodeInfo;
import depchain.config.SystemConfig;
import depchain.crypto.PemKeyLoader;
import depchain.server.ClientRequestHandler;
import depchain.tx.TransactionReceipt;
import org.apache.tuweni.bytes.Bytes;

import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Scanner;

/**
 * Command-line client for DepChain Stage 2.
 *
 * <h2>Usage</h2>
 * <pre>
 *   # Query DepCoin balance
 *   java ClientApp &lt;host&gt; &lt;port&gt; balance &lt;address&gt;
 *
 *   # Transfer DepCoin
 *   java ClientApp &lt;host&gt; &lt;port&gt; transfer &lt;fromAddr&gt; &lt;toAddr&gt; &lt;amount&gt; &lt;nonce&gt; &lt;gasPrice&gt; &lt;gasLimit&gt; &lt;privateKeyPath&gt;
 *
 *   # Transfer IST Coin
 *   java ClientApp &lt;host&gt; &lt;port&gt; ist-transfer &lt;istCoinAddr&gt; &lt;fromAddr&gt; &lt;toAddr&gt; &lt;amount&gt; &lt;nonce&gt; &lt;gasPrice&gt; &lt;gasLimit&gt; &lt;privateKeyPath&gt;
 *
 *   # Approve IST Coin allowance
 *   java ClientApp &lt;host&gt; &lt;port&gt; ist-approve &lt;istCoinAddr&gt; &lt;fromAddr&gt; &lt;spenderAddr&gt; &lt;amount&gt; &lt;nonce&gt; &lt;gasPrice&gt; &lt;gasLimit&gt; &lt;privateKeyPath&gt;
 *
 *   # Stage 1 append (backward compat)
 *   java ClientApp &lt;host&gt; &lt;port&gt; append &lt;value&gt;
 * </pre>
 *
 * <p>Client port = member port + 10000. Example: node on 9000 → client port 19000.
 */
public class ClientApp {

    public static void main(String[] args) {
        if (args.length < 2) {
            printUsage();
            System.exit(1);
        }

        String host       = args[0];
        int    clientPort = Integer.parseInt(args[1]);

        if (args.length == 2) {
            runInteractive(host, clientPort);
            return;
        }

        String command = args[2].toLowerCase(Locale.ROOT);

        try (DepChainClientLibrary client = createClient(host, clientPort)) {
            client.start();

            switch (command) {
                case "balance"      -> doQueryBalance(client, args);
                case "transfer"     -> doTransferDepCoin(client, args);
                case "ist-transfer" -> doTransferIst(client, args);
                case "ist-approve"  -> doApproveIst(client, args);
                case "append"       -> doAppend(client, args);
                default -> {
                    System.err.println("Unknown command: " + command);
                    printUsage();
                    System.exit(1);
                }
            }
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    public static void runInteractive(String host, int clientPort) {
        try (DepChainClientLibrary client = createClient(host, clientPort);
             Scanner scanner = new Scanner(System.in)) {
            client.start();
            System.out.println("DepChain interactive client");
            System.out.println("Commands: balance, transfer, ist-transfer, ist-approve, append, help, quit");

            while (true) {
                System.out.print("> ");
                if (!scanner.hasNextLine()) {
                    System.out.println("Input closed, exiting.");
                    return;
                }

                String command = scanner.nextLine().trim();
                if (command.isEmpty()) {
                    continue;
                }

                String normalized = command.toLowerCase(Locale.ROOT);
                if (isExitCommand(normalized)) {
                    return;
                }
                if ("help".equals(normalized)) {
                    printInteractiveHelp(System.out);
                    continue;
                }

                try {
                    runInteractiveCommand(client, scanner, normalized);
                } catch (IllegalArgumentException e) {
                    System.err.println(e.getMessage());
                } catch (Exception e) {
                    System.err.println("Error: " + e.getMessage());
                }
            }
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    // -------------------------------------------------------------------------
    // Commands
    // -------------------------------------------------------------------------

    private static void doQueryBalance(DepChainClientLibrary client, String[] args)
            throws Exception {
        if (args.length < 4) { System.err.println("Usage: balance <address>"); System.exit(1); }
        String address = args[3];
        DepChainClientLibrary.BalanceResult result = client.queryBalance(address).get();
        System.out.println("Address:    " + result.getAddress());
        System.out.println("DepCoin:    " + result.getDepCoinBalance());
        System.out.println("BlockHeight:" + result.getBlockHeight());
        System.out.println("BlockHash:  " + result.getBlockHash());
    }

    private static void doTransferDepCoin(DepChainClientLibrary client, String[] args)
            throws Exception {
        // transfer <from> <to> <amount> <nonce> <gasPrice> <gasLimit> <privKeyPath>
        if (args.length < 10) { System.err.println("Usage: transfer <from> <to> <amount> <nonce> <gasPrice> <gasLimit> <privKeyPath>"); System.exit(1); }
        String     from       = args[3];
        String     to         = args[4];
        long       amount     = Long.parseLong(args[5]);
        long       nonce      = Long.parseLong(args[6]);
        long       gasPrice   = Long.parseLong(args[7]);
        long       gasLimit   = Long.parseLong(args[8]);
        PrivateKey privateKey = PemKeyLoader.loadPrivateKey(Path.of(args[9]));

        TransactionReceipt receipt = client.transferDepCoin(
                from, to, amount, nonce, gasPrice, gasLimit, privateKey).get();
        printReceipt(receipt);
    }

    private static void doTransferIst(DepChainClientLibrary client, String[] args)
            throws Exception {
        // ist-transfer <istAddr> <from> <to> <amount> <nonce> <gasPrice> <gasLimit> <privKeyPath>
        if (args.length < 11) { System.err.println("Usage: ist-transfer <istAddr> <from> <to> <amount> <nonce> <gasPrice> <gasLimit> <privKeyPath>"); System.exit(1); }
        String     istAddr    = args[3];
        String     from       = args[4];
        String     to         = args[5];
        long       amount     = Long.parseLong(args[6]);
        long       nonce      = Long.parseLong(args[7]);
        long       gasPrice   = Long.parseLong(args[8]);
        long       gasLimit   = Long.parseLong(args[9]);
        PrivateKey privateKey = PemKeyLoader.loadPrivateKey(Path.of(args[10]));

        TransactionReceipt receipt = client.transferIstCoin(
                istAddr, from, to, amount, nonce, gasPrice, gasLimit, privateKey).get();
        printReceipt(receipt);
    }

    private static void doApproveIst(DepChainClientLibrary client, String[] args)
            throws Exception {
        // ist-approve <istAddr> <from> <spender> <amount> <nonce> <gasPrice> <gasLimit> <privKeyPath>
        if (args.length < 11) { System.err.println("Usage: ist-approve <istAddr> <from> <spender> <amount> <nonce> <gasPrice> <gasLimit> <privKeyPath>"); System.exit(1); }
        String     istAddr    = args[3];
        String     from       = args[4];
        String     spender    = args[5];
        long       amount     = Long.parseLong(args[6]);
        long       nonce      = Long.parseLong(args[7]);
        long       gasPrice   = Long.parseLong(args[8]);
        long       gasLimit   = Long.parseLong(args[9]);
        PrivateKey privateKey = PemKeyLoader.loadPrivateKey(Path.of(args[10]));

        TransactionReceipt receipt = client.approveIstCoin(
                istAddr, from, spender, amount, nonce, gasPrice, gasLimit, privateKey).get();
        printReceipt(receipt);
    }

    private static void doAppend(DepChainClientLibrary client, String[] args)
            throws Exception {
        if (args.length < 4) { System.err.println("Usage: append <value>"); System.exit(1); }
        StringBuilder value = new StringBuilder(args[3]);
        for (int i = 4; i < args.length; i++) value.append(" ").append(args[i]);
        client.append(value.toString()).get();
        System.out.println("Decided: " + value);
    }

    private static void runInteractiveCommand(DepChainClientLibrary client, Scanner scanner, String command)
            throws Exception {
        switch (command) {
            case "balance" -> interactiveBalance(client, scanner);
            case "transfer" -> interactiveTransferDepCoin(client, scanner);
            case "ist-transfer" -> interactiveTransferIst(client, scanner);
            case "ist-approve" -> interactiveApproveIst(client, scanner);
            case "append" -> interactiveAppend(client, scanner);
            default -> {
                System.err.println("Unknown command: " + command);
                printInteractiveHelp(System.out);
            }
        }
    }

    private static void interactiveBalance(DepChainClientLibrary client, Scanner scanner) throws Exception {
        String address = prompt(scanner, "address");
        if (address == null) {
            return;
        }

        DepChainClientLibrary.BalanceResult result = client.queryBalance(address).get();
        System.out.println("Address:    " + result.getAddress());
        System.out.println("DepCoin:    " + result.getDepCoinBalance());
        System.out.println("BlockHeight:" + result.getBlockHeight());
        System.out.println("BlockHash:  " + result.getBlockHash());
    }

    private static void interactiveTransferDepCoin(DepChainClientLibrary client, Scanner scanner) throws Exception {
        String from = prompt(scanner, "from");
        String to = prompt(scanner, "to");
        long amount = promptLong(scanner, "amount");
        long nonce = promptLong(scanner, "nonce");
        long gasPrice = promptLong(scanner, "gasPrice");
        long gasLimit = promptLong(scanner, "gasLimit");
        PrivateKey privateKey = loadPrivateKey(prompt(scanner, "privateKeyPath"));

        TransactionReceipt receipt = client.transferDepCoin(from, to, amount, nonce, gasPrice, gasLimit, privateKey).get();
        printReceipt(receipt);
    }

    private static void interactiveTransferIst(DepChainClientLibrary client, Scanner scanner) throws Exception {
        String istAddr = prompt(scanner, "istCoinAddress");
        String from = prompt(scanner, "from");
        String to = prompt(scanner, "to");
        long amount = promptLong(scanner, "amount");
        long nonce = promptLong(scanner, "nonce");
        long gasPrice = promptLong(scanner, "gasPrice");
        long gasLimit = promptLong(scanner, "gasLimit");
        PrivateKey privateKey = loadPrivateKey(prompt(scanner, "privateKeyPath"));

        TransactionReceipt receipt = client.transferIstCoin(istAddr, from, to, amount, nonce, gasPrice, gasLimit, privateKey).get();
        printReceipt(receipt);
    }

    private static void interactiveApproveIst(DepChainClientLibrary client, Scanner scanner) throws Exception {
        String istAddr = prompt(scanner, "istCoinAddress");
        String from = prompt(scanner, "from");
        String spender = prompt(scanner, "spender");
        long amount = promptLong(scanner, "amount");
        long nonce = promptLong(scanner, "nonce");
        long gasPrice = promptLong(scanner, "gasPrice");
        long gasLimit = promptLong(scanner, "gasLimit");
        PrivateKey privateKey = loadPrivateKey(prompt(scanner, "privateKeyPath"));

        TransactionReceipt receipt = client.approveIstCoin(istAddr, from, spender, amount, nonce, gasPrice, gasLimit, privateKey).get();
        printReceipt(receipt);
    }

    private static void interactiveAppend(DepChainClientLibrary client, Scanner scanner) throws Exception {
        String value = prompt(scanner, "value");
        if (value == null) {
            return;
        }

        client.append(value).get();
        System.out.println("Decided: " + value);
    }

    private static String prompt(Scanner scanner, String label) {
        System.out.print(label + ": ");
        if (!scanner.hasNextLine()) {
            return null;
        }

        String value = scanner.nextLine().trim();
        if (value.equalsIgnoreCase("quit") || value.equalsIgnoreCase("exit")) {
            return null;
        }

        return value;
    }

    private static long promptLong(Scanner scanner, String label) {
        String raw = prompt(scanner, label);
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Missing value for " + label);
        }

        return Long.parseLong(raw);
    }

    private static PrivateKey loadPrivateKey(String keyPath) throws Exception {
        if (keyPath == null || keyPath.isBlank()) {
            throw new IllegalArgumentException("Missing privateKeyPath");
        }

        return PemKeyLoader.loadPrivateKey(Path.of(keyPath));
    }

    private static boolean isExitCommand(String command) {
        return "quit".equals(command) || "exit".equals(command);
    }

    private static void printInteractiveHelp(PrintStream out) {
        out.println("Commands:");
        out.println("  balance");
        out.println("  transfer");
        out.println("  ist-transfer");
        out.println("  ist-approve");
        out.println("  append");
        out.println("  help");
        out.println("  quit");
    }

    private static DepChainClientLibrary createClient(String host, int clientPort) {
        Path configPath = Path.of("config", "cluster-config.json");
        try {
            SystemConfig config = new ClusterConfigLoader(configPath).loadClusterView();
            List<InetSocketAddress> targets = new ArrayList<>();
            for (NodeInfo node : config.getMembers()) {
                InetSocketAddress nodeAddr = node.getAddress();
                targets.add(new InetSocketAddress(
                        nodeAddr.getHostString(),
                        nodeAddr.getPort() + ClientRequestHandler.CLIENT_PORT_OFFSET));
            }
            if (!targets.isEmpty()) {
                return new DepChainClientLibrary(targets, config.getF());
            }
        } catch (Exception e) {
            System.err.println("Warning: could not load " + configPath + ", falling back to single target: " + e.getMessage());
        }
        return new DepChainClientLibrary(host, clientPort);
    }

    private static void printReceipt(TransactionReceipt receipt) {
        System.out.println("Status:      " + receipt.getStatus());
        System.out.println("TxId:        " + receipt.getTxId());
        System.out.println("GasUsed:     " + receipt.getGasUsed());
        System.out.println("FeePaid:     " + receipt.getFeePaid());
        System.out.println("BlockHeight: " + receipt.getBlockHeight());
        System.out.println("BlockHash:   " + receipt.getBlockHash());
        if (receipt.getErrorCode() != null && receipt.getErrorCode().name() != null
                && !receipt.getErrorCode().name().equals("NONE")) {
            System.out.println("ErrorCode:   " + receipt.getErrorCode());
        }
        byte[] rd = receipt.getReturnData();
        if (rd != null && rd.length >= 32) {
            long decoded = AbiEncoder.decodeUint256(Bytes.wrap(rd));
            System.out.println("ReturnData:  " + decoded + " (decoded uint256)");
        }
    }

    private static void printUsage() {
        System.err.println("DepChain Stage 2 Client");
        System.err.println("Usage:");
        System.err.println("  <host> <port> balance <address>");
        System.err.println("  <host> <port> transfer <from> <to> <amount> <nonce> <gasPrice> <gasLimit> <privKeyPath>");
        System.err.println("  <host> <port> ist-transfer <istAddr> <from> <to> <amount> <nonce> <gasPrice> <gasLimit> <privKeyPath>");
        System.err.println("  <host> <port> ist-approve  <istAddr> <from> <spender> <amount> <nonce> <gasPrice> <gasLimit> <privKeyPath>");
        System.err.println("  <host> <port> append <value>    (Stage 1 compat)");
    }
}
