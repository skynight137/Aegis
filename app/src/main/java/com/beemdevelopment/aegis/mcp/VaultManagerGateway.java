package com.beemdevelopment.aegis.mcp;

import com.beemdevelopment.aegis.otp.HotpInfo;
import com.beemdevelopment.aegis.otp.OtpInfo;
import com.beemdevelopment.aegis.otp.OtpInfoException;
import com.beemdevelopment.aegis.otp.TotpInfo;
import com.beemdevelopment.aegis.vault.VaultEntry;
import com.beemdevelopment.aegis.vault.VaultManager;
import com.beemdevelopment.aegis.vault.VaultRepositoryException;

import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.UUID;

/**
 * McpVaultGateway over the upstream VaultManager. Vault access is not
 * synchronized upstream, so callers (McpTools) serialize tool calls on one
 * lock; this class additionally snapshots the entry list and re-checks the
 * lock state before handing out a code, because the vault can be locked
 * from the UI thread at any moment. There is no bypass: locked vault means
 * every call fails with vault_locked.
 */
public class VaultManagerGateway implements McpVaultGateway {
    private final VaultManager _vaultManager;

    public VaultManagerGateway(VaultManager vaultManager) {
        _vaultManager = vaultManager;
    }

    @Override
    public boolean isUnlocked() {
        return _vaultManager.isVaultLoaded();
    }

    @Override
    public List<Account> listAccounts() throws McpToolException {
        List<Account> accounts = new ArrayList<>();
        for (VaultEntry entry : snapshotEntries()) {
            accounts.add(toAccount(entry));
        }
        return accounts;
    }

    @Override
    public Account findAccount(UUID accountId) throws McpToolException {
        VaultEntry entry = findEntry(accountId);
        return entry != null ? toAccount(entry) : null;
    }

    @Override
    public CodeResult generateCode(UUID accountId) throws McpToolException {
        VaultEntry entry = findEntry(accountId);
        if (entry == null) {
            throw new McpToolException("account_not_found", "No account with id " + accountId);
        }

        OtpInfo info = entry.getInfo();
        String type = info.getTypeId();
        try {
            if (TotpInfo.ID.equals(type)) {
                String code = info.getOtp();
                long millis = ((TotpInfo) info).getMillisTillNextRotation();
                int expires = (int) Math.max(1, (millis + 999) / 1000);
                requireStillUnlocked();
                return new CodeResult(code, expires, type);
            }
            if (HotpInfo.ID.equals(type)) {
                // Same pattern as the upstream UI (EntryAdapter): generate
                // from the current counter, then increment and save, so the
                // returned code is single-use. If saving fails the code is
                // not returned at all.
                String code = info.getOtp();
                requireStillUnlocked();
                ((HotpInfo) info).incrementCounter();
                try {
                    _vaultManager.saveAndBackup();
                } catch (VaultRepositoryException e) {
                    throw new McpToolException("save_failed",
                            "The HOTP counter could not be saved, so no code was returned.");
                }
                requireStillUnlocked();
                return new CodeResult(code, null, type);
            }
        } catch (OtpInfoException e) {
            throw new McpToolException("generation_failed", "Code generation failed for this account.");
        }

        // steam / motp / yandex are deliberately not served in v1.
        throw new McpToolException("unsupported_type",
                "Account type '" + type + "' is not supported by MCP v1 (only totp and hotp).");
    }

    private List<VaultEntry> snapshotEntries() throws McpToolException {
        if (!isUnlocked()) {
            throw McpToolException.vaultLocked();
        }
        try {
            return new ArrayList<>(_vaultManager.getVault().getEntries());
        } catch (IllegalStateException | ConcurrentModificationException e) {
            throw McpToolException.vaultLocked();
        }
    }

    private VaultEntry findEntry(UUID accountId) throws McpToolException {
        if (!isUnlocked()) {
            throw McpToolException.vaultLocked();
        }
        try {
            return _vaultManager.getVault().getEntryByUUID(accountId);
        } catch (IllegalStateException e) {
            throw McpToolException.vaultLocked();
        }
    }

    private void requireStillUnlocked() throws McpToolException {
        if (!isUnlocked()) {
            throw McpToolException.vaultLocked();
        }
    }

    private static Account toAccount(VaultEntry entry) {
        return new Account(entry.getUUID(), entry.getIssuer(), entry.getName(),
                entry.getInfo().getTypeId());
    }
}
