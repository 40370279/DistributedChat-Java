package chat;

// Represents a known peer in the P2P network.
// Identified primarily by (ip, port). Nickname/nodeId may be learned later.
public class Peer {
    public final String ip;
    public final int port;

    // Optional metadata updated when messages are received
    public String nodeId;
    public String nickname;

    public Peer(String ip, int port) {
        this.ip = ip;
        this.port = port;
    }

    @Override
    public String toString() {
        return String.format("%s:%d (%s, %s)",
                ip,
                port,
                nickname == null ? "?" : nickname,
                nodeId == null ? "?" : nodeId);
    }

    // Hash and equality are based solely on (ip, port)
    @Override
    public int hashCode() {
        return (ip + ":" + port).hashCode();
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof Peer)) return false;
        Peer p = (Peer) o;
        return this.ip.equals(p.ip) && this.port == p.port;
    }
}
