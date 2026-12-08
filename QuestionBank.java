import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * QuestionBank.java
 * Holds Computer Networks quiz questions for live classroom/viva demonstrations.
 */
public final class QuestionBank {

    public static class Question {
        public final int id;
        public final String prompt;
        public final String optA;
        public final String optB;
        public final String optC;
        public final String optD;
        public final String correctOption; // "A", "B", "C", or "D"
        public final String explanation;

        public Question(int id, String prompt, String optA, String optB, String optC, String optD,
                        String correctOption, String explanation) {
            this.id = id;
            this.prompt = prompt;
            this.optA = optA;
            this.optB = optB;
            this.optC = optC;
            this.optD = optD;
            this.correctOption = correctOption.toUpperCase();
            this.explanation = explanation;
        }
    }

    private QuestionBank() {}

    public static List<Question> loadQuestions() {
        List<Question> list = new ArrayList<>();

        list.add(new Question(
            1,
            "Which protocol does NetQuiz use for zero-configuration automatic LAN server discovery?",
            "TCP Unicast",
            "UDP Broadcast",
            "ICMP Echo",
            "ARP Request",
            "B",
            "UDP Broadcast (port 8888) reaches all hosts on the subnet without knowing the server IP beforehand."
        ));

        list.add(new Question(
            2,
            "Which transport-layer mechanism establishes a reliable TCP connection between client and server?",
            "2-Way Handshake",
            "3-Way Handshake (SYN, SYN-ACK, ACK)",
            "Stop-and-Wait ARQ",
            "DNS Recursive Lookup",
            "B",
            "TCP initiates connections using SYN, SYN-ACK, and ACK to synchronize sequence numbers."
        ));

        list.add(new Question(
            3,
            "In Java Socket programming, which class listens for incoming TCP client connections on a server?",
            "DatagramSocket",
            "MulticastSocket",
            "ServerSocket",
            "SocketChannelFactory",
            "C",
            "ServerSocket binds to a TCP port and blocks on accept() until a client connects."
        ));

        list.add(new Question(
            4,
            "Which HTTP status code indicates that a client sent too many requests (Rate Limiting)?",
            "403 Forbidden",
            "404 Not Found",
            "429 Too Many Requests",
            "503 Service Unavailable",
            "C",
            "HTTP 429 is returned when a user exceeds rate-limiting thresholds such as a Token Bucket cap."
        ));

        list.add(new Question(
            5,
            "What is the default well-known UDP/TCP port number used by DNS servers?",
            "21",
            "53",
            "80",
            "443",
            "B",
            "Port 53 is reserved for DNS queries (UDP) and zone transfers (TCP)."
        ));

        list.add(new Question(
            6,
            "Why must the NetQuiz server's buzzer handler be synchronized with a mutex lock?",
            "To encrypt UDP packets",
            "To prevent race conditions when multiple client threads buzz simultaneously",
            "To compress image payloads",
            "To bypass the router firewall",
            "B",
            "A mutex lock guarantees mutual exclusion so only the single earliest client thread claims the buzzer."
        ));

        list.add(new Question(
            7,
            "In Go-Back-N ARQ, if frame 3 of a window [2,3,4,5] is lost, what does the sender retransmit?",
            "Only frame 3",
            "Frames 3, 4, and 5",
            "Only frame 5",
            "Frames 0 to 5",
            "B",
            "Go-Back-N discards out-of-order frames after a loss, so the sender retransmits from frame 3 onward."
        ));

        return Collections.unmodifiableList(list);
    }
}
