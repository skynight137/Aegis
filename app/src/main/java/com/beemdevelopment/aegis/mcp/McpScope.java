package com.beemdevelopment.aegis.mcp;

import java.util.Locale;

/**
 * Per-account MCP access scope. The default for every account (including
 * accounts added after MCP was configured) is {@link #NEVER}: an account is
 * only reachable through MCP after the user explicitly opts it in.
 */
public enum McpScope {
    AUTO,
    APPROVAL,
    NEVER;

    public String toConfigValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static McpScope fromConfigValue(String value) {
        if (value != null) {
            for (McpScope scope : values()) {
                if (scope.toConfigValue().equals(value)) {
                    return scope;
                }
            }
        }
        return NEVER;
    }
}
