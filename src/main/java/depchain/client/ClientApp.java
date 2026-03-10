package depchain.client;

import java.util.concurrent.ExecutionException;

/**
 * Command-line client. Sends one append request to a node and waits for confirmation.
 * Usage: host clientPort value
 * Example: 127.0.0.1 19000 "hello"
 * (Client port = member port + 10000; e.g. node on 9000 uses client port 19000)
 */
public class ClientApp {

    public static void main(String[] args) {
        if (args.length < 3) {
            System.err.println("Usage: <host> <clientPort> <value>");
            System.err.println("Example: 127.0.0.1 19000 \"hello\"");
            System.exit(1);
        }
        String host = args[0];
        int clientPort = Integer.parseInt(args[1]);
        StringBuilder value = new StringBuilder(args[2]);
        for (int i = 3; i < args.length; i++) {
            value.append(" ").append(args[i]);
        }

        try (DepChainClientLibrary client = new DepChainClientLibrary(host, clientPort)) {
            client.start();
            client.append(value.toString()).get();
            System.out.println("Append decided: " + value);
        } catch (ExecutionException e) {
            if (e.getCause() != null && e.getCause().getClass().getSimpleName().contains("Timeout")) {
                System.err.println("Timeout waiting for decision");
            } else {
                System.err.println("Error: " + e.getCause().getMessage());
            }
            System.exit(2);
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }
}
