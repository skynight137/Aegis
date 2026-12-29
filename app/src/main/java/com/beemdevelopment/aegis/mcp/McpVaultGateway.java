package com.beemdevelopment.aegis.mcp;

import java.util.List;
import java.util.UUID;

/**
 * Thin seam between the MCP tools and the Aegis vault. The production
 * implementation wraps VaultManager; unit tests use a hand-written fake.
 * Only metadata and generated codes cross this interface, never secrets.
 */
public interface McpVaultGateway {
    boolean isUnlocked();

    /** Snapshot of account metadata. Throws vault_locked when locked. */
    List<Account> listAccounts() throws McpToolException;

    /** Metadata for one account, or null when it does not exist. */
    Account findAccount(UUID accountId) throws McpToolException;

    /**
     * Generates the current code for an account. Only TOTP and HOTP are
     * supported in v1; other types throw unsupported_type. For HOTP the
     * counter is incremented and the vault saved before returning, so a
     * code can never be replayed.
     */
    CodeResult generateCode(UUID accountId) throws McpToolException;

    class Account {
        public final UUID id;
        public final String issuer;
        public final String name;
        public final String type;

        public Account(UUID id, String issuer, String name, String type) {
            this.id = id;
            this.issuer = issuer != null ? issuer : "";
            this.name = name != null ? name : "";
            this.type = type != null ? type : "";
        }
    }

    class CodeResult {
        public final String code;
        /** Seconds until the code rotates; null for HOTP (no expiry). */
        public final Integer expiresInSeconds;
        public final String type;

        public CodeResult(String code, Integer expiresInSeconds, String type) {
            this.code = code;
            this.expiresInSeconds = expiresInSeconds;
            this.type = type;
        }
    }
}
