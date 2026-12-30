package com.beemdevelopment.aegis.mcp;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Minimal HTTP/1.1 server for the MCP Streamable HTTP endpoint, built on
 * ServerSocket so the fork needs no new dependency. Only POST /mcp exists;
 * GET (server-sent events) is refused with 405, which the MCP spec allows
 * for servers that do not offer an SSE stream. Every request needs the
 * bearer pairing token: missing or wrong token is a 401 before any routing
 * to tools. Binds 0.0.0.0 on the configured port (LAN pairing is the point;
 * default OFF + token + foreground notification are the mitigations).
 */
public class McpHttpServer {
    public interface TokenChecker {
        boolean tokenMatches(String presented);

        /** Non-secret fingerprint of the stored token, for diagnostics. */
        default String storedTokenFingerprint() {
            return "unknown";
        }
    }

    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final int READ_TIMEOUT_MILLIS = 30_000;

    private final int _requestedPort;
    private final TokenChecker _tokenChecker;
    private final McpJsonRpc _rpc;
    private final McpAuditLog _audit;

    private ServerSocket _socket;
    private ExecutorService _pool;
    private Thread _acceptThread;
    private volatile boolean _running;

    public McpHttpServer(int port, TokenChecker tokenChecker, McpJsonRpc rpc, McpAuditLog audit) {
        _requestedPort = port;
        _tokenChecker = tokenChecker;
        _rpc = rpc;
        _audit = audit;
    }

    public synchronized void start() throws IOException {
        if (_running) {
            return;
        }
        _socket = new ServerSocket();
        _socket.setReuseAddress(true);
        _socket.bind(new InetSocketAddress("0.0.0.0", _requestedPort));
        _pool = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "mcp-http-worker");
            thread.setDaemon(true);
            return thread;
        });
        _running = true;
        _acceptThread = new Thread(this::acceptLoop, "mcp-http-accept");
        _acceptThread.setDaemon(true);
        _acceptThread.start();
    }

    public synchronized void stop() {
        _running = false;
        if (_socket != null) {
            try {
                _socket.close();
            } catch (IOException ignored) {
            }
            _socket = null;
        }
        if (_pool != null) {
            _pool.shutdownNow();
            _pool = null;
        }
    }

    public boolean isRunning() {
        return _running;
    }

    /** Actual bound port (differs from requested when 0 was requested). */
    public int getPort() {
        return _socket != null ? _socket.getLocalPort() : _requestedPort;
    }

    private void acceptLoop() {
        while (_running) {
            try {
                Socket client = _socket.accept();
                _pool.execute(() -> handle(client));
            } catch (IOException e) {
                if (_running) {
                    // Transient accept failure; keep listening.
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
    }

    private void handle(Socket client) {
        try (Socket socket = client) {
            socket.setSoTimeout(READ_TIMEOUT_MILLIS);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();

            String headerBlock = readHeaderBlock(in);
            if (headerBlock == null) {
                return;
            }
            String[] lines = headerBlock.split("\r\n");
            String[] requestLine = lines[0].split(" ");
            if (requestLine.length < 2) {
                writeJson(out, 400, "{\"error\":\"bad_request\"}");
                return;
            }
            String method = requestLine[0];
            String path = requestLine[1];
            int queryIndex = path.indexOf('?');
            if (queryIndex >= 0) {
                path = path.substring(0, queryIndex);
            }
            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) {
                    headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            lines[i].substring(colon + 1).trim());
                }
            }

            if (!"/mcp".equals(path)) {
                writeJson(out, 404, "{\"error\":\"not_found\"}");
                return;
            }
            if (!"POST".equals(method)) {
                writeResponse(out, 405, "application/json",
                        "{\"error\":\"method_not_allowed\"}".getBytes(StandardCharsets.UTF_8),
                        "Allow: POST\r\n");
                return;
            }
            String presented = presentedToken(headers.get("authorization"));
            if (presented == null || !_tokenChecker.tokenMatches(presented)) {
                // Fingerprints only (8 hex of SHA-256), never the token:
                // comparing presented vs stored vs the settings UI shows
                // whether the client, this server, or another install /
                // profile holds a different token.
                String storedFp = _tokenChecker.storedTokenFingerprint();
                if (_audit != null) {
                    _audit.record("auth", null, null, "denied",
                            "unauthorized presented_fp=" + McpConfig.fingerprint(presented)
                                    + " stored_fp=" + storedFp);
                }
                writeResponse(out, 401, "application/json",
                        "{\"error\":\"unauthorized\"}".getBytes(StandardCharsets.UTF_8),
                        "WWW-Authenticate: Bearer\r\n"
                                + "X-Aegis-Mcp-Token-Fingerprint: " + storedFp + "\r\n");
                return;
            }

            String expect = headers.get("expect");
            if (expect != null && expect.toLowerCase(Locale.ROOT).contains("100-continue")) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
            }

            int contentLength = parseContentLength(headers.get("content-length"));
            if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                writeJson(out, 413, "{\"error\":\"payload_too_large\"}");
                return;
            }
            byte[] body = readFully(in, contentLength);
            if (body == null) {
                writeJson(out, 400, "{\"error\":\"bad_request\"}");
                return;
            }

            String response = _rpc.handle(new String(body, StandardCharsets.UTF_8));
            if (response == null) {
                writeResponse(out, 202, null, new byte[0], "");
            } else {
                writeJson(out, 200, response);
            }
        } catch (IOException ignored) {
            // Client went away or timed out; nothing useful to send.
        } catch (RuntimeException e) {
            try {
                writeJson(client.getOutputStream(), 500, "{\"error\":\"internal_error\"}");
            } catch (IOException ignored) {
            }
        }
    }

    private static String presentedToken(String authorization) {
        if (authorization == null) {
            return null;
        }
        String[] parts = authorization.split(" ", 2);
        if (parts.length != 2 || !"Bearer".equalsIgnoreCase(parts[0])) {
            return null;
        }
        String token = parts[1].trim();
        return token.isEmpty() ? null : token;
    }

    private static int parseContentLength(String value) {
        if (value == null) {
            return 0;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String readHeaderBlock(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int matched = 0;
        int b;
        while ((b = in.read()) != -1) {
            buffer.write(b);
            if (buffer.size() > MAX_HEADER_BYTES) {
                return null;
            }
            // Track the \r\n\r\n terminator.
            if ((matched == 0 || matched == 2) && b == '\r') {
                matched++;
            } else if ((matched == 1 || matched == 3) && b == '\n') {
                matched++;
                if (matched == 4) {
                    return buffer.toString(StandardCharsets.UTF_8.name());
                }
            } else {
                matched = b == '\r' ? 1 : 0;
            }
        }
        return null;
    }

    private static byte[] readFully(InputStream in, int length) throws IOException {
        byte[] body = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(body, offset, length - offset);
            if (read == -1) {
                return null;
            }
            offset += read;
        }
        return body;
    }

    private static void writeJson(OutputStream out, int status, String json) throws IOException {
        writeResponse(out, status, "application/json",
                json.getBytes(StandardCharsets.UTF_8), "");
    }

    private static void writeResponse(OutputStream out, int status, String contentType,
                                      byte[] body, String extraHeaders) throws IOException {
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n");
        if (contentType != null) {
            head.append("Content-Type: ").append(contentType).append("\r\n");
        }
        head.append("Content-Length: ").append(body.length).append("\r\n");
        head.append(extraHeaders);
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 202: return "Accepted";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 413: return "Payload Too Large";
            default: return "Internal Server Error";
        }
    }
}
