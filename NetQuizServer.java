import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * NetQuizServer.java
 * Multi-Client LAN Quiz & Live Buzzer Server using:
 *  1. UDP Broadcast Listener (Port 8888) for zero-config server discovery.
 *  2. Multi-threaded TCP ServerSocket (Port 9090) with ExecutorService thread pool.
 *  3. ReentrantLock Mutex for atomic fastest-finger-first buzzer resolution.
 */
public class NetQuizServer {

    private static final SimpleDateFormat TIME_FMT = new SimpleDateFormat("HH:mm:ss.SSS");

    private final List<QuestionBank.Question> questions = QuestionBank.loadQuestions();
    private final List<ClientHandler> clients = new CopyOnWriteArrayList<>();
    private final ExecutorService clientPool = Executors.newCachedThreadPool();
    private final ScheduledExecutorService timerPool = Executors.newScheduledThreadPool(2);
    private final AtomicInteger playerIdSeq = new AtomicInteger(1);

    // Mutex lock protecting buzzer race conditions & round state transitions
    private final ReentrantLock roundLock = new ReentrantLock(true); // fair FIFO lock

    private enum RoundPhase { IDLE, BUZZING, ANSWERING, FINISHED }

    private volatile boolean running = true;
    private volatile RoundPhase phase = RoundPhase.IDLE;
    private int currentQuestionIndex = -1;
    private QuestionBank.Question activeQuestion = null;
    private long roundStartNano = 0L;
    private long winnerBuzzNano = 0L;
    private ClientHandler buzzerWinner = null;
    private ScheduledFuture<?> activeTimerTask = null;

    // Optional auto-run mode for automated testing
    private final boolean autoMode;
    private final int autoMinPlayers;
    private final Object roundDoneMonitor = new Object();

    public NetQuizServer(boolean autoMode, int autoMinPlayers) {
        this.autoMode = autoMode;
        this.autoMinPlayers = autoMinPlayers;
    }

    private static void log(String tag, String msg) {
        System.out.printf("[%s] [%-10s] %s%n", TIME_FMT.format(new Date()), tag, msg);
    }

    public void start() throws IOException {
        printBanner();

        // 1. Start UDP Broadcast Discovery Responder Thread
        Thread udpThread = new Thread(this::runUdpDiscoveryListener, "UDP-Discovery");
        udpThread.setDaemon(true);
        udpThread.start();

        // 2. Start TCP ServerSocket Accept Thread
        ServerSocket serverSocket = new ServerSocket(Protocol.TCP_SERVER_PORT);
        log("TCP-INIT", "Listening for TCP clients on port " + Protocol.TCP_SERVER_PORT);

        Thread acceptThread = new Thread(() -> {
            while (running && !serverSocket.isClosed()) {
                try {
                    Socket socket = serverSocket.accept();
                    socket.setTcpNoDelay(true); // Disable Nagle's algorithm for instant buzzer response
                    ClientHandler handler = new ClientHandler(socket);
                    clients.add(handler);
                    clientPool.submit(handler);
                } catch (IOException e) {
                    if (running) {
                        log("TCP-ERR", "Accept failed: " + e.getMessage());
                    }
                }
            }
        }, "TCP-Acceptor");
        acceptThread.setDaemon(true);
        acceptThread.start();

        // 3. Host Control Loop (Interactive or Automated)
        if (autoMode) {
            runAutomatedSession();
        } else {
            runInteractiveHostConsole();
        }

        // Shutdown sequence
        running = false;
        try { serverSocket.close(); } catch (IOException ignored) {}
        clientPool.shutdownNow();
        timerPool.shutdownNow();
        log("SHUTDOWN", "NetQuiz Server stopped cleanly.");
    }

    private void printBanner() {
        System.out.println("=========================================================================");
        System.out.println("   NETQUIZ SERVER - Multi-Client LAN Quiz & Live Buzzer (TCP + UDP)");
        System.out.println("   Project Title : NetQuiz - 1BG24CS133 (Computer Networks Socket Demo)");
        try {
            System.out.println("   Server LAN IP : " + InetAddress.getLocalHost().getHostAddress());
        } catch (Exception ignored) {}
        System.out.println("   UDP Discovery : Port " + Protocol.UDP_DISCOVERY_PORT);
        System.out.println("   TCP Game Port : Port " + Protocol.TCP_SERVER_PORT);
        System.out.println("   Loaded Quiz   : " + questions.size() + " Computer Networks Questions");
        System.out.println("=========================================================================");
    }

