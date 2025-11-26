package chat;

import javax.swing.*;
import java.util.UUID;

public class ChatGuiNode {

    public static void main(String[] args) throws Exception {
        // Expect either:
        //   1 arg  => <port>
        //   3 args => <port> <join-ip> <join-port>
        if (args.length != 1 && args.length != 3) {
            System.out.println("Usage: java chat.ChatGuiNode <port> [join-ip] [join-port]");
            return;
        }

        // Local UDP port for this node
        int port = Integer.parseInt(args[0]);

        // Generate unique node ID + default nickname
        String nodeId = UUID.randomUUID().toString();
        String nickname = "user-" + nodeId.substring(0, 6);

        // Core distributed components
        MessageHandler handler = new MessageHandler(nodeId, nickname, port);
        NetworkManager net = new NetworkManager(port, handler);
        FileServer fileServer = new FileServer(port + 1000); // TCP file channel

        // Attach subsystems
        handler.attachNetwork(net);
        handler.attachFileServer(fileServer);

        // Load persisted history + start timers (anti-entropy, failure detection, etc.)
        handler.loadPersisted();
        handler.startMaintenance();

        // Begin networking services
        net.startReceiver();   // UDP receiver thread
        net.startMulticast();  // BEACON discovery
        fileServer.start();    // TCP file server

        // Optional: join an existing peer
        if (args.length == 3) {
            String joinIp = args[1];
            int joinPort = Integer.parseInt(args[2]);

            handler.addPeer(joinIp, joinPort);
            handler.sendJoin(joinIp, joinPort);
            handler.requestHistory(joinIp, joinPort);
        }

        // Launch GUI on Swing event thread
        SwingUtilities.invokeLater(() -> new ChatWindow(handler, nickname, port));

        // Graceful shutdown: notify peers & close sockets
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                handler.sendLeave();
                net.close();
                fileServer.stop();
            } catch (Exception ignored) {}
        }));
    }
}
