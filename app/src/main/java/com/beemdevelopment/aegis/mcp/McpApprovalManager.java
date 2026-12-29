package com.beemdevelopment.aegis.mcp;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Tracks pending approval requests so the notification actions (delivered to
 * McpServerService) can resolve the request a server thread is waiting on.
 */
public class McpApprovalManager {
    private static class Pending {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile boolean approved;
    }

    private final ConcurrentHashMap<String, Pending> _pending = new ConcurrentHashMap<>();

    public String create() {
        String id = UUID.randomUUID().toString();
        _pending.put(id, new Pending());
        return id;
    }

    /** Blocks until resolve() is called for id or the timeout passes. */
    public McpApprover.Decision await(String id, long timeoutMillis) {
        Pending pending = _pending.get(id);
        if (pending == null) {
            return McpApprover.Decision.DENIED;
        }
        try {
            if (!pending.latch.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
                return McpApprover.Decision.TIMEOUT;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return McpApprover.Decision.DENIED;
        } finally {
            _pending.remove(id);
        }
        return pending.approved ? McpApprover.Decision.APPROVED : McpApprover.Decision.DENIED;
    }

    /** @return true when a waiting request was resolved */
    public boolean resolve(String id, boolean approved) {
        if (id == null) {
            return false;
        }
        Pending pending = _pending.get(id);
        if (pending == null) {
            return false;
        }
        pending.approved = approved;
        pending.latch.countDown();
        return true;
    }
}
