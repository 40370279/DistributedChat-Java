package chat;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;

// Minimal TCP file server used for peer-to-peer file transfer.
// Serves files only from a sandboxed directory (data/shared).
public class FileServer {
    private final int port;
    private volatile boolean running = false;
    private Thread serverThread;

    // Root directory where offered files are stored
    private final File root = new File("data/shared").getAbsoluteFile();

    public FileServer(int port) { this.port = port; }

    // Exposed so MessageHandler can copy offered files into this directory
    public File getRoot() { return root; }

    public void start() {
        running = true;
        root.mkdirs(); // ensure the sandbox directory exists

        serverThread = new Thread(() -> {
            try (ServerSocket ss = new ServerSocket(port)) {
                System.out.println("[file] server listening on " + port +
                        " (root: " + root.getAbsolutePath() + ")");

                // Accept connections; each handled on a separate thread
                while (running) {
                    Socket s = ss.accept();
                    new Thread(() -> handle(s)).start();
                }

            } catch (IOException e) {
                // Only report if server wasn't intentionally stopped
                if (running) System.err.println("[file] server error: " + e.getMessage());
            }
        }, "FileServer");

        serverThread.setDaemon(true);
        serverThread.start();
    }

    // Stop server by unblocking accept() with a dummy local connection
    public void stop() {
        running = false;
        try { new Socket("127.0.0.1", port).close(); } catch (Exception ignored) {}
    }

    // Handle one incoming file request
    private void handle(Socket s) {
        try (DataInputStream in = new DataInputStream(s.getInputStream());
             DataOutputStream out = new DataOutputStream(s.getOutputStream())) {

            // Read filename the client wants
            String filename = in.readUTF();

            // Resolve and validate path (prevents directory traversal attacks)
            File f = new File(root, filename).getCanonicalFile();
            String rootPath = root.getCanonicalPath() + File.separator;

            // Reject if file doesn't exist or is outside sandbox
            if (!f.getPath().startsWith(rootPath) || !f.exists() || !f.isFile()) {
                out.writeLong(-1);
                return;
            }

            // Send file length first
            out.writeLong(f.length());

            // Stream file over TCP
            try (FileInputStream fis = new FileInputStream(f)) {
                byte[] buf = new byte[64 * 1024];
                int r;
                while ((r = fis.read(buf)) != -1) {
                    out.write(buf, 0, r);
                }
            }

        } catch (IOException ignored) {
            // Safe to ignore; client might have disconnected early
        } finally {
            try { s.close(); } catch (IOException ignored) {}
        }
    }
}
