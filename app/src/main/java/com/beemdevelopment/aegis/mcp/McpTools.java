package com.beemdevelopment.aegis.mcp;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The three MCP tools, and nothing else: list_accounts, search_accounts and
 * get_code. There is deliberately no seed/export/QR/add/delete tool.
 *
 * Enforcement order for get_code: vault unlocked, account exists, scope is
 * not never, type supported (totp/hotp), rate limit, approval (scope
 * approval, and always for HOTP), then generation. Vault access is
 * serialized on one lock; the approval wait happens outside the lock so a
 * pending request does not block other calls, and state is re-checked
 * afterwards. Every call is audit-logged without the code.
 */
public class McpTools {
    public interface ScopeProvider {
        McpScope scopeFor(UUID accountId);
    }

    public static final String TOOL_LIST = "list_accounts";
    public static final String TOOL_SEARCH = "search_accounts";
    public static final String TOOL_GET_CODE = "get_code";

    static final long RATE_LIMIT_MILLIS = 5_000;

    private final McpVaultGateway _gateway;
    private final ScopeProvider _scopes;
    private final McpApprover _approver;
    private final McpAuditLog _audit;
    private final Object _lock = new Object();
    private final ConcurrentHashMap<UUID, Long> _lastCodeAt = new ConcurrentHashMap<>();

    public McpTools(McpVaultGateway gateway, ScopeProvider scopes,
                    McpApprover approver, McpAuditLog audit) {
        _gateway = gateway;
        _scopes = scopes;
        _approver = approver;
        _audit = audit;
    }

    public JSONObject listAccounts() throws McpToolException {
        synchronized (_lock) {
            try {
                JSONArray accounts = new JSONArray();
                for (McpVaultGateway.Account account : _gateway.listAccounts()) {
                    if (_scopes.scopeFor(account.id) != McpScope.NEVER) {
                        accounts.put(accountJson(account));
                    }
                }
                _audit.record(TOOL_LIST, null, null, "ok", null);
                return new JSONObject()
                        .put("accounts", accounts)
                        .put("count", accounts.length());
            } catch (McpToolException e) {
                _audit.record(TOOL_LIST, null, null, "error", e.getCode());
                throw e;
            } catch (JSONException e) {
                throw new McpToolException("internal_error", "Failed to build the account list.");
            }
        }
    }

    public JSONObject searchAccounts(String query) throws McpToolException {
        String needle = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        synchronized (_lock) {
            try {
                JSONArray accounts = new JSONArray();
                for (McpVaultGateway.Account account : _gateway.listAccounts()) {
                    if (_scopes.scopeFor(account.id) == McpScope.NEVER) {
                        continue;
                    }
                    if (needle.isEmpty()
                            || account.issuer.toLowerCase(Locale.ROOT).contains(needle)
                            || account.name.toLowerCase(Locale.ROOT).contains(needle)) {
                        accounts.put(accountJson(account));
                    }
                }
                _audit.record(TOOL_SEARCH, null, null, "ok", null);
                return new JSONObject()
                        .put("accounts", accounts)
                        .put("count", accounts.length());
            } catch (McpToolException e) {
                _audit.record(TOOL_SEARCH, null, null, "error", e.getCode());
                throw e;
            } catch (JSONException e) {
                throw new McpToolException("internal_error", "Failed to build the account list.");
            }
        }
    }