    /**
     * Thread 1: Listens for UDP broadcast probes from clients on the LAN.
     */
    private void runUdpDiscoveryListener() {
        try (DatagramSocket udpSocket = new DatagramSocket(Protocol.UDP_DISCOVERY_PORT, InetAddress.getByName("0.0.0.0"))) {
            udpSocket.setBroadcast(true);
            log("UDP-INIT", "UDP Discovery Responder active on port " + Protocol.UDP_DISCOVERY_PORT);
            byte[] buf = new byte[512];

            while (running) {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                udpSocket.receive(packet);
                String payload = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();

                if (Protocol.UDP_DISCOVER_REQ.equals(payload)) {
                    String clientIp = packet.getAddress().getHostAddress();
                    int clientPort = packet.getPort();
                    log("UDP-PROBE", "Discovery request from " + clientIp + ":" + clientPort);

                    String reply = Protocol.pack(
                        Protocol.UDP_DISCOVER_RES_PREFIX,
                        String.valueOf(Protocol.TCP_SERVER_PORT),
                        "NetQuiz CN Live Server"
                    );
                    byte[] replyBytes = reply.getBytes(StandardCharsets.UTF_8);
                    DatagramPacket resp = new DatagramPacket(replyBytes, replyBytes.length, packet.getAddress(), clientPort);
                    udpSocket.send(resp);
                }
            }
        } catch (IOException e) {
            if (running) {
                log("UDP-ERR", "UDP Discovery Listener error: " + e.getMessage());
            }
        }
    }

    private void runInteractiveHostConsole() {
        BufferedReader hostIn = new BufferedReader(new InputStreamReader(System.in));
        System.out.println("\n[HOST] Waiting for players to join...");
        System.out.println("[HOST] Commands: Press ENTER to start / launch next question | 'scores' | 'quit'\n");

        while (running) {
            try {
                if (phase == RoundPhase.FINISHED) {
                    break;
                }
                String cmd = hostIn.readLine();
                if (cmd == null || "quit".equalsIgnoreCase(cmd.trim())) {
                    break;
                }
                cmd = cmd.trim().toLowerCase();

                if ("scores".equals(cmd)) {
                    printScoreboardToConsole();
                    continue;
                }

                if (phase == RoundPhase.BUZZING || phase == RoundPhase.ANSWERING) {
                    System.out.println("[HOST] Round is currently active! Wait for the round to finish.");
                    continue;
                }

                int readyPlayers = countJoinedPlayers();
                if (readyPlayers == 0) {
                    System.out.println("[HOST] No joined players yet. Start at least one NetQuizClient first.");
                    continue;
                }

                if (!launchNextQuestion()) {
                    break;
                }
            } catch (IOException e) {
                break;
            }
        }
    }

    private void runAutomatedSession() {
        log("AUTO", "Waiting for at least " + autoMinPlayers + " players to join...");
        long waitLimit = System.currentTimeMillis() + 15_000;
        while (countJoinedPlayers() < autoMinPlayers && System.currentTimeMillis() < waitLimit) {
            try { Thread.sleep(100); } catch (InterruptedException ignored) {}
        }
        try { Thread.sleep(400); } catch (InterruptedException ignored) {}

        while (running && phase != RoundPhase.FINISHED && launchNextQuestion()) {
            synchronized (roundDoneMonitor) {
                while (phase == RoundPhase.BUZZING || phase == RoundPhase.ANSWERING) {
                    try { roundDoneMonitor.wait(500); } catch (InterruptedException ignored) {}
                }
            }
            try { Thread.sleep(400); } catch (InterruptedException ignored) {}
        }
        try { Thread.sleep(500); } catch (InterruptedException ignored) {}
    }

    private int countJoinedPlayers() {
        int c = 0;
        for (ClientHandler ch : clients) {
            if (ch.joined) c++;
        }
        return c;
    }

