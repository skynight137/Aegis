package com.beemdevelopment.aegis.mcp;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Map;
import java.util.UUID;

/**
 * MCP configuration, stored in its own SharedPreferences file ("mcp") so the
 * vault format and upstream preferences stay untouched.
 *
 * The pairing token lives here too. Upstream backup rules include the whole
 * sharedpref domain, so the fork adds an explicit exclude for "mcp.xml" in
 * backup_rules.xml / backup_rules_old.xml: the token (and scope config) must
 * never reach Android cloud backup or device transfer.
 */
public class McpConfig implements McpTools.ScopeProvider, McpHttpServer.TokenChecker {
    public static final String PREFS_NAME = "mcp";
    public static final int DEFAULT_PORT = 8933;
    public static final int MIN_PORT = 1024;
    public static final int MAX_PORT = 65535;

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_PORT = "port";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_TOKEN_UPDATED_AT = "token_updated_at";
    private static final String KEY_SCOPE_PREFIX = "scope_";
    private static final int TOKEN_BYTES = 32;

    // UI and service hold separate McpConfig instances; token writes
    // must serialize across instances, not just within one, or an
    // ensureToken race can overwrite a just-copied token.
    private static final Object TOKEN_LOCK = new Object();

    private final SharedPreferences _prefs;

    public McpConfig(Context context) {
        _prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public boolean isEnabled() {
        return _prefs.getBoolean(KEY_ENABLED, false);
    }

    public void setEnabled(boolean enabled) {
        _prefs.edit().putBoolean(KEY_ENABLED, enabled).commit();
    }

    public static boolean isValidPort(int port) {
        return port >= MIN_PORT && port <= MAX_PORT;
    }

    public int getPort() {
        int port = _prefs.getInt(KEY_PORT, DEFAULT_PORT);
        return isValidPort(port) ? port : DEFAULT_PORT;
    }

    public void setPort(int port) {
        if (!isValidPort(port)) {
            throw new IllegalArgumentException("Port must be between " + MIN_PORT + " and " + MAX_PORT);
        }
        _prefs.edit().putInt(KEY_PORT, port).commit();
    }

    /**
     * Returns the pairing token, generating a strong random one on first use.
     * Callers must never display it as text; copy/QR/regenerate only.
     */
    public String ensureToken() {
        synchronized (TOKEN_LOCK) {
            String token = _prefs.getString(KEY_TOKEN, null);
            if (token == null || token.isEmpty()) {
                token = generateToken();
                writeTokenVerified(token, null);
            }
            return token;
        }
    }

    /**
     * Regenerates and verifies by readback: commit() result checked, the
     * stored value must equal the new token and differ from the old one.
     * Throws instead of letting the UI toast a false success (live bug:
     * token stayed the same / auth kept failing with no visible error).
     */
    public String regenerateToken() {
        synchronized (TOKEN_LOCK) {
            String old = _prefs.getString(KEY_TOKEN, null);
            String token = generateToken();
            while (token.equals(old)) {
                token = generateToken();
            }
            writeTokenVerified(token, old);
            return token;
        }
    }

    private void writeTokenVerified(String token, String old) {
        boolean committed = _prefs.edit()
                .putString(KEY_TOKEN, token)
                .putLong(KEY_TOKEN_UPDATED_AT, System.currentTimeMillis())
                .commit();
        String readback = _prefs.getString(KEY_TOKEN, null);
        if (!committed || !token.equals(readback) || token.equals(old)) {
            throw new IllegalStateException("Pairing token could not be saved");
        }
    }

    /** Stored token, or null when none was generated yet. Never display it. */
    public String storedToken() {
        String token = _prefs.getString(KEY_TOKEN, null);
        return token == null || token.isEmpty() ? null : token;
    }

    /** Epoch millis of the last token write, 0 when unknown. */
    public long tokenUpdatedAt() {
        return _prefs.getLong(KEY_TOKEN_UPDATED_AT, 0);
    }

    /**
     * Short non-secret fingerprint (first 8 hex of SHA-256) so the user
     * can see the token changed after regenerate and compare the UI
     * fingerprint against the one the server reports in the audit log,
     * without ever showing the token itself.
     */
    public static String fingerprint(String token) {
        if (token == null || token.isEmpty()) {
            return "none";
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(8);
            for (int i = 0; i < 4; i++) {
                out.append(String.format("%02x", hash[i]));
            }
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            return "unknown";
        }
    }

    @Override
    public String storedTokenFingerprint() {
        return fingerprint(storedToken());
    }

    private static String generateToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        new SecureRandom().nextBytes(bytes);
        return Base64.encodeToString(bytes, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    @Override
    public boolean tokenMatches(String presented) {
        if (presented == null || presented.isEmpty()) {
            return false;
        }
        String stored = _prefs.getString(KEY_TOKEN, null);
        if (stored == null || stored.isEmpty()) {
            return false;
        }
        // Constant-time comparison; the stored token is read on every request
        // so regenerating it takes effect immediately, without a restart.
        return MessageDigest.isEqual(
                stored.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public McpScope scopeFor(UUID accountId) {
        return McpScope.fromConfigValue(_prefs.getString(KEY_SCOPE_PREFIX + accountId, null));
    }

    public void setScope(UUID accountId, McpScope scope) {
        _prefs.edit().putString(KEY_SCOPE_PREFIX + accountId, scope.toConfigValue()).commit();
    }

    /** Batch scope write: one synchronous commit for bulk picker actions. */
    public void setScopes(Map<UUID, McpScope> scopes) {
        SharedPreferences.Editor editor = _prefs.edit();
        for (Map.Entry<UUID, McpScope> entry : scopes.entrySet()) {
            editor.putString(KEY_SCOPE_PREFIX + entry.getKey(),
                    entry.getValue().toConfigValue());
        }
        editor.commit();
    }
}
