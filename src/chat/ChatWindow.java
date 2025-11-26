package chat;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.util.Collection;
import java.util.List;

// Swing GUI window for the distributed chat.
// Displays messages, peers, room info, and exposes key commands via buttons.
public class ChatWindow extends JFrame {
    // Link to the core distributed logic
    private final MessageHandler handler;
    private final String initialNickname;
    private final int localPort;

    private String currentNickname;  // GUI-side tracking only

    // Models + lists for messages and peers
    private final DefaultListModel<String> messageModel = new DefaultListModel<>();
    private final JList<String> messageList = new JList<>(messageModel);

    private final DefaultListModel<String> peerModel = new DefaultListModel<>();
    private final JList<String> peerList = new JList<>(peerModel);

    // Info labels at the top of the window
    private final JLabel nodeLabel = new JLabel();
    private final JLabel roomLabel = new JLabel();
    private final JLabel statusLabel = new JLabel("Starting…");

    // Whether robot mode is toggled on from the GUI
    private boolean robotOn = false;

    public ChatWindow(MessageHandler handler, String nickname, int localPort) {
        this.handler = handler;
        this.initialNickname = nickname;
        this.currentNickname = nickname;
        this.localPort = localPort;

        // Basic window properties
        setTitle("Distributed Chat - GUI");
        setMinimumSize(new Dimension(720, 450));
        setSize(860, 520);
        setLocationRelativeTo(null); // centre window

        // ===== Root container =====
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        setContentPane(root);

        // ===== Top info bar =====
        JPanel infoBar = new JPanel(new BorderLayout());
        nodeLabel.setFont(new Font("SansSerif", Font.BOLD, 13));
        roomLabel.setFont(new Font("SansSerif", Font.PLAIN, 12));
        statusLabel.setFont(new Font("SansSerif", Font.PLAIN, 11));
        statusLabel.setHorizontalAlignment(SwingConstants.RIGHT);

        infoBar.add(nodeLabel, BorderLayout.WEST);
        infoBar.add(roomLabel, BorderLayout.CENTER);
        infoBar.add(statusLabel, BorderLayout.EAST);

        // ===== Control button bar =====
        JPanel controlBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));

        JButton nickBtn   = new JButton("Nickname");
        JButton roomBtn   = new JButton("Room");
        JButton searchBtn = new JButton("Search");
        JButton robotBtn  = new JButton("Robot");
        JButton resyncBtn = new JButton("Resync");
        JButton clearBtn  = new JButton("Clear");
        JButton redrawBtn = new JButton("Redraw");
        JButton statsBtn  = new JButton("Stats");

        // Make control buttons visually consistent
        for (JButton b : new JButton[]{nickBtn, roomBtn, searchBtn, robotBtn,
        resyncBtn, clearBtn, redrawBtn, statsBtn}) {
    b.setFont(new Font("SansSerif", Font.PLAIN, 11));
}


        controlBar.add(nickBtn);
        controlBar.add(roomBtn);
        controlBar.add(searchBtn);
        controlBar.add(robotBtn);
        controlBar.add(resyncBtn);
        controlBar.add(clearBtn);
        controlBar.add(redrawBtn);
        controlBar.add(statsBtn);

        JPanel north = new JPanel(new BorderLayout(0, 4));
        north.add(infoBar, BorderLayout.NORTH);
        north.add(controlBar, BorderLayout.SOUTH);
        root.add(north, BorderLayout.NORTH);

        // ===== Centre: messages | peers =====
        messageList.setFont(new Font("Monospaced", Font.PLAIN, 12));
        messageList.setFocusable(false);
        JScrollPane messageScroll = new JScrollPane(messageList);
        messageScroll.setBorder(BorderFactory.createTitledBorder("Messages"));

        peerList.setFont(new Font("SansSerif", Font.PLAIN, 11));
        peerList.setFocusable(false);
        JScrollPane peerScroll = new JScrollPane(peerList);
        peerScroll.setPreferredSize(new Dimension(220, 0));
        peerScroll.setBorder(BorderFactory.createTitledBorder("Peers"));

        // Split pane: messages on the left, peers on the right
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, messageScroll, peerScroll);
        split.setResizeWeight(0.78);
        root.add(split, BorderLayout.CENTER);

        // ===== Bottom input area =====
        JPanel bottomPanel = new JPanel(new BorderLayout(6, 0));
        JTextField input = new JTextField();
        JButton sendBtn = new JButton("Send");

        input.setFont(new Font("SansSerif", Font.PLAIN, 12));
        sendBtn.setFont(new Font("SansSerif", Font.BOLD, 12));

        bottomPanel.add(input, BorderLayout.CENTER);
        bottomPanel.add(sendBtn, BorderLayout.EAST);
        root.add(bottomPanel, BorderLayout.SOUTH);

        // ===== Actions =====

        // Send message when clicking "Send" or pressing Enter
        sendBtn.addActionListener(e -> sendMsg(input));
        input.addActionListener(e -> sendMsg(input));

        // Change nickname via dialog, then announce to peers
        nickBtn.addActionListener(e -> {
            String newNick = JOptionPane.showInputDialog(
                    this,
                    "Enter new nickname:",
                    currentNickname
            );
            if (newNick != null) {
                newNick = newNick.trim();
                if (!newNick.isEmpty()) {
                    handler.setNickname(newNick);
                    handler.announceNickChange();
                    currentNickname = newNick;
                    refresh();
                }
            }
        });

        // Change active room (room tag is handled by MessageHandler)
        roomBtn.addActionListener(e -> {
            String newRoom = JOptionPane.showInputDialog(
                    this,
                    "Enter room name:",
                    handler.getCurrentRoom()
            );
            if (newRoom != null) {
                newRoom = newRoom.trim();
                if (!newRoom.isEmpty()) {
                    handler.setCurrentRoom(newRoom);
                    refresh();
                }
            }
        });

        // Search within current room using a popup
        searchBtn.addActionListener(e -> searchInCurrentRoom());

        // Robot on/off toggle – proxies to /robot on|off commands
        robotBtn.addActionListener(e -> {
            if (!robotOn) {
                String intervalStr = JOptionPane.showInputDialog(
                        this,
                        "Robot interval in ms (default 1500):",
                        "1500"
                );
                String cmd = "/robot on";
                if (intervalStr != null && !intervalStr.trim().isEmpty()) {
                    cmd = "/robot on " + intervalStr.trim();
                }
                handler.handleRobotCommand(cmd);
                robotOn = true;
                refresh();
            } else {
                handler.handleRobotCommand("/robot off");
                robotOn = false;
                refresh();
            }
        });

        // Request anti-entropy resync from peers
        resyncBtn.addActionListener(e -> {
            handler.handleResync("/resync");
            JOptionPane.showMessageDialog(
                    this,
                    "Requested history resync from peers.",
                    "Resync",
                    JOptionPane.INFORMATION_MESSAGE
            );
        });

        // Clear local history only on this node (can rebuild via Resync)
        clearBtn.addActionListener(e -> {
            int result = JOptionPane.showConfirmDialog(
                    this,
                    "Clear local chat history on this node?\nYou can rebuild it with Resync.",
                    "Clear History",
                    JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.WARNING_MESSAGE
            );
            if (result == JOptionPane.OK_OPTION) {
                handler.clearHistory();
                refresh();
            }
        });

        // Redraw from local history (GUI + console)
        redrawBtn.addActionListener(e -> {
            handler.redraw();   // prints to console too
            refresh();
        });

        // Show node stats in a popup (same info as CLI /stats)