    private boolean launchNextQuestion() {
        roundLock.lock();
        try {
            if (phase == RoundPhase.FINISHED) {
                return false;
            }
            if (currentQuestionIndex + 1 >= questions.size()) {
                concludeGame();
                return false;
            }
            currentQuestionIndex++;

            cancelTimer();
            activeQuestion = questions.get(currentQuestionIndex);
            buzzerWinner = null;
            phase = RoundPhase.BUZZING;
            roundStartNano = System.nanoTime();
            winnerBuzzNano = 0L;

            log("QUESTION", String.format("Q%d/%d -> %s",
                activeQuestion.id, questions.size(), activeQuestion.prompt));

            broadcast(Protocol.pack(
                Protocol.MSG_QUESTION,
                String.valueOf(activeQuestion.id),
                activeQuestion.prompt,
                activeQuestion.optA,
                activeQuestion.optB,
                activeQuestion.optC,
                activeQuestion.optD,
                String.valueOf(Protocol.QUESTION_BUZZ_TIMEOUT_SEC)
            ));

            final int qIdSnapshot = activeQuestion.id;
            activeTimerTask = timerPool.schedule(() -> handleBuzzTimeout(qIdSnapshot),
                Protocol.QUESTION_BUZZ_TIMEOUT_SEC, TimeUnit.SECONDS);
            return true;
        } finally {
            roundLock.unlock();
        }
    }

    /**
     * Critical Section: Guarantees strictly ONE client acquires the buzzer lock per question.
     */
    private void handleBuzz(ClientHandler client, int qId) {
        long arrivalNano = System.nanoTime();
        roundLock.lock();
        try {
            if (activeQuestion == null || activeQuestion.id != qId) {
                client.send(Protocol.pack(Protocol.MSG_ERROR, "Stale buzzer for inactive question."));
                return;
            }

            if (phase == RoundPhase.BUZZING && buzzerWinner == null) {
                // First client thread enters here -> wins the buzzer lock
                buzzerWinner = client;
                winnerBuzzNano = arrivalNano;
                phase = RoundPhase.ANSWERING;
                cancelTimer();

                double reactionMs = (arrivalNano - roundStartNano) / 1_000_000.0;
                log("BUZZ-WIN", String.format("Q%d LOCKED by %s (%s) in %.2f ms",
                    qId, client.playerName, client.usn, reactionMs));

                client.send(Protocol.pack(
                    Protocol.MSG_BUZZ_WON,
                    String.valueOf(qId),
                    client.playerName,
                    String.format("%.2f", reactionMs),
                    String.valueOf(Protocol.ANSWER_TIMEOUT_SEC)
                ));

                // Notify all other clients that buzzer is locked
                for (ClientHandler other : clients) {
                    if (other != client && other.joined) {
                        other.send(Protocol.pack(
                            Protocol.MSG_BUZZ_LOCKED,
                            String.valueOf(qId),
                            client.playerName,
                            "0.00"
                        ));
                    }
                }

                // Start answer countdown watchdog
                final int qIdSnap = qId;
                activeTimerTask = timerPool.schedule(() -> handleAnswerTimeout(qIdSnap, client),
                    Protocol.ANSWER_TIMEOUT_SEC, TimeUnit.SECONDS);

            } else if (phase == RoundPhase.ANSWERING && buzzerWinner != null) {
                // Late arrival: compute exact millisecond lag behind winner
                double deltaMs = (arrivalNano - winnerBuzzNano) / 1_000_000.0;
                log("BUZZ-LOSS", String.format("Q%d %s arrived +%.2f ms AFTER %s (rejected by mutex)",
                    qId, client.playerName, deltaMs, buzzerWinner.playerName));

                client.send(Protocol.pack(
                    Protocol.MSG_BUZZ_LOCKED,
                    String.valueOf(qId),
                    buzzerWinner.playerName,
                    String.format("%.2f", deltaMs)
                ));
            }
        } finally {
            roundLock.unlock();
        }
    }

    private void handleAnswer(ClientHandler client, int qId, String rawOption) {
        roundLock.lock();
        try {
            if (phase != RoundPhase.ANSWERING || activeQuestion == null || activeQuestion.id != qId) {
                return;
            }
            if (client != buzzerWinner) {
                client.send(Protocol.pack(Protocol.MSG_ERROR, "You do not hold the buzzer lock."));
                return;
            }

            cancelTimer();
            String chosen = rawOption.trim().toUpperCase();
            boolean correct = activeQuestion.correctOption.equals(chosen);
            int delta = correct ? Protocol.POINTS_CORRECT : Protocol.POINTS_WRONG;
            client.score += delta;

            log("GRADED", String.format("Q%d | %s answered '%s' (correct='%s') -> %s (%+d pts, total=%d)",
                qId, client.playerName, chosen, activeQuestion.correctOption,
                correct ? "CORRECT" : "WRONG", delta, client.score));

            broadcast(Protocol.pack(
                Protocol.MSG_RESULT,
                String.valueOf(qId),
                client.playerName,
                chosen,
                activeQuestion.correctOption,
                String.valueOf(correct),
                String.valueOf(delta),
                activeQuestion.explanation
            ));

            broadcastScoreboard();
            finishRound();
        } finally {
            roundLock.unlock();
        }
    }

