package com.beemdevelopment.aegis.mcp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * End-to-end over a real socket on an ephemeral port: bearer auth, JSON-RPC
 * initialize/tools/list/tools/call, and the 401 path.
 */
public class McpHttpServerTest {
    private static final String TOKEN = "test-pairing-token";

    @Rule
    public TemporaryFolder _folder = new TemporaryFolder();

    private McpHttpServer _server;
    private McpVaultGateway.Account _account;
    private McpAuditLog _audit;

    @Before
    public void setUp() throws Exception {
        FakeMcpVaultGateway gateway = new FakeMcpVaultGateway();
        _account = gateway.add("GitHub", "xi@example.com", "totp", "987654");
        McpAuditLog audit = new McpAuditLog(new File(_folder.getRoot(), "audit.jsonl"));
        _audit = audit;
        McpTools tools = new McpTools(gateway,
                id -> McpScope.AUTO,
                account -> McpApprover.Decision.APPROVED,
                audit);
        McpHttpServer.TokenChecker checker = new McpHttpServer.TokenChecker() {
            @Override
            public boolean tokenMatches(String presented) {
                return TOKEN.equals(presented);
            }

            @Override
            public String storedTokenFingerprint() {
                return McpConfig.fingerprint(TOKEN);
            }
        };
        _server = new McpHttpServer(0, checker, new McpJsonRpc(tools), audit);
        _server.start();
    }

    @After
    public void tearDown() {
        _server.stop();
    }

    @Test
    public void testNoTokenRejected401() throws Exception {
        Response response = post(null, initializeBody());
        assertEquals(401, response.status);
    }

    @Test
    public void testWrongTokenRejected401() throws Exception {
        Response response = post("wrong-token", initializeBody());
        assertEquals(401, response.status);
    }

    @Test
    public void testInitializeAndToolsList() throws Exception {
        Response init = post(TOKEN, initializeBody());
        assertEquals(200, init.status);
        JSONObject initResult = new JSONObject(init.body).getJSONObject("result");
        assertEquals("2025-03-26", initResult.getString("protocolVersion"));
        assertEquals("aegis-mcp", initResult.getJSONObject("serverInfo").getString("name"));

        Response list = post(TOKEN,
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");
        assertEquals(200, list.status);
        String body = list.body;
        assertTrue(body.contains("list_accounts"));
        assertTrue(body.contains("search_accounts"));
        assertTrue(body.contains("get_code"));
        assertFalse("no export/seed tools may exist", body.contains("export"));
    }

    @Test
    public void testToolsCallGetCode() throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"get_code\",\"arguments\":{\"account_id\":\""
                + _account.id + "\"}}}";
        Response response = post(TOKEN, body);
        assertEquals(200, response.status);
        JSONObject result = new JSONObject(response.body).getJSONObject("result");
        assertFalse(result.getBoolean("isError"));
        JSONObject structured = result.getJSONObject("structuredContent");
        assertEquals("987654", structured.getString("code"));
        assertEquals(17, structured.getInt("expires_in_seconds"));
    }

    @Test
    public void testPingAndNotification() throws Exception {
        Response ping = post(TOKEN, "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ping\"}");
        assertEquals(200, ping.status);
        Response notification = post(TOKEN,
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        assertEquals(202, notification.status);
    }

    @Test
    public void testUnauthorizedAuditFingerprintsAndHeader() throws Exception {
        Response response = post("wrong-token", initializeBody());
        assertEquals(401, response.status);
        assertEquals(McpConfig.fingerprint(TOKEN), response.fingerprintHeader);
        String audit = String.join("\n", _audit.readLines());
        assertTrue(audit.contains("presented_fp=" + McpConfig.fingerprint("wrong-token")));
        assertTrue(audit.contains("stored_fp=" + McpConfig.fingerprint(TOKEN)));
        assertFalse("audit must never contain a token", audit.contains("wrong-token"));
        assertFalse(audit.contains(TOKEN));
    }

    @Test
    public void testConnectionTester() {
        McpConnectionTester.Result ok =
                McpConnectionTester.test(_server.getPort(), TOKEN);
        assertEquals(McpConnectionTester.Outcome.OK, ok.outcome);
        assertEquals(200, ok.httpStatus);

        McpConnectionTester.Result denied =
                McpConnectionTester.test(_server.getPort(), "wrong-token");
        assertEquals(McpConnectionTester.Outcome.UNAUTHORIZED, denied.outcome);
        assertEquals(McpConfig.fingerprint(TOKEN), denied.serverFingerprint);

        McpConnectionTester.Result dead = McpConnectionTester.test(1, TOKEN);
        assertEquals(McpConnectionTester.Outcome.UNREACHABLE, dead.outcome);
    }

    private static String initializeBody() {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                + "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}";
    }

    private static class Response {
        final int status;
        final String body;
        final String fingerprintHeader;

        Response(int status, String body, String fingerprintHeader) {
            this.status = status;
            this.body = body;
            this.fingerprintHeader = fingerprintHeader;
        }
    }

    private Response post(String token, String json) throws Exception {
        URL url = new URL("http://127.0.0.1:" + _server.getPort() + "/mcp");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        connection.setRequestProperty("Content-Type", "application/json");
        if (token != null) {
            connection.setRequestProperty("Authorization", "Bearer " + token);
        }
        try (OutputStream out = connection.getOutputStream()) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        }
        int status = connection.getResponseCode();
        InputStream in = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        String body = "";
        if (in != null) {
            body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            in.close();
        }
        String fingerprint = connection.getHeaderField("X-Aegis-Mcp-Token-Fingerprint");
        connection.disconnect();
        return new Response(status, body, fingerprint);
    }
}
