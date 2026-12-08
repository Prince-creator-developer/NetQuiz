/**
 * Protocol.java
 * Defines the custom NETQUIZ/1.0 Application-Layer Protocol over UDP (Discovery)
 * and TCP (Reliable Quiz State, Mutex Buzzer Lock, and Scoreboard Synchronization).
 */
public final class Protocol {

    private Protocol() {}

    // Network Port Configuration
    public static final int UDP_DISCOVERY_PORT = 8888;
    public static final int TCP_SERVER_PORT = 9090;

    // UDP Broadcast Discovery Messages
    public static final String UDP_DISCOVER_REQ = "DISCOVER_NETQUIZ_SERVER";
    public static final String UDP_DISCOVER_RES_PREFIX = "NETQUIZ_SERVER_HERE";

    // Timing & Scoring Configuration
    public static final int QUESTION_BUZZ_TIMEOUT_SEC = 15;
    public static final int ANSWER_TIMEOUT_SEC = 10;
    public static final int POINTS_CORRECT = 10;
    public static final int POINTS_WRONG = -5;

    // Client -> Server Commands
    public static final String CMD_JOIN = "JOIN";       // JOIN|<name>|<usn>
    public static final String CMD_BUZZ = "BUZZ";       // BUZZ|<qId>|<clientTimeMs>
    public static final String CMD_ANSWER = "ANSWER";   // ANSWER|<qId>|<A|B|C|D>
    public static final String CMD_PING = "PING";       // PING|<clientTimeMs>
    public static final String CMD_QUIT = "QUIT";       // QUIT

    // Server -> Client Messages
    public static final String MSG_WELCOME = "WELCOME";         // WELCOME|<playerId>|<serverTimeMs>|<totalQ>
    public static final String MSG_LOBBY = "LOBBY";             // LOBBY|<count>|<playersCsv>
    public static final String MSG_QUESTION = "QUESTION";       // QUESTION|<qId>|<text>|<A>|<B>|<C>|<D>|<buzzSec>
    public static final String MSG_BUZZ_WON = "BUZZ_WON";       // BUZZ_WON|<qId>|<winner>|<elapsedMs>|<ansSec>
    public static final String MSG_BUZZ_LOCKED = "BUZZ_LOCKED"; // BUZZ_LOCKED|<qId>|<winner>|<deltaMs>
    public static final String MSG_RESULT = "RESULT";           // RESULT|<qId>|<winner>|<chosen>|<correct>|<isCorrect>|<delta>|<explanation>
    public static final String MSG_SCOREBOARD = "SCOREBOARD";   // SCOREBOARD|<name1:score1,name2:score2,...>
    public static final String MSG_GAME_OVER = "GAME_OVER";     // GAME_OVER|<topPlayer>|<topScore>
    public static final String MSG_PONG = "PONG";               // PONG|<clientTimeMs>|<serverTimeMs>
    public static final String MSG_INFO = "INFO";               // INFO|<message>
    public static final String MSG_ERROR = "ERROR";             // ERROR|<reason>

    public static String clean(String text) {
        if (text == null) return "";
        return text.replace("|", "/").replace("\n", " ").replace("\r", " ").trim();
    }

    public static String pack(String... fields) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < fields.length; i++) {
            if (i > 0) sb.append('|');
            sb.append(clean(fields[i]));
        }
        return sb.toString();
    }

    public static String[] unpack(String line) {
        if (line == null) return new String[0];
        return line.split("\\|", -1);
    }
}
