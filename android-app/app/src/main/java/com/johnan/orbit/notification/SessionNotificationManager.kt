package com.johnan.orbit.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.johnan.orbit.R
import com.johnan.orbit.ui.MainActivity

/**
 * Manages system notification channels and dispatches alerts when background terminal sessions require attention.
 */
class SessionNotificationManager(
    private val context: Context,
) {
    companion object {
        const val CHANNEL_ID = "session_attention"
        const val CHANNEL_NAME = "Session Alerts"
        const val CHANNEL_DESCRIPTION = "Notifications when a terminal workspace session requires user attention"

        const val CHANNEL_ID_MONITOR = "background_monitor"
        const val CHANNEL_NAME_MONITOR = "Background Monitoring"
        const val CHANNEL_DESCRIPTION_MONITOR =
            "Silent status notification keeping background workspace alerts active during Doze"

        const val ACTION_FOCUS_WORKSPACE = "com.johnan.orbit.action.FOCUS_WORKSPACE"
        const val EXTRA_WORKSPACE_ID = "extra_workspace_id"
    }

    private val notificationManager: NotificationManager? =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    init {
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = CHANNEL_DESCRIPTION
                    enableLights(true)
                    enableVibration(true)
                }
            notificationManager?.createNotificationChannel(channel)

            val monitorChannel =
                NotificationChannel(
                    CHANNEL_ID_MONITOR,
                    CHANNEL_NAME_MONITOR,
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = CHANNEL_DESCRIPTION_MONITOR
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
            notificationManager?.createNotificationChannel(monitorChannel)
        }
    }

    private fun resolveSmallIconRes(): Int =
        try {
            R.mipmap.ic_launcher
        } catch (_: Throwable) {
            android.R.drawable.ic_dialog_info
        }

    /**
     * Builds the ongoing silent foreground service notification for background workspace monitoring.
     */
    fun buildBackgroundMonitorNotification(
        summary: BackgroundMonitorSummary,
        stopPendingIntent: PendingIntent,
    ): Notification {
        val launchIntent =
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        val contentPendingIntent =
            PendingIntent.getActivity(
                context,
                BackgroundMonitorService.NOTIFICATION_ID_MONITOR,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        return NotificationCompat
            .Builder(context, CHANNEL_ID_MONITOR)
            .setSmallIcon(resolveSmallIconRes())
            .setContentTitle("Orbit Background Monitor")
            .setContentText(summary.formatContentText())
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentPendingIntent)
            .addAction(0, "Stop", stopPendingIntent)
            .build()
    }

    /**
     * Shows a system notification indicating a workspace session requires user attention.
     */
    fun showSessionAttentionNotification(
        workspaceId: String,
        title: String? = null,
        message: String? = null,
    ) {
        val notificationTitle = title?.ifBlank { null } ?: "Attention Required: $workspaceId"
        val notificationText = message?.ifBlank { null } ?: "Workspace '$workspaceId' requires your input or attention."

        val intent =
            Intent(context, MainActivity::class.java).apply {
                action = ACTION_FOCUS_WORKSPACE
                putExtra(EXTRA_WORKSPACE_ID, workspaceId)
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }

        val pendingIntent =
            PendingIntent.getActivity(
                context,
                workspaceId.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(resolveSmallIconRes())
                .setContentTitle(notificationTitle)
                .setContentText(notificationText)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)

        try {
            NotificationManagerCompat.from(context).notify(workspaceId.hashCode(), builder.build())
        } catch (_: SecurityException) {
            // Handled when POST_NOTIFICATIONS permission is not granted on Android 13+
        }
    }

    /**
     * Clears any active notification for the given [workspaceId].
     */
    fun clearSessionNotification(workspaceId: String) {
        try {
            NotificationManagerCompat.from(context).cancel(workspaceId.hashCode())
        } catch (_: Throwable) {
            // Ignored
        }
    }

    /**
     * Clears all session notifications.
     */
    fun clearAllSessionNotifications() {
        try {
            NotificationManagerCompat.from(context).cancelAll()
        } catch (_: Throwable) {
            // Ignored
        }
    }
}