statsBtn.addActionListener(e -> {
    String summary = handler.buildStatsSummary();

    JTextArea area = new JTextArea(summary);
    area.setEditable(false);
    area.setFont(new Font("Monospaced", Font.PLAIN, 11));

    JScrollPane sp = new JScrollPane(area);
    sp.setPreferredSize(new Dimension(420, 260));

    JOptionPane.showMessageDialog(
            this,
            sp,
            "Node statistics",
            JOptionPane.INFORMATION_MESSAGE
    );
});


        // On window close, send a LEAVE and exit
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                handler.sendLeave();
                System.exit(0);
            }
        });

        // Initial UI fill + periodic refresh from handler state
        refresh();
        Timer timer = new Timer(1000, e -> refresh());
        timer.start();

        setVisible(true);
    }

    // Send a chat message from the input field
    private void sendMsg(JTextField input) {
        String text = input.getText().trim();
        if (!text.isEmpty()) {
            handler.broadcastChat(text);
            input.setText("");
        }
    }

    // Refresh labels, message list, peer list, and status bar from handler state
    private void refresh() {
        String room = handler.getCurrentRoom();

        if (currentNickname == null) currentNickname = initialNickname;

        nodeLabel.setText("Node: " + currentNickname + "  (port " + localPort + ")");
        roomLabel.setText("Room: " + room);

        // messages in current room
        messageModel.clear();
        int msgCount = 0;
        List<Message> ordered = handler.snapshotHistoryOrdered();
        for (Message m : ordered) {
            if (m.type != Message.Type.CHAT) continue;

            String payload = m.payload == null ? "" : m.payload;
            String msgRoom = extractRoom(payload);
            String text = stripRoomPrefix(payload);

            if (!room.equals(msgRoom)) continue;

            String nick = (m.nickname == null || m.nickname.isEmpty())
                    ? m.nodeId.substring(0, 6)
                    : m.nickname;

            messageModel.addElement("[" + nick + "] " + text);
            msgCount++;
        }

        // peers
        peerModel.clear();
        Collection<Peer> peers = handler.snapshotPeers();
        int peerCount = 0;
        for (Peer p : peers) {
            peerModel.addElement(p.ip + ":" + p.port);
            peerCount++;
        }

        String robotText = robotOn ? "Robot: ON" : "Robot: OFF";
        statusLabel.setText("Peers: " + peerCount + "   Messages (room): " + msgCount + "   | " + robotText);
    }

    // === helper: parse room from payload ===
    // Extracts [room:<name>] tag from the start of the message payload, defaulting to "main".
    private String extractRoom(String payload) {
        if (payload == null) return "main";
        if (payload.startsWith("[room:")) {
            int end = payload.indexOf(']');
            if (end > 6) {
                return payload.substring(6, end);
            }
        }
        return "main";
    }

    // === helper: remove [room:..] prefix ===
    // Returns the user-visible message text without the room tag prefix.
    private String stripRoomPrefix(String payload) {
        if (payload == null) return "";
        if (payload.startsWith("[room:")) {
            int end = payload.indexOf(']');
            if (end + 2 < payload.length()) {
                return payload.substring(end + 2);
            }
            return "";
        }
        return payload;
    }

    // Popup search over messages in the current room only
    private void searchInCurrentRoom() {
        String term = JOptionPane.showInputDialog(
                this,
                "Search in current room:",
                "Search",
                JOptionPane.QUESTION_MESSAGE
        );
        if (term == null) return;
        term = term.trim();
        if (term.isEmpty()) return;

        String room = handler.getCurrentRoom();
        String lower = term.toLowerCase();

        StringBuilder sb = new StringBuilder();
        int count = 0;

        for (Message m : handler.snapshotHistoryOrdered()) {
            if (m.type != Message.Type.CHAT) continue;

            String payload = m.payload == null ? "" : m.payload;
            String msgRoom = extractRoom(payload);
            String text = stripRoomPrefix(payload);

            if (!room.equals(msgRoom)) continue;

            String nick = (m.nickname == null || m.nickname.isEmpty())
                    ? m.nodeId.substring(0, 6)
                    : m.nickname;

            String line = "[" + nick + "] " + text;
            if (line.toLowerCase().contains(lower)) {
                sb.append(line).append("\n");
                count++;
            }
        }

        if (count == 0) {
            sb.append("(no matches)");
        }

        JTextArea area = new JTextArea(sb.toString());
        area.setEditable(false);
        area.setFont(new Font("Monospaced", Font.PLAIN, 12));
        JScrollPane sp = new JScrollPane(area);
        sp.setPreferredSize(new Dimension(500, 300));

        JOptionPane.showMessageDialog(
                this,
                sp,
                "Search results for \"" + term + "\"",
                JOptionPane.INFORMATION_MESSAGE
        );
    }
}
