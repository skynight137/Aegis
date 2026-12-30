package com.beemdevelopment.aegis.mcp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileWriter;
import java.util.List;
import java.util.UUID;

public class McpAuditLogTest {
    @Rule
    public TemporaryFolder _tmp = new TemporaryFolder();

    private McpAuditLog _log;

    @Before
    public void setUp() throws Exception {
        _log = new McpAuditLog(new File(_tmp.newFolder(), "mcp-audit.jsonl"));
    }

    @Test
    public void testCapTrimsOldest() throws Exception {
        // Pre-fill past the 1000-entry cap, then one more record rotates.
        try (FileWriter writer = new FileWriter(_log.getFile())) {
            for (int i = 0; i < 1500; i++) {
                writer.write("{\"tool\":\"old\",\"i\":" + i + "}\n");
            }
        }
        _log.record("get_code", UUID.randomUUID(), "Issuer", "ok", null);
        assertTrue(_log.countLines() <= 1001);
        List<String> tail = _log.readTail(5);
        assertEquals(5, tail.size());
        assertTrue(tail.get(4).contains("get_code"));
    }

    @Test
    public void testClearAndTail() {
        for (int i = 0; i < 10; i++) {
            _log.record("list_accounts", null, null, "ok", null);
        }
        assertEquals(10, _log.countLines());
        assertEquals(3, _log.readTail(3).size());
        assertTrue(_log.sizeBytes() > 0);
        assertTrue(_log.clear());
        assertEquals(0, _log.countLines());
        assertTrue(_log.readTail(100).isEmpty());
        assertFalse(_log.getFile().exists());
    }
}
