package com.beemdevelopment.aegis.mcp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class McpToolsTest {
    @Rule
    public TemporaryFolder _folder = new TemporaryFolder();

    private FakeMcpVaultGateway _gateway;
    private Map<UUID, McpScope> _scopes;
    private McpAuditLog _audit;
    private File _auditFile;
    private AtomicInteger _approvalRequests;
    private AtomicReference<McpApprover.Decision> _decision;
    private McpTools _tools;

    private McpVaultGateway.Account _autoTotp;
    private McpVaultGateway.Account _approvalTotp;
    private McpVaultGateway.Account _neverTotp;
    private McpVaultGateway.Account _autoHotp;
    private McpVaultGateway.Account _autoSteam;

    @Before
    public void setUp() throws Exception {
        _gateway = new FakeMcpVaultGateway();
        _autoTotp = _gateway.add("GitHub", "xi@example.com", "totp", "987654");
        _approvalTotp = _gateway.add("Bank", "xi", "totp", "111222");
        _neverTotp = _gateway.add("Secret", "hidden", "totp", "333444");
        _autoHotp = _gateway.add("Counter", "xi", "hotp", "555666");
        _autoSteam = _gateway.add("Steam", "xi", "steam", "ABCDE");

        _scopes = new HashMap<>();
        _scopes.put(_autoTotp.id, McpScope.AUTO);
        _scopes.put(_approvalTotp.id, McpScope.APPROVAL);
        // _neverTotp deliberately has no scope entry: default must be never.
        _scopes.put(_autoHotp.id, McpScope.AUTO);
        _scopes.put(_autoSteam.id, McpScope.AUTO);

        _auditFile = new File(_folder.getRoot(), "mcp-audit.jsonl");
        _audit = new McpAuditLog(_auditFile);
        _approvalRequests = new AtomicInteger();
        _decision = new AtomicReference<>(McpApprover.Decision.APPROVED);
        McpApprover approver = account -> {
            _approvalRequests.incrementAndGet();
            return _decision.get();
        };
        _tools = new McpTools(_gateway,
                id -> _scopes.getOrDefault(id, McpScope.NEVER), approver, _audit);
    }

    @Test
    public void testNeverScopeHiddenFromListAndSearch() throws Exception {
        JSONObject list = _tools.listAccounts();
        assertEquals(4, list.getInt("count"));
        assertFalse(containsId(list.getJSONArray("accounts"), _neverTotp.id));

        JSONObject search = _tools.searchAccounts("Secret");
        assertEquals(0, search.getInt("count"));

        JSONObject searchVisible = _tools.searchAccounts("git");
        assertEquals(1, searchVisible.getInt("count"));
        assertTrue(containsId(searchVisible.getJSONArray("accounts"), _autoTotp.id));
    }

    @Test
    public void testListExposesMetadataOnly() throws Exception {
        JSONObject list = _tools.listAccounts();
        JSONObject first = list.getJSONArray("accounts").getJSONObject(0);
        assertTrue(first.has("id"));
        assertTrue(first.has("issuer"));
        assertTrue(first.has("name"));
        assertTrue(first.has("type"));
        assertFalse(first.has("code"));
        assertFalse(first.has("secret"));
        assertFalse(list.toString().contains("987654"));
    }

    @Test
    public void testGetCodeAuto() throws Exception {
        JSONObject result = _tools.getCode(_autoTotp.id.toString());
        assertEquals("987654", result.getString("code"));
        assertEquals(17, result.getInt("expires_in_seconds"));
        assertEquals(0, _approvalRequests.get());
    }

    @Test
    public void testGetCodeOutOfScopeRejected() {
        McpToolException e = expectFailure(() -> _tools.getCode(_neverTotp.id.toString()));
        assertEquals("not_in_scope", e.getCode());
        assertEquals(0, _gateway.generateCount);
    }

    @Test
    public void testGetCodeUnknownAccountRejected() {
        McpToolException e = expectFailure(() -> _tools.getCode(UUID.randomUUID().toString()));
        assertEquals("account_not_found", e.getCode());
    }

    @Test
    public void testVaultLockedRejectsEverything() {
        _gateway.unlocked = false;
        assertEquals("vault_locked", expectFailure(() -> _tools.listAccounts()).getCode());
        assertEquals("vault_locked", expectFailure(() -> _tools.searchAccounts("git")).getCode());
        assertEquals("vault_locked",
                expectFailure(() -> _tools.getCode(_autoTotp.id.toString())).getCode());
        assertEquals(0, _gateway.generateCount);
    }

    @Test
    public void testApprovalScopeNeedsApproval() throws Exception {
        JSONObject result = _tools.getCode(_approvalTotp.id.toString());
        assertEquals("111222", result.getString("code"));
        assertEquals(1, _approvalRequests.get());
    }

    @Test
    public void testApprovalDeniedAndTimeout() {
        _decision.set(McpApprover.Decision.DENIED);
        assertEquals("approval_denied",
                expectFailure(() -> _tools.getCode(_approvalTotp.id.toString())).getCode());
        _decision.set(McpApprover.Decision.TIMEOUT);
        assertEquals("approval_timeout",
                expectFailure(() -> _tools.getCode(_approvalTotp.id.toString())).getCode());
        assertEquals(0, _gateway.generateCount);
    }

    @Test
    public void testHotpAlwaysNeedsApproval() throws Exception {
        JSONObject result = _tools.getCode(_autoHotp.id.toString());
        assertEquals("555666", result.getString("code"));
        assertTrue(result.isNull("expires_in_seconds"));
        assertEquals(1, _approvalRequests.get());
    }

    @Test
    public void testUnsupportedTypeRejectedBeforeApproval() {
        McpToolException e = expectFailure(() -> _tools.getCode(_autoSteam.id.toString()));
        assertEquals("unsupported_type", e.getCode());
        assertEquals(0, _approvalRequests.get());
        assertEquals(0, _gateway.generateCount);
    }

    @Test
    public void testRateLimit() throws Exception {
        _tools.getCode(_autoTotp.id.toString());
        McpToolException e = expectFailure(() -> _tools.getCode(_autoTotp.id.toString()));
        assertEquals("rate_limited", e.getCode());
        assertTrue(e.getRetryAfterSeconds() != null && e.getRetryAfterSeconds() >= 1);
        assertEquals(1, _gateway.generateCount);
    }

    @Test
    public void testAuditLogContainsNoCode() throws Exception {
        _tools.listAccounts();
        _tools.getCode(_autoTotp.id.toString());
        expectFailure(() -> _tools.getCode(_neverTotp.id.toString()));
        String log = new String(Files.readAllBytes(_auditFile.toPath()), StandardCharsets.UTF_8);
        assertTrue(log.contains("get_code"));
        assertTrue(log.contains("GitHub"));
        assertTrue(log.contains("not_in_scope"));
        assertFalse("audit log must never contain a code", log.contains("987654"));
        assertFalse("audit log must never contain a code", log.contains("333444"));
    }

    private static boolean containsId(JSONArray accounts, UUID id) throws Exception {
        for (int i = 0; i < accounts.length(); i++) {
            if (id.toString().equals(accounts.getJSONObject(i).getString("id"))) {
                return true;
            }
        }
        return false;
    }

    private interface ThrowingCall {
        void run() throws Exception;
    }

    private static McpToolException expectFailure(ThrowingCall call) {
        try {
            call.run();
        } catch (McpToolException e) {
            return e;
        } catch (Exception e) {
            fail("Unexpected exception: " + e);
        }
        fail("Expected McpToolException");
        return null;
    }
}
