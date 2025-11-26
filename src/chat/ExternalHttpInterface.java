package chat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

// Lightweight external HTTP interface allowing POST /message requests
// so external tools/scripts can inject messages into the distributed chat.
public class ExternalHttpInterface {

    public static void start(MessageHandler handler, int port) throws IOException {
        // Create simple built-in Java HTTP server on given port
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);

        // Only context: /message for external message injection
        server.createContext("/message", exchange -> {
            try {
                // Accept POST requests only
                if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(405, -1); // Method Not Allowed
                    return;
                }

                // Read the raw request body
                byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
                String body = new String(bodyBytes, StandardCharsets.UTF_8);

                // Parse URL-encoded form fields: "text=..."
                Map<String, String> form = parseForm(body);
                String text = form.get("text");

                // If text provided: inject into chat as [external] message
                if (text != null && !text.isBlank()) {
                    handler.broadcastChat("[external] " + text.trim());

                    byte[] ok = "OK\n".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, ok.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(ok);
                    }

                } else {
                    // Missing or empty form field
                    byte[] bad = "Missing 'text'\n".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(400, bad.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(bad);
                    }
                }

            } catch (Exception e) {
                // Unexpected errors -> return HTTP 500
                try {
                    byte[] err = ("ERROR: " + e.getMessage() + "\n").getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(500, err.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(err);
                    }
                } catch (IOException ignored) {}
            } finally {
                // Ensure request is fully closed
                exchange.close();
            }
        });

        // Use default single-threaded executor
        server.setExecutor(null);

        server.start();
        System.out.println("[external] HTTP interface on http://localhost:" + port + "/message");
    }

    // Very small helper to parse "key=value&key2=value2" request bodies.
    private static Map<String, String> parseForm(String body) throws IOException {
        Map<String, String> map = new HashMap<>();
        if (body == null || body.isEmpty()) return map;

        for (String pair : body.split("&")) {
            int idx = pair.indexOf('=');
            if (idx < 0) continue;

            String key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
            String val = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
            map.put(key, val);
        }
        return map;
    }
}
