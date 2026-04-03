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

public class ClientApp {
    private String host;
    private int clientPort;
    private PrivateKey priv;
    private int nonce = 0;

    public ClientApp(String host, int clientPort, PrivateKey priv) {
        this.host = host;
        this.clientPort = clientPort;
        this.priv = priv;
    }

    public void runInteractive() {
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
                    runInteractiveCommand(client, scanner, normalized, priv);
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

    private void runInteractiveCommand(DepChainClientLibrary client, Scanner scanner, String command, PrivateKey priv)
            throws Exception {
        switch (command) {
            case "balance" -> interactiveBalance(client, scanner);
            case "transfer" -> interactiveTransferDepCoin(client, scanner, priv);
            case "ist-transfer" -> interactiveTransferIst(client, scanner, priv);
            case "ist-approve" -> interactiveApproveIst(client, scanner, priv);
            case "append" -> interactiveAppend(client, scanner);
            default -> {
                System.err.println("Unknown command: " + command);
                printInteractiveHelp(System.out);
            }
        }
    }

    private void interactiveBalance(DepChainClientLibrary client, Scanner scanner) throws Exception {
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

    private void interactiveTransferDepCoin(DepChainClientLibrary client, Scanner scanner, PrivateKey priv) throws Exception {
        String from = prompt(scanner, "from");
        String to = prompt(scanner, "to");
        long amount = promptLong(scanner, "amount");
        long gasPrice = promptLong(scanner, "gasPrice");
        long gasLimit = promptLong(scanner, "gasLimit");

        TransactionReceipt receipt = client.transferDepCoin(from, to, amount, nonce, gasPrice, gasLimit, priv).get();
        if (receipt.getStatus() == TransactionReceipt.Status.COMMITTED) {
            nonce++;
        }
        printReceipt(receipt);
    }

    private void interactiveTransferIst(DepChainClientLibrary client, Scanner scanner, PrivateKey priv) throws Exception {
        String istAddr = prompt(scanner, "istCoinAddress");
        String from = prompt(scanner, "from");
        String to = prompt(scanner, "to");
        long amount = promptLong(scanner, "amount");
        long gasPrice = promptLong(scanner, "gasPrice");
        long gasLimit = promptLong(scanner, "gasLimit");

        TransactionReceipt receipt = client.transferIstCoin(istAddr, from, to, amount, nonce, gasPrice, gasLimit, priv).get();
        if (receipt.getStatus() == TransactionReceipt.Status.COMMITTED) {
            nonce++;
        }
        printReceipt(receipt);
    }

    private void interactiveApproveIst(DepChainClientLibrary client, Scanner scanner, PrivateKey priv) throws Exception {
        String istAddr = prompt(scanner, "istCoinAddress");
        String from = prompt(scanner, "from");
        String spender = prompt(scanner, "spender");
        long amount = promptLong(scanner, "amount");
        long gasPrice = promptLong(scanner, "gasPrice");
        long gasLimit = promptLong(scanner, "gasLimit");

        TransactionReceipt receipt = client.approveIstCoin(istAddr, from, spender, amount, nonce, gasPrice, gasLimit, priv).get();
        if (receipt.getStatus() == TransactionReceipt.Status.COMMITTED) {
            nonce++;
        }
        printReceipt(receipt);
    }

    private void interactiveAppend(DepChainClientLibrary client, Scanner scanner) throws Exception {
        String value = prompt(scanner, "value");
        if (value == null) {
            return;
        }

        client.append(value).get();
        System.out.println("Decided: " + value);
    }

    private String prompt(Scanner scanner, String label) {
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

    private long promptLong(Scanner scanner, String label) {
        String raw = prompt(scanner, label);
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Missing value for " + label);
        }

        return Long.parseLong(raw);
    }

    private boolean isExitCommand(String command) {
        return "quit".equals(command) || "exit".equals(command);
    }

    private void printInteractiveHelp(PrintStream out) {
        out.println("Commands:");
        out.println("  balance");
        out.println("  transfer");
        out.println("  ist-transfer");
        out.println("  ist-approve");
        out.println("  append");
        out.println("  help");
        out.println("  quit");
    }

    private DepChainClientLibrary createClient(String host, int clientPort) {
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

    private void printReceipt(TransactionReceipt receipt) {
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
}
