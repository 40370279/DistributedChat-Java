package chat;

import java.io.*;
import java.net.Socket;

// Simple TCP client used to fetch a file from a peer's FileServer.
// Connects, requests a filename, receives file size + payload, writes to local disk.
public class FileClient {

    public static void fetch(String host, int port, String filename, File dest) throws IOException {
        System.out.println("[file] fetching '" + filename + "' from " + host + ":" + port +
                " -> " + dest.getAbsolutePath());

        // Connect to remote peer's file server (port = their chatPort + 1000)
        try (Socket s = new Socket(host, port);
             DataOutputStream out = new DataOutputStream(s.getOutputStream());
             DataInputStream in = new DataInputStream(s.getInputStream())) {

            // Request file name
            out.writeUTF(filename);

            // Receive size (negative means "file not found")
            long size = in.readLong();
            if (size < 0) {
                System.err.println("[file] remote file not found.");
                return;
            }

            // Write incoming bytes to the destination file
            try (FileOutputStream fos = new FileOutputStream(dest)) {
                byte[] buf = new byte[64 * 1024]; // 64KB buffer
                long remaining = size;

                while (remaining > 0) {
                    int r = in.read(buf, 0, (int) Math.min(buf.length, remaining));
                    if (r == -1) break;  // EOF (unexpected)
                    fos.write(buf, 0, r);
                    remaining -= r;
                }
            }
        }

        System.out.println("[file] done.");
    }
}
