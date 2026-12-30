package com.beemdevelopment.aegis.mcp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.UUID;

@RunWith(RobolectricTestRunner.class)
public class McpConfigTest {
    private McpConfig _config;

    @Before
    public void setUp() {
        Context context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences(McpConfig.PREFS_NAME, Context.MODE_PRIVATE)
                .edit().clear().commit();
        _config = new McpConfig(context);
    }

    @Test
    public void testDefaultsOffNeverDefaultPort() {
        assertFalse(_config.isEnabled());
        assertEquals(McpConfig.DEFAULT_PORT, _config.getPort());
        assertEquals(McpScope.NEVER, _config.scopeFor(UUID.randomUUID()));
    }

    @Test
    public void testPortValidation() {
        _config.setPort(1024);
        assertEquals(1024, _config.getPort());
        _config.setPort(65535);
        assertEquals(65535, _config.getPort());
        for (int invalid : new int[]{0, 80, 1023, 65536, -1}) {
            try {
                _config.setPort(invalid);
                fail("Port " + invalid + " should be rejected");
            } catch (IllegalArgumentException expected) {
            }
        }
        assertEquals(65535, _config.getPort());
    }

    @Test
    public void testTokenGenerationAndRegeneration() {
        String token = _config.ensureToken();
        // 32 random bytes, base64url without padding.
        assertTrue(token.length() >= 40);
        assertEquals(token, _config.ensureToken());
        assertTrue(_config.tokenMatches(token));
        assertFalse(_config.tokenMatches("wrong"));
        assertFalse(_config.tokenMatches(null));
        assertFalse(_config.tokenMatches(""));

        String regenerated = _config.regenerateToken();
        assertNotEquals(token, regenerated);
        assertFalse("old token must stop working immediately", _config.tokenMatches(token));
        assertTrue(_config.tokenMatches(regenerated));
    }

    @Test
    public void testTokenSurvivesNewInstance() {
        // Regression: token writes must be synchronous (commit), so a
        // copied token still authenticates after the process dies before
        // an async apply() flush. A fresh instance reads the same prefs.
        Context context = ApplicationProvider.getApplicationContext();
        String token = _config.ensureToken();
        assertTrue(new McpConfig(context).tokenMatches(token));
        String regenerated = _config.regenerateToken();
        McpConfig fresh = new McpConfig(context);
        assertFalse(fresh.tokenMatches(token));
        assertTrue(fresh.tokenMatches(regenerated));
        assertEquals(regenerated, fresh.ensureToken());
    }

    @Test
    public void testFingerprintChangesOnRegenerate() {
        assertEquals("none", McpConfig.fingerprint(null));
        assertEquals("none", _config.storedTokenFingerprint());
        String token = _config.ensureToken();
        String fp = McpConfig.fingerprint(token);
        assertEquals(8, fp.length());
        assertEquals(fp, _config.storedTokenFingerprint());
        assertFalse(fp.contains(token));
        assertTrue(_config.tokenUpdatedAt() > 0);

        String regenerated = _config.regenerateToken();
        assertNotEquals(fp, McpConfig.fingerprint(regenerated));
        assertEquals(McpConfig.fingerprint(regenerated),
                _config.storedTokenFingerprint());
        assertEquals(regenerated, _config.storedToken());
    }

    @Test
    public void testScopeRoundTrip() {
        UUID id = UUID.randomUUID();
        _config.setScope(id, McpScope.AUTO);
        assertEquals(McpScope.AUTO, _config.scopeFor(id));
        _config.setScope(id, McpScope.APPROVAL);
        assertEquals(McpScope.APPROVAL, _config.scopeFor(id));
        _config.setScope(id, McpScope.NEVER);
        assertEquals(McpScope.NEVER, _config.scopeFor(id));
        assertEquals(McpScope.NEVER, _config.scopeFor(UUID.randomUUID()));
    }
}