    private void handleBuzzTimeout(int qId) {
        roundLock.lock();
        try {
            if (phase == RoundPhase.BUZZING && activeQuestion != null && activeQuestion.id == qId) {
                log("TIMEOUT", "Q" + qId + " expired with no buzzes.");
                broadcast(Protocol.pack(
                    Protocol.MSG_RESULT,
                    String.valueOf(qId),
                    "NOBODY",
                    "-",
                    activeQuestion.correctOption,
                    "false",
                    "0",
                    activeQuestion.explanation
                ));
                broadcastScoreboard();
                finishRound();
            }
        } finally {
            roundLock.unlock();
        }
    }

    private void handleAnswerTimeout(int qId, ClientHandler expectedWinner) {
        roundLock.lock();
        try {
            if (phase == RoundPhase.ANSWERING && activeQuestion != null && activeQuestion.id == qId
                    && buzzerWinner == expectedWinner) {
                expectedWinner.score += Protocol.POINTS_WRONG;
                log("TIMEOUT", String.format("Q%d answer timeout by %s (%d pts)",
                    qId, expectedWinner.playerName, Protocol.POINTS_WRONG));

                broadcast(Protocol.pack(
                    Protocol.MSG_RESULT,
                    String.valueOf(qId),
                    expectedWinner.playerName,
                    "TIMEOUT",
                    activeQuestion.correctOption,
                    "false",
                    String.valueOf(Protocol.POINTS_WRONG),
                    activeQuestion.explanation
                ));
                broadcastScoreboard();
                finishRound();
            }
        } finally {
            roundLock.unlock();
        }
    }

    private void finishRound() {
        phase = (currentQuestionIndex + 1 >= questions.size()) ? RoundPhase.FINISHED : RoundPhase.IDLE;
        if (phase == RoundPhase.FINISHED) {
            concludeGame();
        } else if (!autoMode) {
            System.out.println("\n[HOST] Press ENTER to send Question " + (currentQuestionIndex + 2) + "/" + questions.size() + " (or type 'quit')...");
        }
        synchronized (roundDoneMonitor) {
            roundDoneMonitor.notifyAll();
        }
    }

    private void concludeGame() {
        phase = RoundPhase.FINISHED;
        List<ClientHandler> ranked = getRankedPlayers();
        String topName = ranked.isEmpty() ? "N/A" : ranked.get(0).playerName;
        int topScore = ranked.isEmpty() ? 0 : ranked.get(0).score;

        broadcast(Protocol.pack(Protocol.MSG_GAME_OVER, topName, String.valueOf(topScore)));
        printScoreboardToConsole();
        log("GAME-OVER", "Final Winner: " + topName + " (" + topScore + " pts)");
        synchronized (roundDoneMonitor) {
            roundDoneMonitor.notifyAll();
        }
    }

    private void cancelTimer() {
        if (activeTimerTask != null && !activeTimerTask.isDone()) {
            activeTimerTask.cancel(false);
        }
    }

    private List<ClientHandler> getRankedPlayers() {
        List<ClientHandler> list = new ArrayList<>();
        for (ClientHandler ch : clients) {
            if (ch.joined) list.add(ch);
        }
        list.sort(Comparator.comparingInt((ClientHandler c) -> c.score).reversed()
            .thenComparing(c -> c.playerName));
        return Collections.unmodifiableList(list);
    }

