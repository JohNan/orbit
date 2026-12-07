package com.johnan.orbit.notification

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.johnan.orbit.state.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

/**
 * Aggregated workspace status counts displayed by [BackgroundMonitorService].
 */
data class BackgroundMonitorSummary(
    val openCount: Int,
    val workingCount: Int,
    val waitingCount: Int,
    val errorCount: Int,
) {
    /**
     * Formats a concise single-line notification summary string.
     */
    fun formatContentText(): String {
        val sessionLabel = if (openCount == 1) "1 session" else "$openCount sessions"
        val parts = mutableListOf(sessionLabel)
        if (workingCount > 0) parts.add("$workingCount working")
        if (waitingCount > 0) parts.add("$waitingCount waiting")
        if (errorCount > 0) parts.add("$errorCount error")
        if (workingCount == 0 && waitingCount == 0 && errorCount == 0) {
            parts.add("Idle")
        }
        return parts.joinToString(" · ")
    }
}

/**
 * Coordinates lifecycle and notification updates for [BackgroundMonitorService].
 */
interface BackgroundMonitorController {
    fun syncState(
        shouldRun: Boolean,
        summary: BackgroundMonitorSummary,
    )
}

/**
 * No-op [BackgroundMonitorController] for unit tests or disabled environments.
 */
object NoOpBackgroundMonitorController : BackgroundMonitorController {
    override fun syncState(
        shouldRun: Boolean,
        summary: BackgroundMonitorSummary,
    ) = Unit
}

/**
 * Android implementation of [BackgroundMonitorController] backed by [BackgroundMonitorService].
 */
class AndroidBackgroundMonitorController(
    private val context: Context,
) : BackgroundMonitorController {
    @Volatile
    private var serviceActive = false

    override fun syncState(
        shouldRun: Boolean,
        summary: BackgroundMonitorSummary,
    ) {
        if (shouldRun) {
            val intent =
                Intent(context, BackgroundMonitorService::class.java).apply {
                    action = BackgroundMonitorService.ACTION_START_OR_UPDATE
                    putExtra(BackgroundMonitorService.EXTRA_OPEN_COUNT, summary.openCount)
                    putExtra(BackgroundMonitorService.EXTRA_WORKING_COUNT, summary.workingCount)
                    putExtra(BackgroundMonitorService.EXTRA_WAITING_COUNT, summary.waitingCount)
                    putExtra(BackgroundMonitorService.EXTRA_ERROR_COUNT, summary.errorCount)
                }
            try {
                ContextCompat.startForegroundService(context, intent)
                serviceActive = true
            } catch (_: SecurityException) {
            } catch (_: IllegalStateException) {
            }
        } else if (serviceActive) {
            serviceActive = false
            runCatching {
                context.stopService(Intent(context, BackgroundMonitorService::class.java))
            }
        }
    }
}

/**
 * Foreground service maintaining a silent status notification so background workspace alerts stay responsive during Doze.
 */
class BackgroundMonitorService : Service() {
    companion object {
        const val NOTIFICATION_ID_MONITOR = 1001
        const val ACTION_START_OR_UPDATE = "com.johnan.orbit.action.START_OR_UPDATE_MONITOR"
        const val ACTION_STOP_MONITOR = "com.johnan.orbit.action.STOP_MONITOR"
        const val EXTRA_OPEN_COUNT = "extra_open_count"
        const val EXTRA_WORKING_COUNT = "extra_working_count"
        const val EXTRA_WAITING_COUNT = "extra_waiting_count"
        const val EXTRA_ERROR_COUNT = "extra_error_count"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACTION_STOP_MONITOR) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            serviceScope.launch {
                try {
                    GlobalContext
                        .getOrNull()
                        ?.getOrNull<SettingsRepository>()
                        ?.setBackgroundMonitorEnabled(false)
                } catch (_: Throwable) {
                } finally {
                    stopSelf(startId)
                }
            }
            return START_NOT_STICKY
        }

        val summary =
            BackgroundMonitorSummary(
                openCount = intent?.getIntExtra(EXTRA_OPEN_COUNT, 0) ?: 0,
                workingCount = intent?.getIntExtra(EXTRA_WORKING_COUNT, 0) ?: 0,
                waitingCount = intent?.getIntExtra(EXTRA_WAITING_COUNT, 0) ?: 0,
                errorCount = intent?.getIntExtra(EXTRA_ERROR_COUNT, 0) ?: 0,
            )

        val notificationManager =
            GlobalContext.getOrNull()?.getOrNull<SessionNotificationManager>()
                ?: SessionNotificationManager(this)
        val stopIntent =
            Intent(this, BackgroundMonitorService::class.java).apply {
                action = ACTION_STOP_MONITOR
            }
        val stopPendingIntent =
            PendingIntent.getService(
                this,
                NOTIFICATION_ID_MONITOR,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val notification = notificationManager.buildBackgroundMonitorNotification(summary, stopPendingIntent)
        val foregroundServiceType =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
            } else {
                0
            }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID_MONITOR, notification, foregroundServiceType)
        } catch (_: SecurityException) {
            stopSelf(startId)
        } catch (_: IllegalStateException) {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
