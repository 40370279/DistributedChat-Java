package chat;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.UUID;

public class ChatNode {

    public static void main(String[] args) throws Exception {

        // Expect 1 argument (<port>) or 3 (<port> <join-ip> <join-port>)
        if (args.length != 1 && args.length != 3) {
            System.out.println("Usage: java chat.ChatNode <port> [join-ip] [join-port]");
            return;
        }

        int port = Integer.parseInt(args[0]);

        // Unique node identity + friendly nickname
        String nodeId = UUID.randomUUID().toString();
        String nickname = "user-" + nodeId.substring(0, 6);

        // Core distributed components
        MessageHandler handler = new MessageHandler(nodeId, nickname, port);
        NetworkManager net = new NetworkManager(port, handler);
        FileServer fileServer = new FileServer(port + 1000);   // TCP file-transfer port

        handler.attachNetwork(net);
        handler.attachFileServer(fileServer);

        // Load previous history before any networking occurs
        handler.loadPersisted();

        // Render whatever persisted history exists
        handler.redraw();

        // Start timers (failure detection, anti-entropy, robot tick, etc.)
        handler.startMaintenance();

        // Start optional external HTTP interface for POSTing messages
        int externalPort = port + 2000;
        try {
            ExternalHttpInterface.start(handler, externalPort);
        } catch (Exception e) {
            System.err.println("[external] failed to start HTTP interface on port "
                    + externalPort + ": " + e.getMessage());
        }

        // Clean shutdown: tell peers we're leaving + close sockets
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                handler.sendLeave();
                net.close();
                fileServer.stop();
                System.out.println("\n[info] Node shutdown complete.");
            } catch (Exception e) { /* ignore */ }
        }));

        // Begin UDP + multicast networking + TCP files
        net.startReceiver();
        net.startMulticast();
        fileServer.start();

        // Optional join
        if (args.length == 3) {
            String joinIp = args[1];
            int joinPort = Integer.parseInt(args[2]);
            handler.addPeer(joinIp, joinPort);
            handler.sendJoin(joinIp, joinPort);
            handler.requestHistory(joinIp, joinPort);
        } else {
            System.out.println("[info] Started as seed node on port " + port);
        }

        // Basic startup info
        System.out.println("[info] Node ID: " + nodeId);
        System.out.println("[info] Nickname: " + nickname);
        System.out.println("[info] Type /peers, /id, /nick <name>, /room [name], /robot on|off [ms],");
        System.out.println("       /drop send|recv <0-100>, /offer <file>, /fetch <ip> <port> <file>,");
        System.out.println("       /search <keyword>, /resync, /clear, /redraw, /stats, /quit");
        System.out.println("[info] External HTTP interface (POST): http://localhost:"
                + externalPort + "/message   body: text=...");
        System.out.println();

        // CLI input loop
        BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
        String line;

        while ((line = br.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;

            try {
                // Quit node
                if (line.equalsIgnoreCase("/quit")) {
                    handler.sendLeave();
                    net.close();
                    fileServer.stop();
                    System.out.println("[info] Bye!");
                    break;

                // Show peers
                } else if (line.equalsIgnoreCase("/peers")) {
                    handler.printPeers();

                // Show node ID
                } else if (line.equalsIgnoreCase("/id")) {
                    System.out.println("[id] " + nodeId);

                // Nickname change
                } else if (line.toLowerCase().startsWith("/nick ")) {
                    String newNick = line.substring(6).trim();
                    if (!newNick.isEmpty()) {
                        handler.setNickname(newNick);
                        handler.announceNickChange();
                    } else {
                        System.out.println("[usage] /nick <name>");
                    }

                // Room switch
                } else if (line.toLowerCase().startsWith("/room")) {
                    String[] parts = line.split("\\s+", 2);
                    String room = (parts.length == 2) ? parts[1] : "main";
                    handler.setCurrentRoom(room);

                // Robot on/off
                } else if (line.toLowerCase().startsWith("/robot")) {
                    handler.handleRobotCommand(line);

                // Packet drop simulation
                } else if (line.toLowerCase().startsWith("/drop")) {
                    handler.handleDropCommand(line);

                // Offer a file to the network
                } else if (line.toLowerCase().startsWith("/offer")) {
                    String[] parts = line.split("\\s+", 2);
                    if (parts.length == 2) {
                        handler.offerFile(parts[1]);
                    } else {
                        System.out.println("[usage] /offer <file>");
                    }

                // Fetch a file from a peer: /fetch <ip> <port> <file>
                } else if (line.toLowerCase().startsWith("/fetch")) {
                    String[] parts = line.split("\\s+");
                    if (parts.length == 4) {
                        String host = parts[1];
                        int fport = Integer.parseInt(parts[2]);
                        String filename = parts[3];

                        File destDir = new File("downloads");
                        destDir.mkdirs();
                        File dest = new File(destDir, filename);

                        try {
                            FileClient.fetch(host, fport, filename, dest);
                        } catch (Exception e) {
                            System.err.println("[file] fetch failed: " + e.getMessage());
                        }
                    } else {
                        System.out.println("[usage] /fetch <ip> <port> <file>");
                    }

                // Request anti-entropy resync: /resync [ip port]
                } else if (line.toLowerCase().startsWith("/resync")) {
                    handler.handleResync(line);

                // Clear local history (can rebuild via /resync)
                } else if (line.equalsIgnoreCase("/clear")) {
                    handler.clearHistory();

                // Redraw from local history
                } else if (line.equalsIgnoreCase("/redraw")) {
                    handler.redraw();

                // Keyword search in current room
                } else if (line.toLowerCase().startsWith("/search")) {
                    String[] parts = line.split("\\s+", 2);
                    if (parts.length == 2) {
                        handler.search(parts[1]);
                    } else {
                        System.out.println("[search] usage: /search <keyword>");
                    }

                // Node statistics
                } else if (line.equalsIgnoreCase("/stats")) {
                    handler.printStats();

                // Default: broadcast chat
                } else {
                    handler.broadcastChat(line);
                }

            } catch (Exception e) {
                System.err.println("[error] " + e.getMessage());
            }
        }
    }
}
