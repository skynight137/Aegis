package com.beemdevelopment.aegis.mcp;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.beemdevelopment.aegis.R;
import com.beemdevelopment.aegis.ui.PreferencesActivity;

/**
 * McpApprover that posts a high-priority notification with Approve/Deny
 * actions. The actions are delivered to McpServerService, which resolves
 * the pending request in McpApprovalManager. Requests time out after
 * {@link #TIMEOUT_MILLIS}; timeout and deny both refuse the code.
 */
public class NotificationApprover implements McpApprover {
    public static final String CHANNEL_ID = "mcp_approval_channel";
    public static final long TIMEOUT_MILLIS = 60_000;

    private final Context _context;
    private final McpApprovalManager _manager;

    public NotificationApprover(Context context, McpApprovalManager manager) {
        _context = context.getApplicationContext();
        _manager = manager;
    }

    public static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.mcp_approval_channel_name),
                    NotificationManager.IMPORTANCE_HIGH);
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    public static int notificationId(String requestId) {
        return 9000 + Math.abs(requestId.hashCode() % 1000);
    }

    @Override
    public Decision requestApproval(McpVaultGateway.Account account) {
        if (!NotificationManagerCompat.from(_context).areNotificationsEnabled()) {
            // The user could never see the request; refuse immediately
            // instead of hanging until the timeout.
            return Decision.DENIED;
        }

        String requestId = _manager.create();
        ensureChannel(_context);

        String label = account.issuer.isEmpty() ? account.name
                : account.issuer + " (" + account.name + ")";
        Intent contentIntent = new Intent(_context, PreferencesActivity.class);
        PendingIntent contentPending = PendingIntent.getActivity(_context,
                notificationId(requestId), contentIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(_context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_aegis_notification)
                .setContentTitle(_context.getString(R.string.mcp_approval_title))
                .setContentText(_context.getString(R.string.mcp_approval_text, label))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setAutoCancel(false)
                .setOngoing(true)
                .setTimeoutAfter(TIMEOUT_MILLIS)
                .setContentIntent(contentPending)
                .addAction(0, _context.getString(R.string.mcp_approval_approve),
                        actionIntent(requestId, true))
                .addAction(0, _context.getString(R.string.mcp_approval_deny),
                        actionIntent(requestId, false));

        NotificationManagerCompat.from(_context)
                .notify(notificationId(requestId), builder.build());
        try {
            return _manager.await(requestId, TIMEOUT_MILLIS);
        } finally {
            NotificationManagerCompat.from(_context).cancel(notificationId(requestId));
        }
    }

    private PendingIntent actionIntent(String requestId, boolean approve) {
        Intent intent = new Intent(_context, McpServerService.class);
        intent.setAction(approve ? McpServerService.ACTION_APPROVE : McpServerService.ACTION_DENY);
        intent.putExtra(McpServerService.EXTRA_REQUEST_ID, requestId);
        int requestCode = notificationId(requestId) * 2 + (approve ? 1 : 0);
        return PendingIntent.getService(_context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