    public JSONObject getCode(String accountIdText) throws McpToolException {
        UUID accountId;
        try {
            accountId = UUID.fromString(accountIdText != null ? accountIdText.trim() : "");
        } catch (IllegalArgumentException e) {
            _audit.record(TOOL_GET_CODE, null, null, "error", "invalid_account_id");
            throw new McpToolException("invalid_account_id",
                    "account_id must be the UUID returned by list_accounts.");
        }

        McpVaultGateway.Account account;
        boolean needsApproval;
        synchronized (_lock) {
            account = requireInScopeAccount(accountId);
            requireSupportedType(account);
            requireRateLimit(account);
            needsApproval = _scopes.scopeFor(accountId) == McpScope.APPROVAL
                    || "hotp".equals(account.type);
        }

        if (needsApproval) {
            if (_approver == null) {
                _audit.record(TOOL_GET_CODE, account.id, account.issuer,
                        "denied", "approval_unavailable");
                throw new McpToolException("approval_unavailable",
                        "This account requires approval on the phone, but approval is unavailable.");
            }
            McpApprover.Decision decision = _approver.requestApproval(account);
            if (decision != McpApprover.Decision.APPROVED) {
                String code = decision == McpApprover.Decision.TIMEOUT
                        ? "approval_timeout" : "approval_denied";
                _audit.record(TOOL_GET_CODE, account.id, account.issuer, "denied", code);
                throw new McpToolException(code, decision == McpApprover.Decision.TIMEOUT
                        ? "Approval on the phone timed out; no code was generated."
                        : "Approval was denied on the phone; no code was generated.");
            }
        }

        synchronized (_lock) {
            try {
                // Re-check everything that could have changed while waiting
                // for approval: lock state, scope and the rate limit.
                McpVaultGateway.Account current = requireInScopeAccount(accountId);
                requireSupportedType(current);
                requireRateLimit(current);
                McpVaultGateway.CodeResult result;
                try {
                    result = _gateway.generateCode(accountId);
                } catch (McpToolException e) {
                    _audit.record(TOOL_GET_CODE, current.id, current.issuer, "error", e.getCode());
                    throw e;
                }
                _lastCodeAt.put(accountId, System.currentTimeMillis());
                _audit.record(TOOL_GET_CODE, current.id, current.issuer, "ok", null);
                return new JSONObject()
                        .put("account_id", current.id.toString())
                        .put("issuer", current.issuer)
                        .put("name", current.name)
                        .put("type", result.type)
                        .put("code", result.code)
                        .put("expires_in_seconds", result.expiresInSeconds != null
                                ? result.expiresInSeconds : JSONObject.NULL);
            } catch (JSONException e) {
                throw new McpToolException("internal_error", "Failed to build the code result.");
            }
        }
    }

    /** Caller must hold _lock. Audits and throws on any refusal. */
    private McpVaultGateway.Account requireInScopeAccount(UUID accountId) throws McpToolException {
        McpVaultGateway.Account account;
        try {
            account = _gateway.findAccount(accountId);
        } catch (McpToolException e) {
            _audit.record(TOOL_GET_CODE, accountId, null, "error", e.getCode());
            throw e;
        }
        if (account == null) {
            _audit.record(TOOL_GET_CODE, accountId, null, "error", "account_not_found");
            throw new McpToolException("account_not_found", "No account with id " + accountId);
        }
        if (_scopes.scopeFor(accountId) == McpScope.NEVER) {
            _audit.record(TOOL_GET_CODE, account.id, account.issuer, "denied", "not_in_scope");
            throw new McpToolException("not_in_scope",
                    "This account is not shared over MCP. Set its MCP scope to auto or approval in Aegis settings.");
        }
        return account;
    }

    private void requireSupportedType(McpVaultGateway.Account account) throws McpToolException {
        if (!"totp".equals(account.type) && !"hotp".equals(account.type)) {
            _audit.record(TOOL_GET_CODE, account.id, account.issuer, "error", "unsupported_type");
            throw new McpToolException("unsupported_type",
                    "Account type '" + account.type + "' is not supported by MCP v1 (only totp and hotp).");
        }
    }

    private void requireRateLimit(McpVaultGateway.Account account) throws McpToolException {
        Long last = _lastCodeAt.get(account.id);
        if (last != null) {
            long elapsed = System.currentTimeMillis() - last;
            if (elapsed < RATE_LIMIT_MILLIS) {
                int retryAfter = (int) Math.max(1,
                        (RATE_LIMIT_MILLIS - elapsed + 999) / 1000);
                _audit.record(TOOL_GET_CODE, account.id, account.issuer, "error", "rate_limited");
                throw new McpToolException("rate_limited",
                        "get_code is limited to once per 5 seconds per account. Retry in "
                                + retryAfter + "s.", retryAfter);
            }
        }
    }

    private static JSONObject accountJson(McpVaultGateway.Account account) throws JSONException {
        return new JSONObject()
                .put("id", account.id.toString())
                .put("issuer", account.issuer)
                .put("name", account.name)
                .put("type", account.type);
    }
}
