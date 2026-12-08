import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;

/**
 * NetQuizClient.java
 * Client application for NetQuiz:
 *  1. Sends UDP Broadcast on port 8888 to automatically discover the LAN Quiz Server.
 *  2. Opens a persistent TCP Socket (port 9090) for real-time quiz & buzzer events.
 *  3. Measures network Round-Trip Time (RTT) via PING/PONG.
 */
public class NetQuizClient {

    private enum ClientState { LOBBY, BUZZING, BUZZ_SENT, ANSWERING, LOCKED, FINISHED }

    private volatile ClientState state = ClientState.LOBBY;
    private volatile int activeQuestionId = -1;
    private volatile boolean running = true;
    private PrintWriter out;

    public static void main(String[] args) throws Exception {
        String cliIp = null;
        String cliName = null;
        String cliUsn = null;

        for (String arg : args) {
            if (arg.startsWith("--ip=")) cliIp = arg.substring(5);
            else if (arg.startsWith("--name=")) cliName = arg.substring(7);
            else if (arg.startsWith("--usn=")) cliUsn = arg.substring(6);
        }

        new NetQuizClient().runClient(cliIp, cliName, cliUsn);
    }

    public void runClient(String cliIp, String cliName, String cliUsn) throws Exception {
        BufferedReader console = new BufferedReader(new InputStreamReader(System.in));

        System.out.println("=========================================================================");
        System.out.println("   NETQUIZ CLIENT - LAN Quiz & Live Buzzer (TCP + UDP Discovery)");
        System.out.println("=========================================================================");

        // 1. Discover Server via UDP Broadcast (unless explicit --ip given)
        String serverIp = cliIp;
        int serverPort = Protocol.TCP_SERVER_PORT;

        if (serverIp == null || serverIp.isEmpty()) {
            DiscoveryResult found = discoverServerViaUdp();
            if (found != null) {
                serverIp = found.ip;
                serverPort = found.port;
                System.out.println("[UDP] Discovered '" + found.title + "' at " + serverIp + ":" + serverPort);
            } else {
                System.out.print("[UDP] No server responded to broadcast. Enter Server IP [127.0.0.1]: ");
                String manual = console.readLine();
                serverIp = (manual == null || manual.trim().isEmpty()) ? "127.0.0.1" : manual.trim();
            }
        }

        // 2. Prompt Player Identity
        String playerName = cliName;
        if (playerName == null || playerName.isEmpty()) {
            System.out.print("Enter your Name : ");
            playerName = console.readLine();
            if (playerName == null || playerName.trim().isEmpty()) playerName = "Player";
        }
        playerName = playerName.trim();

        String usn = cliUsn;
        if (usn == null || usn.isEmpty()) {
            System.out.print("Enter your USN  : ");
            usn = console.readLine();
            if (usn == null || usn.trim().isEmpty()) usn = "1BG24CS000";
        }
        usn = usn.trim();

        // 3. Connect over TCP Socket
        System.out.println("[TCP] Connecting to " + serverIp + ":" + serverPort + " ...");
        try (Socket socket = new Socket(serverIp, serverPort)) {
            socket.setTcpNoDelay(true); // Send buzzer packets immediately without Nagle buffering
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);

            // Start asynchronous TCP listener thread
            Thread readerThread = new Thread(() -> listenToServer(in), "Server-Listener");
            readerThread.setDaemon(true);
            readerThread.start();

            // Send JOIN handshake and RTT PING probe
            send(Protocol.pack(Protocol.CMD_JOIN, playerName, usn));
            send(Protocol.pack(Protocol.CMD_PING, String.valueOf(System.currentTimeMillis())));

            // 4. Main User Input Loop (Buzz / Answer)
            while (running && state != ClientState.FINISHED) {
                String input = console.readLine();
                if (input == null) break;
                input = input.trim();

                if ("quit".equalsIgnoreCase(input)) {
                    send(Protocol.pack(Protocol.CMD_QUIT));
                    break;
                }

                if (state == ClientState.BUZZING) {
                    // User hit ENTER (or typed anything) to buzz in!
                    state = ClientState.BUZZ_SENT;
                    send(Protocol.pack(Protocol.CMD_BUZZ,
                        String.valueOf(activeQuestionId),
                        String.valueOf(System.currentTimeMillis())));
                    System.out.println("[BUZZ] Signal sent! Waiting for server mutex lock...");
                } else if (state == ClientState.ANSWERING) {
                    String opt = input.toUpperCase();
                    if (opt.equals("A") || opt.equals("B") || opt.equals("C") || opt.equals("D")) {
                        send(Protocol.pack(Protocol.CMD_ANSWER, String.valueOf(activeQuestionId), opt));
                        state = ClientState.LOCKED;
                    } else {
                        System.out.print("Invalid option! Please type A, B, C, or D and press ENTER: ");
                    }
                } else if (state == ClientState.LOCKED) {
                    System.out.println("[WAIT] Buzzer locked by another player. Wait for next question.");
                }
            }
        }
        System.out.println("\nDisconnected from NetQuiz Server. Goodbye!");
    }

    private void send(String msg) {
        if (out != null) {
            synchronized (out) {
                out.println(msg);
                out.flush();
            }
        }
    }

    private static class DiscoveryResult {
        final String ip;
        final int port;
        final String title;
        DiscoveryResult(String ip, int port, String title) {
            this.ip = ip; this.port = port; this.title = title;
        }
    }

    /**
     * Broadcasts a UDP discovery packet on port 8888 across 255.255.255.255
     * and all local interface broadcast addresses.
     */
    private DiscoveryResult discoverServerViaUdp() {
        System.out.println("[UDP] Broadcasting server discovery probe on port " + Protocol.UDP_DISCOVERY_PORT + "...");
        try (DatagramSocket udp = new DatagramSocket()) {
            udp.setBroadcast(true);
            udp.setSoTimeout(2500);

            byte[] reqBytes = Protocol.UDP_DISCOVER_REQ.getBytes(StandardCharsets.UTF_8);

            // Global broadcast
            try {
                udp.send(new DatagramPacket(reqBytes, reqBytes.length,
                    InetAddress.getByName("255.255.255.255"), Protocol.UDP_DISCOVERY_PORT));
            } catch (IOException ignored) {}

            // Per-interface subnet broadcasts + loopback fallback
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress bcast = ia.getBroadcast();
                    if (bcast != null) {
                        try {
                            udp.send(new DatagramPacket(reqBytes, reqBytes.length, bcast, Protocol.UDP_DISCOVERY_PORT));
                        } catch (IOException ignored) {}
                    }
                }
            }
            try {
                udp.send(new DatagramPacket(reqBytes, reqBytes.length,
                    InetAddress.getByName("127.0.0.1"), Protocol.UDP_DISCOVERY_PORT));
            } catch (IOException ignored) {}

            byte[] buf = new byte[512];
            DatagramPacket resp = new DatagramPacket(buf, buf.length);
            udp.receive(resp);
            String reply = new String(resp.getData(), 0, resp.getLength(), StandardCharsets.UTF_8).trim();
            String[] parts = Protocol.unpack(reply);
            if (parts.length >= 3 && Protocol.UDP_DISCOVER_RES_PREFIX.equals(parts[0])) {
                return new DiscoveryResult(resp.getAddress().getHostAddress(), Integer.parseInt(parts[1]), parts[2]);
            }
        } catch (SocketTimeoutException e) {
            return null;
        } catch (IOException e) {
            System.out.println("[UDP] Discovery warning: " + e.getMessage());
        }
        return null;
    }

    private void listenToServer(BufferedReader in) {
        try {
            String line;
            while ((line = in.readLine()) != null) {
                String[] parts = Protocol.unpack(line);
                if (parts.length == 0) continue;
                String type = parts[0];

                switch (type) {
                    case Protocol.MSG_WELCOME:
                        System.out.println("[TCP] Joined! Assigned Player ID #" + parts[1]
                            + " | Total Questions: " + parts[3]);
                        break;

                    case Protocol.MSG_PONG:
                        long sentMs = Long.parseLong(parts[1]);
                        long rtt = Math.max(0, System.currentTimeMillis() - sentMs);
                        System.out.println("[PING] Measured TCP Round-Trip Time (RTT): " + rtt + " ms");
                        break;

                    case Protocol.MSG_LOBBY:
                        System.out.println("[LOBBY] Players online (" + parts[1] + "): " + parts[2]);
                        break;

                    case Protocol.MSG_QUESTION:
                        activeQuestionId = Integer.parseInt(parts[1]);
                        state = ClientState.BUZZING;
                        System.out.println("\n=========================================================================");
                        System.out.println("  QUESTION " + parts[1] + " (Buzz within " + parts[7] + "s)");
                        System.out.println("=========================================================================");
                        System.out.println("  " + parts[2]);
                        System.out.println("    A) " + parts[3]);
                        System.out.println("    B) " + parts[4]);
                        System.out.println("    C) " + parts[5]);
                        System.out.println("    D) " + parts[6]);
                        System.out.println("-------------------------------------------------------------------------");
                        System.out.println("  >>> PRESS [ENTER] NOW TO BUZZ IN FIRST! <<<");
                        break;

                    case Protocol.MSG_BUZZ_WON:
                        state = ClientState.ANSWERING;
                        System.out.println("\n[*** BUZZER WON ***] You locked the buzzer in " + parts[3] + " ms!");
                        System.out.print("You have " + parts[4] + "s! Type A, B, C, or D and press ENTER: ");
                        break;

                    case Protocol.MSG_BUZZ_LOCKED:
                        state = ClientState.LOCKED;
                        String lagInfo = (parts.length > 3 && !"0.00".equals(parts[3]))
                            ? " (you were +" + parts[3] + " ms behind)"
                            : "";
                        System.out.println("\n[LOCKED] " + parts[2] + " buzzed first" + lagInfo + ". Waiting for answer...");
                        break;

                    case Protocol.MSG_RESULT:
                        state = ClientState.LOBBY;
                        System.out.println("\n--- ROUND " + parts[1] + " RESULT ---");
                        System.out.println("  Buzzed By  : " + parts[2] + " (Chosen: " + parts[3] + ")");
                        System.out.println("  Outcome    : " + ("true".equals(parts[5]) ? "CORRECT" : "INCORRECT")
                            + " (" + parts[6] + " pts) | Correct Option: " + parts[4]);
                        System.out.println("  Explanation: " + parts[7]);
                        break;

                    case Protocol.MSG_SCOREBOARD:
                        System.out.println("\n+-------------- STANDINGS --------------+");
                        if (parts.length > 1 && !parts[1].isEmpty()) {
                            String[] entries = parts[1].split(",");
                            for (int i = 0; i < entries.length; i++) {
                                String[] kv = entries[i].split(":");
                                System.out.printf("| #%d %-22s %6s pts |%n", i + 1, kv[0], kv[1]);
                            }
                        }
                        System.out.println("+---------------------------------------+");
                        System.out.println("Waiting for host to launch next question...");
                        break;

                    case Protocol.MSG_GAME_OVER:
                        state = ClientState.FINISHED;
                        System.out.println("\n=========================================================================");
                        System.out.println("  QUIZ COMPLETE! WINNER: " + parts[1] + " (" + parts[2] + " pts)");
                        System.out.println("  Press ENTER to exit.");
                        System.out.println("=========================================================================");
                        break;

                    case Protocol.MSG_INFO:
                        System.out.println("[INFO] " + parts[1]);
                        break;

                    case Protocol.MSG_ERROR:
                        System.out.println("[WARN] " + parts[1]);
                        break;
                }
            }
        } catch (IOException e) {
            if (running) {
                System.out.println("\n[TCP] Connection closed by server.");
            }
        } finally {
            running = false;
        }
    }
}
