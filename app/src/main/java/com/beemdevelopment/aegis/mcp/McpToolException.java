package com.beemdevelopment.aegis.mcp;

/**
 * A tool-level failure with a stable machine-readable code (for example
 * "vault_locked", "not_in_scope", "rate_limited"). Surfaced to MCP clients
 * as an isError tool result, never as a stack trace.
 */
public class McpToolException extends Exception {
    private final String _code;
    private final Integer _retryAfterSeconds;

    public McpToolException(String code, String message) {
        this(code, message, null);
    }

    public McpToolException(String code, String message, Integer retryAfterSeconds) {
        super(message);
        _code = code;
        _retryAfterSeconds = retryAfterSeconds;
    }

    public String getCode() {
        return _code;
    }

    public Integer getRetryAfterSeconds() {
        return _retryAfterSeconds;
    }

    public static McpToolException vaultLocked() {
        return new McpToolException("vault_locked",
                "The Aegis vault is locked. Unlock Aegis on the phone and retry.");
    }
}
