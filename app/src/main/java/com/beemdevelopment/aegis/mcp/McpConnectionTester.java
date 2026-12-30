package com.beemdevelopment.aegis.mcp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * "Test connection" diagnostic: calls tools/list on 127.0.0.1 with the
 * stored token over a raw socket (no cleartext-policy surprises, no new
 * dependency). Distinguishes port dead / 401 token mismatch / OK, and
 * surfaces the server token fingerprint from the 401 header so it can be
 * compared with the settings UI fingerprint. Never logs the token.
 */
public final class McpConnectionTester {
    public enum Outcome {OK, UNAUTHORIZED, UNREACHABLE, ERROR}

    public static final class Result {
        public final Outcome outcome;
        public final int httpStatus;
        public final String serverFingerprint;

        Result(Outcome outcome, int httpStatus, String serverFingerprint) {
            this.outcome = outcome;
            this.httpStatus = httpStatus;
            this.serverFingerprint = serverFingerprint;
        }
    }

    private McpConnectionTester() {
    }

    public static Result test(int port, String token) {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
        byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
        StringBuilder request = new StringBuilder()
                .append("POST /mcp HTTP/1.1\r\n")
                .append("Host: 127.0.0.1\r\n")
                .append("Content-Type: application/json\r\n")
                .append("Content-Length: ").append(bodyBytes.length).append("\r\n")
                .append("Connection: close\r\n");
        if (token != null && !token.isEmpty()) {
            request.append("Authorization: Bearer ").append(token).append("\r\n");
        }
        request.append("\r\n");

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(request.toString().getBytes(StandardCharsets.UTF_8));
            out.write(bodyBytes);
            out.flush();

            BufferedReader reader = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.UTF_8));
            String statusLine = reader.readLine();
            if (statusLine == null) {
                return new Result(Outcome.ERROR, 0, null);
            }
            int status = parseStatus(statusLine);
            String fingerprint = null;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0 && line.substring(0, colon).trim()
                        .equalsIgnoreCase("X-Aegis-Mcp-Token-Fingerprint")) {
                    fingerprint = line.substring(colon + 1).trim();
                }
            }
            if (status == 200) {
                return new Result(Outcome.OK, status, fingerprint);
            }
            if (status == 401) {
                return new Result(Outcome.UNAUTHORIZED, status, fingerprint);
            }
            return new Result(Outcome.ERROR, status, fingerprint);
        } catch (IOException e) {
            return new Result(Outcome.UNREACHABLE, 0, null);
        }
    }

    private static int parseStatus(String statusLine) {
        String[] parts = statusLine.split(" ");
        if (parts.length < 2) {
            return 0;
        }
        try {
            return Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
