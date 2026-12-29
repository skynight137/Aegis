package com.beemdevelopment.aegis.mcp;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Separate MCP audit log: append-only JSONL in filesDir, independent of the
 * upstream Room audit log. Records time, tool, account id/issuer and the
 * outcome. It must never contain a generated code, a seed/secret or the
 * pairing token; the record() signature makes that structural.
 *
 * filesDir is not part of the upstream backup rules (the file domain only
 * includes backup/aegis.json), so the log does not reach cloud backup.
 */
public class McpAuditLog {
    public static final String FILE_NAME = "mcp-audit.jsonl";
    private static final long MAX_BYTES = 512 * 1024;
    private static final int KEEP_LINES = 500;

    private final File _file;

    public McpAuditLog(File file) {
        _file = file;
    }

    public static McpAuditLog create(Context context) {
        return new McpAuditLog(new File(context.getFilesDir(), FILE_NAME));
    }

    public File getFile() {
        return _file;
    }

    /**
     * @param result "ok", "denied" or "error"
     * @param detail stable detail code such as "vault_locked", or null
     */
    public synchronized void record(String tool, UUID accountId, String issuer,
                                    String result, String detail) {
        try {
            JSONObject entry = new JSONObject();
            entry.put("time", Instant.now().toString());
            entry.put("tool", tool);
            entry.put("account_id", accountId != null ? accountId.toString() : JSONObject.NULL);
            entry.put("issuer", issuer != null ? issuer : JSONObject.NULL);
            entry.put("result", result);
            entry.put("detail", detail != null ? detail : JSONObject.NULL);
            rotateIfNeeded();
            try (FileWriter writer = new FileWriter(_file, true)) {
                writer.write(entry.toString());
                writer.write('\n');
            }
        } catch (IOException | JSONException ignored) {
            // Auditing must never break the tool call itself.
        }
    }

    public synchronized List<String> readLines() {
        List<String> lines = new ArrayList<>();
        if (!_file.exists()) {
            return lines;
        }
        try (BufferedReader reader = new BufferedReader(new FileReader(_file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.trim().isEmpty()) {
                    lines.add(line);
                }
            }
        } catch (IOException ignored) {
            // Return what could be read.
        }
        return lines;
    }

    private void rotateIfNeeded() throws IOException {
        if (!_file.exists() || _file.length() <= MAX_BYTES) {
            return;
        }
        List<String> lines = readLines();
        int from = Math.max(0, lines.size() - KEEP_LINES);
        try (FileWriter writer = new FileWriter(_file, false)) {
            for (int i = from; i < lines.size(); i++) {
                writer.write(lines.get(i));
                writer.write('\n');
            }
        }
    }
}
