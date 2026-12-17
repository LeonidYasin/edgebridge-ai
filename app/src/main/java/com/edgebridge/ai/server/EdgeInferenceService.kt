package com.edgebridge.ai.server

import android.app.ActivityManager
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
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.edgebridge.ai.EdgeBridgeApp
import com.edgebridge.ai.MainActivity
import com.edgebridge.ai.R
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class LocalServerStatus(
    val isRunning: Boolean = false,
    val boundUrl: String? = null,
    val error: String? = null,
)

class EdgeInferenceService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopServerAndSelf()
                return START_NOT_STICKY
            }
            else -> startServerIfNeeded()
        }
        return START_STICKY
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val app = application as? EdgeBridgeApp ?: return
        serviceScope.launch {
            app.container.coordinator.trimMemory(level)
        }
    }

    override fun onDestroy() {
        stopServerInternal()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startServerIfNeeded() {
        val app = application as EdgeBridgeApp
        val container = app.container
        val config = container.serverConfigStore.config.value

        val notification = buildNotification("Starting ${config.baseUrl()}…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (server != null) return

        acquireWakeLock()
        val deps = OpenAiServerDependencies(
            coordinator = container.coordinator,
            modelsProvider = { container.modelRegistryStore.models.value },
            configProvider = { container.serverConfigStore.config.value },
            logStore = container.serverLogStore,
            memoryProvider = { readDeviceMemorySnapshot(this) },
            knowledgeStore = container.knowledgeStore,
            downloadsExporter = container.downloadsExporter,
        )

        serviceScope.launch {
            try {
                val created = embeddedServer(
                    CIO,
                    port = config.port,
                    host = config.bindHost,
                ) {
                    configureOpenAiModule(deps)
                }
                created.start(wait = false)
                server = created
                _status.value = LocalServerStatus(
                    isRunning = true,
                    boundUrl = config.baseUrl(),
                    error = null,
                )
                updateNotification("Listening on ${config.baseUrl()}")
            } catch (t: Throwable) {
                _status.value = LocalServerStatus(
                    isRunning = false,
                    boundUrl = null,
                    error = t.message ?: "Failed to bind local OpenAI server",
                )
                stopSelf()
            }
        }
    }

    private fun stopServerAndSelf() {
        stopServerInternal()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopServerInternal() {
        runCatching { server?.stop(gracePeriodMillis = 300, timeoutMillis = 1500) }
        server = null
        releaseWakeLock()
        _status.value = LocalServerStatus(isRunning = false, boundUrl = null, error = null)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EdgeBridgeAI::ServerWakeLock").apply {
            setReferenceCounted(false)
            acquire(12 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "EdgeBridge AI Local Server",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps the local OpenAI-compatible inference endpoint running."
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(contentText: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, EdgeInferenceService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("EdgeBridge AI OpenAI Server")
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "edgebridge_server_channel"
        const val NOTIFICATION_ID = 4101
        const val ACTION_START = "com.edgebridge.ai.action.START_SERVER"
        const val ACTION_STOP = "com.edgebridge.ai.action.STOP_SERVER"

        private val _status = MutableStateFlow(LocalServerStatus())
        val status: StateFlow<LocalServerStatus> = _status.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, EdgeInferenceService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, EdgeInferenceService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun readDeviceMemorySnapshot(context: Context): MemorySnapshotMb {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val info = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(info)
            val mb = 1024L * 1024L
            return MemorySnapshotMb(
                availableMb = info.availMem / mb,
                totalMb = info.totalMem / mb,
            )
        }
    }
}
