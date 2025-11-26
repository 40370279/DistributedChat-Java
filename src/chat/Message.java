package chat;

import java.time.Instant;
import java.util.UUID;

// Core message structure for all P2P communication.
// Each message is immutable and carries a Lamport timestamp for ordering.
public class Message {

    // All message types used in the distributed protocol
    public enum Type {
        JOIN, WELCOME, CHAT, LEAVE, NICK, PEERS,
        HISTORY_REQ, HISTORY_RES, FILE_OFFER
    }

    // ==== Message fields (all final and immutable after construction) ====
    public final Type type;       // Message type
    public final String nodeId;   // UUID of sender node
    public final String nickname; // Sender nickname at time of send
    public final String messageId; // Unique per-message UUID
    public final String payload;   // Message content (chat text, peer list, etc.)
    public final long timestamp;   // Wall-clock timestamp (ms)
    public final long lamport;     // Lamport logical clock for ordering

    // Constructor used when creating a NEW message locally.
    public Message(Type type, String nodeId, String nickname, String payload, long lamport) {
        this.type = type;
        this.nodeId = nodeId;
        this.nickname = nickname;
        this.payload = payload;

        // Generate unique UUID + timestamp for outgoing messages
        this.messageId = UUID.randomUUID().toString();
        this.timestamp = Instant.now().toEpochMilli();
        this.lamport = lamport;
    }

    // Serialize to wire format:
    // type|nodeId|nickname|messageId|timestamp|lamport|payload
    public String serialize() {
        return String.join("|",
                type.name(),
                esc(nodeId),
                esc(nickname == null ? "" : nickname),
                esc(messageId),
                Long.toString(timestamp),
                Long.toString(lamport),
                esc(payload == null ? "" : payload)
        );
    }

    // Parse a received message from the wire format.
    // Uses reflection to restore messageId + timestamp so they match the sender.
    public static Message deserialize(String s) throws IllegalArgumentException {
        String[] parts = split(s);
        if (parts.length < 7) throw new IllegalArgumentException("Bad packet");

        Type t = Type.valueOf(parts[0]);
        String nodeId = unesc(parts[1]);
        String nick = unesc(parts[2]);
        String mid = unesc(parts[3]);
        long ts = Long.parseLong(parts[4]);
        long lc = Long.parseLong(parts[5]);
        String payload = unesc(parts[6]);

        // Create the message as if local (gets a fresh UUID + timestamp)
        Message m = new Message(t, nodeId, nick, payload, lc);

        // Overwrite messageId + timestamp with true values from sender
        try {
            var fId = Message.class.getDeclaredField("messageId");
            fId.setAccessible(true);
            fId.set(m, mid);

            var fTs = Message.class.getDeclaredField("timestamp");
            fTs.setAccessible(true);
            fTs.setLong(m, ts);
        } catch (Exception ignored) {}

        return m;
    }

    // Escape backslashes and separators for safe transmission
    private static String esc(String x){
        return x.replace("\\","\\\\").replace("|","\\|");
    }

    // Unescape fields on receive
    private static String unesc(String x){
        StringBuilder out = new StringBuilder();
        boolean esc = false;
        for (char c : x.toCharArray()) {
            if (esc) {
                out.append(c);
                esc = false;
            } else if (c == '\\') {
                esc = true;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    // Split by '|' while supporting escape sequences
    private static String[] split(String s){
        java.util.List<String> parts = new java.util.ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean esc = false;

        for (char c : s.toCharArray()) {
            if (esc) {
                cur.append(c);
                esc = false;
            } else if (c == '\\') {
                esc = true;
            } else if (c == '|') {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }

        parts.add(cur.toString());
        return parts.toArray(new String[0]);
    }
}
