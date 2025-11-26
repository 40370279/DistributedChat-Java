package chat;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

// Core distributed-logic middleware.
// Owns Lamport ordering, history, peers, anti-entropy, multicast, file offers, etc.
public class MessageHandler {

    private final String nodeId;
    private String nickname;
    private final int localPort;

    private NetworkManager net;
    private FileServer fileServer;

    // Known peers + dedup + history
    private final Map<String, Peer> peers =
            new ConcurrentHashMap<>();
    private final Set<String> dedupe =
            Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final List<Message> history =
            Collections.synchronizedList(new ArrayList<>());

    // Lamport logical time
    private long lamport = 0;

    // Robot + room
    private Timer robotTimer;
    private volatile String currentRoom = "main";

    // Network name for multicast discovery
    private static final String NETWORK_NAME = "default";

    // Peer liveness tracking
    private final Map<String, Long> lastSeen =
            new ConcurrentHashMap<>();
    private Timer maintenanceTimer;

    // History chunk size for HISTORY_RES
    private static final int HISTORY_CHUNK_BYTES = 4000;

    // Buffered display for incremental redraw
    private final Deque<Message> displayBuffer = new ArrayDeque<>();
    private Timer redrawTimer;

    // Persistence store
    private final File store;

    // Malformed-packet metrics
    private int malformedCount = 0;
    private long lastMalformedLogMs = 0;

    // Lifetime + repair metrics (for /stats)
    private final long startTimeMs = System.currentTimeMillis();
    private long repairedMessages = 0;
    private long lastHistoryRepairMs = 0;

    public MessageHandler(String nodeId, String nickname, int localPort) {
        this.nodeId = nodeId;
        this.nickname = nickname;
        this.localPort = localPort;
        this.store = new File("data/history-" + localPort + ".log").getAbsoluteFile();
    }

    public void attachNetwork(NetworkManager net) {
        this.net = net;
    }

    public void attachFileServer(FileServer fs) {
        this.fileServer = fs;
    }

    // Snapshot history in deterministic Lamport order
    public List<Message> snapshotHistoryOrdered() {
        List<Message> copy;
        synchronized (history) {
            copy = new ArrayList<>(history);
        }
        copy.sort(Comparator
                .comparingLong((Message m) -> m.lamport)
                .thenComparing(m -> m.nodeId)
                .thenComparing(m -> m.messageId));
        return copy;
    }

    // Snapshot known peers
    public Collection<Peer> snapshotPeers() {
        return new ArrayList<>(peers.values());
    }

