package com.antigem.vfxstudio.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.antigem.vfxstudio.MainActivity
import com.antigem.vfxstudio.R
import com.antigem.vfxstudio.data.TermuxHealth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Shared reactive bus linking the persistent Foreground Service to Compose UI tabs. */
object StudioEngineBus {
    private val _running = MutableStateFlow(false)
    val serviceRunning: StateFlow<Boolean> = _running.asStateFlow()

    private val _health = MutableStateFlow(TermuxHealth())
    val health: StateFlow<TermuxHealth> = _health.asStateFlow()

    fun setServiceRunning(active: Boolean) {
        _running.value = active
    }

    fun updateHealth(next: TermuxHealth) {
        _health.value = next
    }
}

/**
 * Persistent AntiGem-style Foreground Service watchdog:
 * - Keeps a status notification showing live Termux engine state
 * - Provides 1-tap "Start Engine" and "Stop" notification actions
 * - Polls 127.0.0.1:8765/health every 4s and publishes updates to StudioEngineBus
 */
class StudioForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = TermuxClient()
    private var pollJob: Job? = null
    private var targetBaseUrl: String = "http://127.0.0.1:8765"

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_BASE_URL)?.takeIf { it.isNotBlank() }?.let {
            targetBaseUrl = it.trimEnd('/')
        }

        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_TERMUX -> {
                TermuxBridge.runInTermux(
                    this,
                    TermuxBridge.ONE_TAP_START_SCRIPT,
                    background = true,
                    label = "Start AntiGem Engine"
                )
            }
        }

        val initialNotif = buildNotification("Checking Termux engine...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotif)
        }
        StudioEngineBus.setServiceRunning(true)
        startPolling()
        return START_STICKY
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                val h = client.checkHealth(targetBaseUrl)
                StudioEngineBus.updateHealth(h)
                val statusLine = if (h.online) {
                    "ONLINE (${h.latencyMs}ms) • ${h.mcpServers.size} MCPs • ${h.projectCount} projects"
                } else {
                    "OFFLINE — Tap Start Engine to launch Termux backend"
                }
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(statusLine))
                delay(4000L)
            }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "AntiGem VFX Engine Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Monitors the local Termux VFX & MCP engine on 127.0.0.1:8765"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val startEngineIntent = Intent(this, StudioForegroundService::class.java).apply {
            action = ACTION_START_TERMUX
        }
        val startPending = PendingIntent.getService(
            this,
            1,
            startEngineIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, StudioForegroundService::class.java).apply {
            action = ACTION_STOP_SERVICE
        }
        val stopPending = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("AntiGem VFX Studio Service")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, "Start Engine", startPending)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    override fun onDestroy() {
        pollJob?.cancel()
        scope.cancel()
        StudioEngineBus.setServiceRunning(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "antigem_vfx_engine_watchdog"
        const val NOTIFICATION_ID = 8765
        const val EXTRA_BASE_URL = "extra_base_url"
        const val ACTION_START_TERMUX = "com.antigem.vfxstudio.action.START_TERMUX"
        const val ACTION_STOP_SERVICE = "com.antigem.vfxstudio.action.STOP_SERVICE"

        fun start(context: Context, baseUrl: String) {
            val intent = Intent(context, StudioForegroundService::class.java).apply {
                putExtra(EXTRA_BASE_URL, baseUrl)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, StudioForegroundService::class.java).apply {
                action = ACTION_STOP_SERVICE
            }
            context.startService(intent)
        }
    }
}
