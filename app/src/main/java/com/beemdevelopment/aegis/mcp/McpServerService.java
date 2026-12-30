package com.beemdevelopment.aegis.mcp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.beemdevelopment.aegis.R;
import com.beemdevelopment.aegis.ui.PreferencesActivity;
import com.beemdevelopment.aegis.vault.VaultManager;

import java.io.IOException;

import javax.inject.Inject;

import dagger.hilt.android.AndroidEntryPoint;

/**
 * Foreground service that owns the MCP HTTP server while it is ON. Shows a
 * persistent notification with the listening port, the vault lock state and
 * a Stop action, on its own notification channel. This is separate from the
 * upstream NotificationService, which stays disabled (issue #1047).
 *
 * The service never unlocks or keeps the vault unlocked: when the vault
 * locks (for example auto-lock on minimize) the server keeps listening but
 * every tool call fails with vault_locked.
 */
@AndroidEntryPoint
public class McpServerService extends Service implements VaultManager.LockListener {
    public static final String ACTION_STOP = "com.beemdevelopment.aegis.mcp.STOP";
    public static final String ACTION_APPROVE = "com.beemdevelopment.aegis.mcp.APPROVE";
    public static final String ACTION_DENY = "com.beemdevelopment.aegis.mcp.DENY";
    public static final String EXTRA_REQUEST_ID = "request_id";

    private static final String CHANNEL_ID = "mcp_server_channel";
    private static final int NOTIFICATION_ID = 8933;

    private static volatile boolean _running;
    private static volatile int _runningPort;
    private static volatile String _lastError;

    @Inject
    VaultManager _vaultManager;

    private McpConfig _config;
    private McpApprovalManager _approvalManager;
    private McpHttpServer _server;
    private boolean _lockListenerRegistered;

    public static boolean isRunning() {
        return _running;
    }

    public static int getRunningPort() {
        return _runningPort;
    }

    @Nullable
    public static String getLastError() {
        return _lastError;
    }

    public static void start(Context context) {
        ContextCompat.startForegroundService(context,
                new Intent(context, McpServerService.class));
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, McpServerService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        _config = new McpConfig(this);
        _approvalManager = new McpApprovalManager();
        ensureChannel();
        NotificationApprover.ensureChannel(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            _config.setEnabled(false);
            stopServer();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_APPROVE.equals(action) || ACTION_DENY.equals(action)) {
            String requestId = intent.getStringExtra(EXTRA_REQUEST_ID);
            if (_approvalManager != null) {
                _approvalManager.resolve(requestId, ACTION_APPROVE.equals(action));
            }
            if (requestId != null) {
                NotificationManagerCompat.from(this)
                        .cancel(NotificationApprover.notificationId(requestId));
            }
            // Approval actions must not (re)start the server by themselves.
            if (!_running) {
                stopSelf();
                return START_NOT_STICKY;
            }
            return START_STICKY;
        }

        startServer();
        return _running ? START_STICKY : START_NOT_STICKY;
    }

    private void startServer() {
        if (_running) {
            updateNotification();
            return;
        }
        _lastError = null;
        try {
            _config.ensureToken();
        } catch (IllegalStateException e) {
            _lastError = getString(R.string.mcp_token_regenerate_failed);
            _config.setEnabled(false);
            stopSelf();
            return;
        }
        int port = _config.getPort();

        // startForeground must happen promptly after startForegroundService,
        // before the bind attempt that could fail.
        startForegroundCompat(buildNotification(port));

        McpAuditLog audit = McpAuditLog.create(this);
        McpTools tools = new McpTools(
                new VaultManagerGateway(_vaultManager),
                _config,
                new NotificationApprover(this, _approvalManager),
                audit);
        _server = new McpHttpServer(port, _config, new McpJsonRpc(tools), audit);
        try {
            _server.start();
        } catch (IOException e) {
            _lastError = getString(R.string.mcp_status_bind_failed, port);
            _config.setEnabled(false);
            _server = null;
            stopForeground(true);
            stopSelf();
            return;
        }
        _running = true;
        _runningPort = _server.getPort();
        if (!_lockListenerRegistered) {
            _vaultManager.registerLockListener(this);
            _lockListenerRegistered = true;
        }
        updateNotification();
    }

    private void stopServer() {
        if (_server != null) {
            _server.stop();
            _server = null;
        }
        _running = false;
        _runningPort = 0;
    }

    @Override
    public void onLocked(boolean userInitiated) {
        // Keep listening; tools now fail with vault_locked. Reflect the
        // state in the persistent notification.
        if (_running) {
            updateNotification();
        }
    }

    @Override
    public void onDestroy() {
        stopServer();
        if (_lockListenerRegistered) {
            _vaultManager.unregisterLockListener(this);
            _lockListenerRegistered = false;
        }
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.mcp_channel_name),
                    NotificationManager.IMPORTANCE_LOW);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification(int port) {
        Intent contentIntent = new Intent(this, PreferencesActivity.class);
        PendingIntent contentPending = PendingIntent.getActivity(this, NOTIFICATION_ID,
                contentIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, McpServerService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, NOTIFICATION_ID + 1,
                stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        boolean unlocked = _vaultManager != null && _vaultManager.isVaultLoaded();
        String text = getString(unlocked
                ? R.string.mcp_notification_text_unlocked
                : R.string.mcp_notification_text_locked, port);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_aegis_notification)
                .setContentTitle(getString(R.string.mcp_notification_title))
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setOngoing(true)
                .setContentIntent(contentPending)
                .addAction(0, getString(R.string.mcp_notification_stop), stopPending)
                .build();
    }

    private void updateNotification() {
        if (_running) {
            NotificationManagerCompat.from(this)
                    .notify(NOTIFICATION_ID, buildNotification(_runningPort));
        }
    }

    private void startForegroundCompat(Notification notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, 0);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }
}