    // Load persisted history from disk (idempotent)
    public void loadPersisted() {
        if (!store.exists()) return;

        int loaded = 0;
        try (BufferedReader br = new BufferedReader(new FileReader(store))) {
            String line;
            while ((line = br.readLine()) != null) {
                try {
                    Message m = Message.deserialize(line.trim());
                    if (m.type == Message.Type.CHAT && dedupe.add(m.messageId)) {
                        history.add(m);
                        lamport = Math.max(lamport, m.lamport);
                        loaded++;
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            System.err.println("[persist] failed: " + e.getMessage());
        }

        if (loaded > 0) {
            System.out.println("[persist] loaded " + loaded +
                    " messages from " + store.getAbsolutePath());
        }
    }

    // Append a single chat message to local log.
    private void persist(Message m) {
        if (m.type != Message.Type.CHAT) return;
        try (FileWriter fw = new FileWriter(store, true)) {
            fw.write(m.serialize());
            fw.write("\n");
        } catch (Exception e) {
            System.err.println("[persist] write failed: " + e.getMessage());
        }
    }

    // Start background maintenance:
    // - Peer timeouts.
    // - Anti-entropy HISTORY_REQ to a random peer.
    public void startMaintenance() {
        maintenanceTimer = new Timer(true);
        maintenanceTimer.scheduleAtFixedRate(new TimerTask() {
            @Override
            public void run() {
                long now = System.currentTimeMillis();

                // Timeout peers
                for (Iterator<Map.Entry<String, Peer>> it = peers.entrySet().iterator();
                     it.hasNext(); ) {
                    var entry = it.next();
                    Long seen = lastSeen.get(entry.getKey());
                    if (seen != null && now - seen > 15000) {
                        System.out.println("[timeout] removed " + entry.getKey());
                        it.remove();
                    }
                }

                // Anti-entropy: ask one random peer for history
                if (!peers.isEmpty()) {
                    var list = new ArrayList<>(peers.values());
                    Peer p = list.get(new Random().nextInt(list.size()));
                    requestHistory(p.ip, p.port);
                }
            }
        }, 10000, 10000); // 10s
    }

    public void setNickname(String newNick) {
        nickname = newNick;
        System.out.println("[info] Nickname set to " + newNick);
    }

    // Room switching (affects filters for display, search, etc.)
    public synchronized void setCurrentRoom(String room) {
        if (room == null || room.isBlank()) room = "main";
        currentRoom = room.trim();
        System.out.println("[room] switched to: " + currentRoom);
        scheduleRedrawSoon();
    }

    public String getCurrentRoom() {
        return currentRoom;
    }

    // Add peer to map (ignoring self-loop)
    public void addPeer(String ip, int port) {
        if (ip.equals("127.0.0.1") && port == localPort) return;
        peers.put(ip + ":" + port, new Peer(ip, port));
    }

    // Print peers and last-seen info
    public void printPeers() {
        System.out.println("[peers] " + peers.size());
        for (Peer p : peers.values()) {
            String key = p.ip + ":" + p.port;
            Long t = lastSeen.get(key);
            String ago = (t == null)
                    ? "never"
                    : ((System.currentTimeMillis() - t) / 1000) + "s ago";
            System.out.println(" - " + key + " (last " + ago + ")");
        }
    }

    // Human-readable node stats for CLI /stats
    public void printStats() {
        long now = System.currentTimeMillis();
        long uptimeSec = (now - startTimeMs) / 1000;

        int peerCount = peers.size();
        int totalMessages;
        synchronized (history) {
            totalMessages = history.size();
        }

        int roomMessages = 0;
        for (Message m : snapshotHistoryOrdered()) {
            if (m.type != Message.Type.CHAT) continue;
            if (!isInCurrentRoom(m)) continue;
            roomMessages++;
        }

        int sendDrop = (net != null) ? net.getDropSendPct() : 0;
        int recvDrop = (net != null) ? net.getDropRecvPct() : 0;
        String robotStatus = (robotTimer != null) ? "on" : "off";

        String lastRepairStr = (lastHistoryRepairMs == 0)
                ? "never"
                : ((now - lastHistoryRepairMs) / 1000) + "s ago";

        System.out.println("===== node statistics =====");
        System.out.println("nickname       : " + nickname);
        System.out.println("nodeId         : " + nodeId);
        System.out.println("listen port    : " + localPort);
        System.out.println("uptime         : " + uptimeSec + "s");
        System.out.println("current room   : " + currentRoom);
        System.out.println("peers          : " + peerCount);
        System.out.println("messages       : total=" + totalMessages +
                ", current-room=" + roomMessages);
        System.out.println("lamport clock  : " + lamport);
        System.out.println("robot          : " + robotStatus);
        System.out.println("packet drop    : send=" + sendDrop + "%, recv=" + recvDrop + "%");
        System.out.println("history repair : repaired=" + repairedMessages +
                ", last=" + lastRepairStr);
        System.out.println("malformed pkts : " + malformedCount);
        System.out.println("===========================");
    }

    // Lamport tick for outgoing message
    private long tickSend() {
        lamport++;
        return lamport;
    }

    // Lamport update on incoming message
    private void tickRecv(long incoming) {
        lamport = Math.max(lamport, incoming) + 1;
    }

    // Broadcast a chat message in the current room (room tag added).
    public void broadcastChat(String text) {
        String payload = "[room:" + currentRoom + "] " + text;
        Message m = new Message(Message.Type.CHAT, nodeId, nickname, payload, tickSend());
        deliverLocal(m);
        flood(m);
    }

    // Send JOIN to a specific peer and then flood it.
    public void sendJoin(String ip, int port) {
        Message join = new Message(
                Message.Type.JOIN,
                nodeId,
                nickname,
                Integer.toString(localPort),
                tickSend());
        net.send(join.serialize(), ip, port);
        flood(join);
    }

    // Announce nickname change across network.
    public void announceNickChange() {
        Message m = new Message(Message.Type.NICK, nodeId, nickname, nickname, tickSend());
        flood(m);
    }

    // Broadcast LEAVE message to network.
    public void sendLeave() {
        Message m = new Message(
                Message.Type.LEAVE,
                nodeId,
                nickname,
                "leaving",
                tickSend());
        flood(m);
    }

    // Request full history from a particular peer.
    public void requestHistory(String ip, int port) {
        Message m = new Message(
                Message.Type.HISTORY_REQ,
                nodeId,
                nickname,
                "please",
                tickSend());
        net.send(m.serialize(), ip, port);
    }

    // /resync command handler: either specific peer or any known peer.
    public void handleResync(String line) {
        var parts = line.split("\\s+");
        if (parts.length == 3) {
            requestHistory(parts[1], Integer.parseInt(parts[2]));
            return;
        }
        for (Peer p : peers.values()) {
            requestHistory(p.ip, p.port);
            return;
        }
        System.out.println("[resync] no peers");
    }

    // Clear full local history and dedupe state.
    public void clearHistory() {
        history.clear();
        dedupe.clear();
        repairedMessages = 0;
        lastHistoryRepairMs = 0;
        System.out.println("[info] history cleared");
    }

    // Room filter check for a message.
    private boolean isInCurrentRoom(Message m) {
        if (m.payload == null) return currentRoom.equals("main");
        if (m.payload.startsWith("[room:")) {
            int end = m.payload.indexOf(']');
            if (end > 6) {
                return m.payload.substring(6, end).equals(currentRoom);
            }
        }
        return currentRoom.equals("main");
    }

    // Strip [room:..] prefix from payload for display/search.
    private String stripRoomPrefix(String p) {
        if (p == null) return "";
        if (p.startsWith("[room:")) {
            int end = p.indexOf(']');
            if (end + 2 < p.length()) return p.substring(end + 2);
        }
        return p;
    }

    // Console redraw of current room history in Lamport order.
    public void redraw() {
        List<Message> ordered = snapshotHistoryOrdered();
        System.out.println("----- chat (room: " + currentRoom + ") -----");
        for (Message m : ordered) {
            if (m.type != Message.Type.CHAT) continue;
            if (!isInCurrentRoom(m)) continue;

            String nick = (m.nickname == null || m.nickname.isEmpty())
                    ? m.nodeId
                    : m.nickname;
            System.out.println("[" + nick + "] " + stripRoomPrefix(m.payload));
        }
        System.out.println("--------------------------");
    }

    // Coalesce multiple events into a delayed redraw.
    private void scheduleRedrawSoon() {
        if (redrawTimer != null) redrawTimer.cancel();
        redrawTimer = new Timer(true);
        redrawTimer.schedule(new TimerTask() {
            @Override
            public void run() {
                redraw();
                displayBuffer.clear();
            }
        }, 300);
    }

    // Keyword search within current room (CLI).
    public void search(String query) {
        if (query == null || query.isBlank()) {
            System.out.println("[search] usage: /search <keyword>");
            return;
        }
        String q = query.toLowerCase();
        List<Message> ordered = snapshotHistoryOrdered();

        System.out.println("[search] in room '" + currentRoom + "' for: \"" + query + "\"");
        int count = 0;

        for (Message m : ordered) {
            if (m.type != Message.Type.CHAT) continue;
            if (!isInCurrentRoom(m)) continue;

            String nick = (m.nickname == null || m.nickname.isEmpty())
                    ? m.nodeId
                    : m.nickname;
            String text = stripRoomPrefix(m.payload).toLowerCase();
            if ((nick + " " + text).toLowerCase().contains(q)) {
                System.out.println(" - [" + nick + "] " + stripRoomPrefix(m.payload));
                count++;
            }
        }

        if (count == 0) System.out.println("[search] no matches.");
        else System.out.println("[search] " + count + " matches.");
    }

    // Robot command handler: /robot on [ms] | /robot off
    public void handleRobotCommand(String line) {
        String[] parts = line.split("\\s+");
        if (parts.length >= 2 && parts[1].equalsIgnoreCase("on")) {
            long period = parts.length >= 3 ? Long.parseLong(parts[2]) : 1500;
            if (robotTimer != null) robotTimer.cancel();
            robotTimer = new Timer(true);
            robotTimer.scheduleAtFixedRate(new TimerTask() {
                @Override
                public void run() {
                    broadcastChat("robot says hi @ " + System.currentTimeMillis());
                }
            }, 0, period);
            System.out.println("[robot] on (" + period + "ms)");
        } else if (parts.length >= 2 && parts[1].equalsIgnoreCase("off")) {
            if (robotTimer != null) robotTimer.cancel();
            robotTimer = null;
            System.out.println("[robot] off");
        } else {
            System.out.println("[usage] /robot on [ms] | /robot off");
        }
    }

    // Handle /drop send|recv <0-100> (packet loss simulation).
    public void handleDropCommand(String line) {
        String[] parts = line.split("\\s+");
        if (parts.length >= 3 && parts[1].equalsIgnoreCase("send")) {
            int pct = Integer.parseInt(parts[2]);
            net.setDropSendPct(pct);
            System.out.println("[drop] send=" + pct + "%");
        } else if (parts.length >= 3 && parts[1].equalsIgnoreCase("recv")) {
            int pct = Integer.parseInt(parts[2]);
            net.setDropRecvPct(pct);
            System.out.println("[drop] recv=" + pct + "%");
        } else {
            System.out.println("[usage] /drop send|recv <0-100>");
        }
    }

    // File offering: copy to sandbox root and flood FILE_OFFER.
    public void offerFile(String path) {
        try {
            File src = new File(path);
            if (!src.exists()) {
                System.out.println("[file] not found");
                return;
            }

            File root = fileServer.getRoot();
            root.mkdirs();
            File dest = new File(root, src.getName());
            Files.copy(src.toPath(), dest.toPath(),
                    StandardCopyOption.REPLACE_EXISTING);

            Message offer = new Message(
                    Message.Type.FILE_OFFER,
                    nodeId,
                    nickname,
                    src.getName(),
                    tickSend());
            flood(offer);

            System.out.println("[file] offered: " + src.getName());
        } catch (Exception e) {
            System.out.println("[file] offer failed: " + e.getMessage());
        }
    }

    // Handle an incoming UDP packet from NetworkManager.
    public void handlePacket(String payload, String fromIp, int fromPort) {
        try {
            Message m = Message.deserialize(payload);
            tickRecv(m.lamport);

            // Deduplicate by messageId
            if (!dedupe.add(m.messageId)) return;

            // Track peer + last-seen
            addPeer(fromIp, fromPort);
            lastSeen.put(fromIp + ":" + fromPort, System.currentTimeMillis());

            // Dispatch by message type
            switch (m.type) {
                case JOIN -> handleJoin(m, fromIp, fromPort);
                case WELCOME -> handleWelcome(m);
                case CHAT -> handleChat(m);
                case LEAVE -> handleLeave(m, fromIp, fromPort);
                case NICK -> handleNick(m);
                case PEERS -> handlePeers(m);
                case HISTORY_REQ -> handleHistoryReq(fromIp, fromPort);
                case HISTORY_RES -> handleHistoryRes(m);
                case FILE_OFFER -> handleFileOffer(m, fromIp, fromPort);
            }

            // Re-flood to all peers except the origin
            floodExcept(m, fromIp, fromPort);

        } catch (Exception e) {
            // Malformed packet handling (throttled logging)
            malformedCount++;
            long now = System.currentTimeMillis();
            boolean milestone = malformedCount % 20 == 1;
            boolean timeElapsed = now - lastMalformedLogMs > 5000;

            if (milestone || timeElapsed) {
                System.err.println("[warn] Malformed packet (total " + malformedCount + ")");
                lastMalformedLogMs = now;
            }
        }
    }

    // Handle JOIN and reply with WELCOME + PEERS.
    private void handleJoin(Message m, String ip, int port) {
        addPeer(ip, port);
        lastSeen.put(ip + ":" + port, System.currentTimeMillis());
        Message welcome = new Message(
                Message.Type.WELCOME,
                nodeId,
                nickname,
                Integer.toString(localPort),
                tickSend());
        net.send(welcome.serialize(), ip, port);
        sendPeers(ip, port);
        System.out.println("[join] " + m.nickname + " joined (" + ip + ":" + port + ")");
    }

    private void handleWelcome(Message m) {
        System.out.println("[welcome] Connected to " + m.nickname);
    }

    // Add chat to history, persist it, and schedule redraw.
    private void handleChat(Message m) {
        history.add(m);
        persist(m);
        displayBuffer.add(m);
        scheduleRedrawSoon();
    }

    private void handleLeave(Message m, String ip, int port) {
        peers.remove(ip + ":" + port);
        System.out.println("[leave] " + m.nickname + " left");
    }

    private void handleNick(Message m) {
        System.out.println("[nick] " + m.nodeId + " changed nickname to " + m.payload);
    }

    // Parse PEERS payload and add each discovered peer.
    private void handlePeers(Message m) {
        for (String entry : m.payload.split(",")) {
            String[] parts = entry.split(":");
            if (parts.length == 2) {
                try {
                    addPeer(parts[0], Integer.parseInt(parts[1]));
                } catch (Exception ignored) {}
            }
        }
    }

    // Send PEERS message listing all known peers.
    private void sendPeers(String ip, int port) {
        StringBuilder sb = new StringBuilder();
        for (Peer p : peers.values()) {
            if (sb.length() > 0) sb.append(",");
            sb.append(p.ip).append(":").append(p.port);
        }
        Message m = new Message(
                Message.Type.PEERS,
                nodeId,
                nickname,
                sb.toString(),
                tickSend());
        net.send(m.serialize(), ip, port);
    }

    // Respond to HISTORY_REQ by sending HISTORY_RES chunks.
    private void handleHistoryReq(String ip, int port) {
        List<String> chatLines = new ArrayList<>();

        synchronized (history) {
            history.sort(Comparator
                    .comparingLong((Message mm) -> mm.lamport)
                    .thenComparing(mm -> mm.nodeId)
                    .thenComparing(mm -> mm.messageId));

            for (Message m : history) {
                if (m.type == Message.Type.CHAT) {
                    chatLines.add(m.serialize());
                }
            }
        }

        int chunks = 0;
        StringBuilder sb = new StringBuilder();

        for (String line : chatLines) {
            String add = line + "\n";
            if (sb.length() + add.length() > HISTORY_CHUNK_BYTES) {
                Message res = new Message(
                        Message.Type.HISTORY_RES,
                        nodeId,
                        nickname,
                        sb.toString(),
                        tickSend());
                net.send(res.serialize(), ip, port);
                chunks++;
                sb.setLength(0);
            }
            sb.append(add);
        }

        if (sb.length() > 0) {
            Message res = new Message(
                    Message.Type.HISTORY_RES,
                    nodeId,
                    nickname,
                    sb.toString(),
                    tickSend());
            net.send(res.serialize(), ip, port);
            chunks++;
        }

        // Quiet to avoid spam
        // System.out.println("[history] sent " + chatLines.size() + " messages in " + chunks + " chunk(s)");
    }

    // Merge HISTORY_RES payload into local history (dedup + persist).
    private void handleHistoryRes(Message m) {
        int added = 0;
        for (String line : m.payload.split("\n")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            try {
                Message cm = Message.deserialize(line);
                if (dedupe.add(cm.messageId)) {
                    history.add(cm);
                    persist(cm);
                    added++;
                }
            } catch (Exception ignored) {}
        }

        if (added > 0) {
            repairedMessages += added;
            lastHistoryRepairMs = System.currentTimeMillis();
            System.out.println("[history] received " + added + " messages");
            scheduleRedrawSoon();
        }
    }

    // Announce file offer to user; actual fetch is user-initiated via /fetch.
    private void handleFileOffer(Message m, String ip, int port) {
        System.out.println("[file] offer from " + ip + ":" + port + " -> " + m.payload +
                " (use /fetch " + ip + " " + port + " " + m.payload + ")");
    }

    // Apply a locally-created message to this node's state.
    private void deliverLocal(Message m) {
        dedupe.add(m.messageId);
        history.add(m);
        persist(m);
        displayBuffer.add(m);
        scheduleRedrawSoon();
    }

    // Flood to all known peers.
    private void flood(Message m) {
        String ser = m.serialize();
        for (Peer p : peers.values()) {
            net.send(ser, p.ip, p.port);
        }
    }

    // Flood to all peers except the one we received from.
    private void floodExcept(Message m, String skipIp, int skipPort) {
        String ser = m.serialize();
        for (Peer p : peers.values()) {
            if (p.ip.equals(skipIp) && p.port == skipPort) continue;
            net.send(ser, p.ip, p.port);
        }
    }

    // Build BEACON payload for multicast discovery.
    public String makeBeacon() {
        return "BEACON|" + NETWORK_NAME + "|" + detectLocalIp() + "|" + localPort;
    }

    // Handle incoming multicast BEACONs for auto-discovery.
    public void handleMulticast(String message, String fromIp) {
        try {
            if (!message.startsWith("BEACON|")) return;
            String[] parts = message.split("\\|");
            if (parts.length < 4) return;

            String netName = parts[1];
            String ip = parts[2];
            int port = Integer.parseInt(parts[3]);

            if (!NETWORK_NAME.equals(netName)) return;
            if (ip.equals("127.0.0.1") && port == localPort) return;

            addPeer(ip, port);
            lastSeen.put(ip + ":" + port, System.currentTimeMillis());

        } catch (Exception ignored) {}
    }

    // Best-effort local IP detection for BEACON.
    private String detectLocalIp() {
        try {
            return java.net.InetAddress.getLocalHost().getHostAddress();
        } catch (Exception e) {
            return "127.0.0.1";
        }
    }

    // Build a human-readable stats summary for the GUI
public String buildStatsSummary() {
    long now = System.currentTimeMillis();
    long uptimeSec = (now - startTimeMs) / 1000;

    int peerCount = peers.size();
    int totalMessages;
    synchronized (history) {
        totalMessages = history.size();
    }

    // Messages in current room
    int roomMessages = 0;
    for (Message m : snapshotHistoryOrdered()) {
        if (m.type != Message.Type.CHAT) continue;
        if (isInCurrentRoom(m)) roomMessages++;
    }

    int sendDrop = (net != null) ? net.getDropSendPct() : 0;
    int recvDrop = (net != null) ? net.getDropRecvPct() : 0;

    String lastRepairStr = (lastHistoryRepairMs == 0)
            ? "never"
            : ((now - lastHistoryRepairMs) / 1000) + "s ago";

        return ""
            + "Nickname: " + nickname + "\n"
            + "Node ID: " + nodeId + "\n"
            + "Listen Port: " + localPort + "\n"
            + "Uptime: " + uptimeSec + "s\n"
            + "Current Room: " + currentRoom + "\n"
            + "Peers: " + peerCount + "\n"
            + "Messages: total=" + totalMessages
            + ", current-room=" + roomMessages + "\n"
            + "Lamport Clock: " + lamport + "\n"
            + "Robot: " + ((robotTimer != null) ? "on" : "off") + "\n"
            + "Packet Drop: send=" + sendDrop + "%, recv=" + recvDrop + "%\n"
            + "History Repair: repaired=" + repairedMessages
            + ", last=" + lastRepairStr + "\n"
            + "Malformed Packets: " + malformedCount;
    }

}

