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
    private static final long MAX_BYTES = 1024 * 1024;
    private static final int MAX_LINES = 1000;
    private static final int KEEP_LINES = 1000;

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

    /** Deletes the whole log. Returns true when nothing remains. */
    public synchronized boolean clear() {
        return !_file.exists() || _file.delete();
    }

    public synchronized long sizeBytes() {
        return _file.exists() ? _file.length() : 0;
    }

    /**
     * Last {@code limit} lines, newest last, reading only the tail of the
     * file so a large log never blocks the UI thread with a full read.
     */
    public synchronized List<String> readTail(int limit) {
        List<String> lines = new ArrayList<>();
        if (!_file.exists() || _file.length() == 0) {
            return lines;
        }
        long tailBytes = Math.min(_file.length(), 256 * 1024);
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(_file, "r")) {
            raf.seek(_file.length() - tailBytes);
            if (tailBytes < _file.length()) {
                raf.readLine(); // drop partial first line
            }
            String line;
            while ((line = raf.readLine()) != null) {
                if (!line.trim().isEmpty()) {
                    lines.add(new String(line.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1),
                            java.nio.charset.StandardCharsets.UTF_8));
                }
            }
        } catch (IOException ignored) {
        }
        if (lines.size() > limit) {
            return new ArrayList<>(lines.subList(lines.size() - limit, lines.size()));
        }
        return lines;
    }

    /** Total entry count without loading line contents into the UI. */
    public synchronized int countLines() {
        if (!_file.exists()) {
            return 0;
        }
        int count = 0;
        try (java.io.BufferedInputStream in =
                     new java.io.BufferedInputStream(new java.io.FileInputStream(_file))) {
            int b;
            while ((b = in.read()) != -1) {
                if (b == '\n') {
                    count++;
                }
            }
        } catch (IOException ignored) {
        }
        return count;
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
        if (!_file.exists()
                || (_file.length() <= MAX_BYTES && countLines() <= MAX_LINES)) {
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