    private void broadcastScoreboard() {
        List<ClientHandler> ranked = getRankedPlayers();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ranked.size(); i++) {
            if (i > 0) sb.append(',');
            ClientHandler c = ranked.get(i);
            sb.append(c.playerName).append(':').append(c.score);
        }
        broadcast(Protocol.pack(Protocol.MSG_SCOREBOARD, sb.toString()));
        printScoreboardToConsole();
    }

    private void broadcastLobby() {
        List<String> names = new ArrayList<>();
        for (ClientHandler ch : clients) {
            if (ch.joined) names.add(ch.playerName + "(" + ch.usn + ")");
        }
        broadcast(Protocol.pack(Protocol.MSG_LOBBY, String.valueOf(names.size()), String.join(", ", names)));
    }

    private void printScoreboardToConsole() {
        List<ClientHandler> ranked = getRankedPlayers();
        System.out.println("\n+------------------- LIVE SCOREBOARD -------------------+");
        int rank = 1;
        for (ClientHandler c : ranked) {
            System.out.printf("| #%d  %-20s (%-10s) : %4d pts |%n", rank++, c.playerName, c.usn, c.score);
        }
        System.out.println("+-------------------------------------------------------+\n");
    }

    private void broadcast(String msg) {
        for (ClientHandler ch : clients) {
            if (ch.joined) {
                ch.send(msg);
            }
        }
    }

    /**
     * Per-Client Worker Thread executed inside the ExecutorService pool.
     */
    private class ClientHandler implements Runnable {
        private final Socket socket;
        private PrintWriter out;
        private BufferedReader in;
        private int playerId;
        private String playerName = "Guest";
        private String usn = "N/A";
        private volatile boolean joined = false;
        private volatile int score = 0;

        ClientHandler(Socket socket) {
            this.socket = socket;
        }

        void send(String msg) {
            if (out != null) {
                synchronized (out) {
                    out.println(msg);
                    out.flush();
                }
            }
        }

        @Override
        public void run() {
            String remoteAddr = socket.getRemoteSocketAddress().toString();
            try {
                in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);

                String line;
                while ((line = in.readLine()) != null) {
                    String[] parts = Protocol.unpack(line);
                    if (parts.length == 0) continue;
                    String cmd = parts[0];

                    switch (cmd) {
                        case Protocol.CMD_JOIN:
                            this.playerId = playerIdSeq.getAndIncrement();
                            this.playerName = parts.length > 1 && !parts[1].isEmpty() ? parts[1] : ("Player" + playerId);
                            this.usn = parts.length > 2 && !parts[2].isEmpty() ? parts[2] : "N/A";
                            this.joined = true;

                            log("JOIN", String.format("Player #%d '%s' (%s) connected from %s",
                                playerId, playerName, usn, remoteAddr));

                            send(Protocol.pack(
                                Protocol.MSG_WELCOME,
                                String.valueOf(playerId),
                                String.valueOf(System.currentTimeMillis()),
                                String.valueOf(questions.size())
                            ));
                            broadcastLobby();
                            break;

                        case Protocol.CMD_PING:
                            String clientTs = parts.length > 1 ? parts[1] : "0";
                            send(Protocol.pack(Protocol.MSG_PONG, clientTs, String.valueOf(System.currentTimeMillis())));
                            break;

                        case Protocol.CMD_BUZZ:
                            if (joined && parts.length > 1) {
                                int qId = Integer.parseInt(parts[1]);
                                handleBuzz(this, qId);
                            }
                            break;

                        case Protocol.CMD_ANSWER:
                            if (joined && parts.length > 2) {
                                int qId = Integer.parseInt(parts[1]);
                                handleAnswer(this, qId, parts[2]);
                            }
                            break;

                        case Protocol.CMD_QUIT:
                            return;

                        default:
                            send(Protocol.pack(Protocol.MSG_ERROR, "Unknown command: " + cmd));
                    }
                }
            } catch (Exception e) {
                log("DISCONNECT", playerName + " (" + remoteAddr + ") dropped: " + e.getMessage());
            } finally {
                clients.remove(this);
                try { socket.close(); } catch (IOException ignored) {}
                if (joined) {
                    log("LEAVE", playerName + " left the quiz.");
                    broadcastLobby();
                }
                // Release buzzer lock if winner disconnected mid-answer
                roundLock.lock();
                try {
                    if (phase == RoundPhase.ANSWERING && buzzerWinner == this && activeQuestion != null) {
                        cancelTimer();
                        broadcast(Protocol.pack(Protocol.MSG_INFO, playerName + " disconnected mid-answer. Moving on."));
                        finishRound();
                    }
                } finally {
                    roundLock.unlock();
                }
            }
        }
    }

    public static void main(String[] args) throws IOException {
        boolean auto = false;
        int minPlayers = 2;
        for (String arg : args) {
            if ("--auto".equalsIgnoreCase(arg)) {
                auto = true;
            } else if (arg.startsWith("--players=")) {
                minPlayers = Integer.parseInt(arg.substring("--players=".length()));
            }
        }
        new NetQuizServer(auto, minPlayers).start();
    }
}
