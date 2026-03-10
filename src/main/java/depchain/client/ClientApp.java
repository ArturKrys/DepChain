package depchain.client;

import java.util.ArrayList;
import java.util.Scanner;

/**
 * Simple command-line client placeholder that would use {@link ClientLibrary}
 * to submit append requests to the blockchain.
 */
public class ClientApp {

    public static void main(String[] args) {
        if (args.length < 11) {
            System.out.println("Usage: mvn -Dexec.mainClass=\"depchain.client.ClientApp\" -Dexec.args=\"<host> <port> <numMembers> <memberHost> <memberPort> ...\"");
            return;
        }

        final String host = args[0];
        final int port = Integer.parseInt(args[1]);
        final int numMembers = Integer.parseInt(args[2]);
        ArrayList<String> hosts = new ArrayList<>();
        ArrayList<Integer> ports = new ArrayList<>();
        for (int i = 0; i < numMembers; i++) {
            hosts.add(args[3 + i*2]);
            ports.add(Integer.parseInt(args[4 + i*2]));
        }

        SimpleClientLibrary lib = new SimpleClientLibrary(host, port, hosts, ports);
        Scanner sc = new Scanner(System.in);
        while (true) {
            System.out.print("> ");
            String[] cmd = sc.nextLine().split(" ");

            if (cmd[0].equals("exit")) {
                lib.getUdpEndpoint().stop();
                break;
            } 
            if (cmd[0].equals("help") || cmd.length != 2) {
                printHelp();
                continue;
            }

            try {
                switch (cmd[0]) {
                    case "append": lib.append(cmd[1]); break;
                    default: System.out.println("Unknown command"); printHelp(); break;
                }
            } catch (Exception e) {
                System.out.println("Error: " + e.getMessage());
                e.printStackTrace();
            }
        }

        sc.close();
    }

    private static void printHelp() {
        System.out.println("""
                Available commands:
                    append <string>
                    exit
                """);
    }
}

