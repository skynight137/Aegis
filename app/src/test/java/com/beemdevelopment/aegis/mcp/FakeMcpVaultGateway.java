package com.beemdevelopment.aegis.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Hand-written fake (no Mockito in this codebase) for MCP tool tests. */
class FakeMcpVaultGateway implements McpVaultGateway {
    boolean unlocked = true;
    final Map<UUID, Account> accounts = new LinkedHashMap<>();
    final Map<UUID, String> codes = new LinkedHashMap<>();
    int generateCount = 0;

    Account add(String issuer, String name, String type, String code) {
        Account account = new Account(UUID.randomUUID(), issuer, name, type);
        accounts.put(account.id, account);
        codes.put(account.id, code);
        return account;
    }

    @Override
    public boolean isUnlocked() {
        return unlocked;
    }

    @Override
    public List<Account> listAccounts() throws McpToolException {
        if (!unlocked) {
            throw McpToolException.vaultLocked();
        }
        return new ArrayList<>(accounts.values());
    }

    @Override
    public Account findAccount(UUID accountId) throws McpToolException {
        if (!unlocked) {
            throw McpToolException.vaultLocked();
        }
        return accounts.get(accountId);
    }

    @Override
    public CodeResult generateCode(UUID accountId) throws McpToolException {
        if (!unlocked) {
            throw McpToolException.vaultLocked();
        }
        Account account = accounts.get(accountId);
        if (account == null) {
            throw new McpToolException("account_not_found", "No such account");
        }
        if (!"totp".equals(account.type) && !"hotp".equals(account.type)) {
            throw new McpToolException("unsupported_type", "Unsupported type");
        }
        generateCount++;
        Integer expires = "hotp".equals(account.type) ? null : 17;
        return new CodeResult(codes.get(accountId), expires, account.type);
    }
}
