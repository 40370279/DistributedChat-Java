package chat;

import java.io.IOException;
import java.net.*;
import java.util.Random;

// Handles all UDP communication + optional multicast discovery.
// Also supports simulated packet loss for testing robustness.
public class NetworkManager {

    private final DatagramSocket socket;      // Main UDP socket
    private final MessageHandler handler;     // Callback into distributed logic
    private volatile boolean running = true;

    // Packet loss simulation
    private final Random rnd = new Random();
    private volatile int dropSendPct = 0;     // % of outgoing packets to drop
    private volatile int dropRecvPct = 0;     // % of incoming packets to drop

    // Multicast discovery socket + config
    private MulticastSocket mcastSocket;
    private final String MCAST_ADDR = "239.255.255.250";  // LAN multicast group
    private final int MCAST_PORT = 49090;

    public NetworkManager(int port, MessageHandler handler) throws Exception {
        this.socket = new DatagramSocket(port);
        this.handler = handler;
    }

    // Configure simulated packet drops
    public void setDropSendPct(int pct) {
        this.dropSendPct = Math.max(0, Math.min(100, pct));
    }

    public void setDropRecvPct(int pct) {
        this.dropRecvPct = Math.max(0, Math.min(100, pct));
    }

    // Expose current drop percentages (for /stats)
    public int getDropSendPct() {
        return dropSendPct;
    }

    public int getDropRecvPct() {
        return dropRecvPct;
    }

    // Start background receiver thread for UDP packets
    public void startReceiver() {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[16 * 1024];
            while (running) {
                try {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    socket.receive(pkt);

                    // Simulated loss on receive
                    if (rnd.nextInt(100) < dropRecvPct) continue;

                    String s = new String(pkt.getData(), pkt.getOffset(), pkt.getLength());
                    handler.handlePacket(s, pkt.getAddress().getHostAddress(), pkt.getPort());

                } catch (IOException e) {
                    if (running)
                        System.err.println("[warn] Receiver error: " + e.getMessage());
                }
            }
        }, "UDP-Receiver");
        t.setDaemon(true);
        t.start();
    }

    // Start multicast listener + periodic BEACON sender
    public void startMulticast() {
        try {
            mcastSocket = new MulticastSocket(MCAST_PORT);
            InetAddress group = InetAddress.getByName(MCAST_ADDR);
            mcastSocket.joinGroup(group);

            // Thread to receive BEACON packets from other nodes
            Thread recv = new Thread(() -> {
                byte[] buf = new byte[4096];
                while (running) {
                    try {
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        mcastSocket.receive(p);
                        String msg = new String(p.getData(), p.getOffset(), p.getLength());
                        handler.handleMulticast(msg, p.getAddress().getHostAddress());
                    } catch (IOException e) {
                        if (running)
                            System.err.println("[warn] mcast recv err: " + e.getMessage());
                    }
                }
            }, "MCAST-Receiver");
            recv.setDaemon(true);
            recv.start();

            // Thread to broadcast our BEACON every 3 seconds
            Thread beacon = new Thread(() -> {
                try {
                    while (running) {
                        String payload = handler.makeBeacon();
                        byte[] data = payload.getBytes();
                        DatagramPacket p = new DatagramPacket(
                                data, data.length, group, MCAST_PORT);
                        mcastSocket.send(p);
                        Thread.sleep(3000);
                    }
                } catch (Exception ignored) {}
            }, "MCAST-Beacon");
            beacon.setDaemon(true);
            beacon.start();

        } catch (Exception e) {
            System.err.println("[warn] Multicast not available: " + e.getMessage());
        }
    }

    // Send UDP packet to a specific peer
    public void send(String payload, String ip, int port) {
        try {
            // Simulated loss on send
            if (rnd.nextInt(100) < dropSendPct) return;

            byte[] data = payload.getBytes();
            DatagramPacket pkt = new DatagramPacket(
                    data, data.length, InetAddress.getByName(ip), port);
            socket.send(pkt);

        } catch (Exception e) {
            System.err.println("[warn] Send to " + ip + ":" + port + " failed: " + e.getMessage());
        }
    }

    // Shut down UDP + multicast sockets cleanly
    public void close() {
        running = false;
        socket.close();
        if (mcastSocket != null) mcastSocket.close();
    }
}
