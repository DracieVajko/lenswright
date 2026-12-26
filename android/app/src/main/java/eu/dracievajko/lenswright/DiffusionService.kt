package eu.dracievajko.lenswright

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat

/**
 * ForegroundService keeping the Ktor server alive.
 * The notification shows the real state (port + mode) and offers
 * Stop / Restart / Open. A watchdog restarts the HTTP server if it stops
 * answering while the process is still alive.
 */
class DiffusionService : Service() {
    companion object {
        const val ACTION_STOP = "eu.dracievajko.lenswright.STOP"
        const val ACTION_RESTART = "eu.dracievajko.lenswright.RESTART"
        private const val ACTION_WIFI_LOCK = "eu.dracievajko.lenswright.WIFI_LOCK"
        private const val CHANNEL = "srv"
        private const val NOTIFICATION_ID = 1

        /** Why the last start failed, or empty. Shown on the Overview screen. */
        @Volatile
        var lastError: String = ""
            private set

        @Volatile
        private var instance: DiffusionService? = null

        /** Rebind with a new token; does nothing when the server is off. */
        fun restartIfRunning(ctx: Context) {
            if (isRunning) ctx.startService(Intent(ctx, DiffusionService::class.java).setAction(ACTION_RESTART))
        }

        fun applyWifiLock(ctx: Context) {
            if (isRunning) ctx.startService(Intent(ctx, DiffusionService::class.java).setAction(ACTION_WIFI_LOCK))
        }

        /**
         * Android lets a background app use the microphone, and any app capture
         * device audio, only while a foreground service of that type runs. Call
         * it after the permission or the capture consent was granted.
         */
        fun promoteForLive(microphone: Boolean, projection: Boolean): Boolean =
            instance?.promote(microphone, projection) ?: false
        private const val WATCHDOG_MS = 60_000L

        /** Process-wide view of the server service, for task lifecycle logic. */
        @Volatile
        var isRunning: Boolean = false
            private set
    }

    @Volatile private var server: ApiServer? = null
    private val serverLock = Any()
    private val watchdog = Handler(Looper.getMainLooper())
    private var failures = 0
    private var wifiLock: WifiManager.WifiLock? = null

    private val watchdogTask = object : Runnable {
        override fun run() {
            if (server != null) checkHealth()
            watchdog.postDelayed(this, WATCHDOG_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Live capture is owned by this service so it survives backgrounding.
        LiveCapture.attach(applicationContext)
        val ch = NotificationChannel(CHANNEL, getString(R.string.channel_server), NotificationManager.IMPORTANCE_LOW)
        ch.description = getString(R.string.channel_server_description)
        ch.setShowBadge(false)
        notifications().createNotificationChannel(ch)
        try {
            startWithType(buildNotification())
        } catch (e: Throwable) {
            // Android 12+ forbids promoting a service to foreground when the app
            // was started from the background (adb, widgets, automation):
            //   ForegroundServiceStartNotAllowedException
            // The server is still useful without the notification, so keep
            // running instead of taking the process down with it.
            android.util.Log.w("DiffusionService", "startForeground not allowed: ${e.message}")
        }
        acquireWifiLockIfEnabled()
        watchdog.postDelayed(watchdogTask, WATCHDOG_MS)
    }

    /**
     * Start as a dataSync foreground service only. Passing no type uses every
     * type declared in the manifest, which requires media-projection consent
     * and made startForeground fail (server never started).
     */
    private fun startWithType(notification: Notification, extraTypes: Int = 0) {
        startForeground(NOTIFICATION_ID, notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or extraTypes)
    }

    private fun promote(microphone: Boolean, projection: Boolean): Boolean {
        var types = 0
        if (microphone && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (projection) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        return try {
            startWithType(buildNotification(), types)
            true
        } catch (e: Exception) {
            ConsoleLogger.log(ConsoleLogger.Level.WARN, "live", "foreground type refused: ${e.message}")
            false
        }
    }

    private fun notifications() = getSystemService(NOTIFICATION_SERVICE) as NotificationManager

    private fun openIntent(): PendingIntent = PendingIntent.getActivity(
        this, 10,
        Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun serviceIntent(action: String, code: Int): PendingIntent =
        PendingIntent.getService(
            this, code, Intent(this, DiffusionService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.server_running))
            .setContentText(getString(
                if (AppConfig.authToken.isBlank()) R.string.notification_server_private
                else R.string.notification_server_lan))
            .setSmallIcon(R.drawable.ic_server)
            .setOngoing(true)
            .setContentIntent(openIntent())
            .addAction(0, getString(R.string.action_restart), serviceIntent(ACTION_RESTART, 11))
            .addAction(0, getString(R.string.btn_stop), serviceIntent(ACTION_STOP, 12))
            .build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                ConsoleLogger.log(ConsoleLogger.Level.BTN, "server", "stop from notification")
                AppConfig.prefs(this).edit().putBoolean(ServerMode.LAST_RUNNING, false).apply()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_WIFI_LOCK -> {
                releaseWifiLock()
                acquireWifiLockIfEnabled()
                return START_STICKY
            }
            ACTION_RESTART -> if (server != null) {
                ConsoleLogger.log(ConsoleLogger.Level.BTN, "server", "restart from notification")
                restartServer()
            }
        }
        // Every startForegroundService() call must be answered by startForeground(),
        // including a second one while the service is already running. Without this
        // Android throws ForegroundServiceDidNotStartInTimeException and kills the
        // whole process (observed on the V2415 while a transcription was in flight).
        val notification = buildNotification()
        try {
            startWithType(notification)
        } catch (e: Throwable) {
            android.util.Log.w("DiffusionService", "startForeground failed: ${e.message}")
            if (server == null) {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (server == null) startServer()
        return START_STICKY
    }

    /** Bind on a background thread: a busy port must be reported, not crash the app. */
    private fun startServer() {
        isRunning = true
        Thread {
            synchronized(serverLock) { if (server == null) bind() }
        }.start()
    }

    /** Call with [serverLock] held. */
    private fun bind() {
        val api = ApiServer(AppGraph.manager, ModelDownloader(this), applicationContext)
        try {
            api.start(wait = false)
            server = api
            lastError = ""
            failures = 0
            isRunning = true
        } catch (e: Throwable) {
            lastError = e.message ?: e.javaClass.simpleName
            isRunning = false
            ConsoleLogger.log(ConsoleLogger.Level.ERROR, "server", "could not start: $lastError")
            runCatching { api.stop() }
            stopSelf()
        }
    }

    private fun restartServer() {
        Thread {
            synchronized(serverLock) {
                try {
                    server?.stop()
                } catch (e: Exception) {
                    android.util.Log.w("DiffusionService", "stop before restart: ${e.message}")
                }
                server = null
                bind()
            }
            if (isRunning) ConsoleLogger.log(ConsoleLogger.Level.SUCCESS, "server", "restart complete")
        }.start()
    }

    /** Ping the local API on a background thread; restart after two failures. */
    private fun checkHealth() {
        Thread {
            val ok = try {
                val conn = java.net.URL("http://127.0.0.1:8101/healthz")
                    .openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 3000
                conn.readTimeout = 3000
                val code = conn.responseCode
                conn.disconnect()
                code in 200..299
            } catch (_: Exception) {
                false
            }
            if (ok) {
                failures = 0
            } else if (++failures >= 2) {
                ConsoleLogger.log(
                    ConsoleLogger.Level.WARN, "server",
                    "watchdog: local API not answering; restarting")
                restartServer()
            }
        }.start()
    }

    private fun releaseWifiLock() {
        try {
            wifiLock?.release()
        } catch (_: Exception) {
            // The system releases it with the process anyway.
        }
        wifiLock = null
    }

    private fun acquireWifiLockIfEnabled() {
        if (!getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean("wifi_lock", false)) return
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            // LOW_LATENCY works only while the app is on screen; the point of this
            // switch is the time when the screen is off.
            @Suppress("DEPRECATION")
            val lock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "lenswright-server")
            lock.setReferenceCounted(false)
            lock.acquire()
            wifiLock = lock
            ConsoleLogger.log(ConsoleLogger.Level.INFO, "server", "Wi-Fi lock acquired")
        } catch (e: Exception) {
            ConsoleLogger.log(ConsoleLogger.Level.WARN, "server", "Wi-Fi lock failed: ${e.message}")
        }
    }

    override fun onDestroy() {
        isRunning = false
        watchdog.removeCallbacksAndMessages(null)
        releaseWifiLock()
        instance = null
        // LiveCapture.stop() drains in-flight commits (bounded ~5 s) and issues
        // the session-close POST, so it must never run on the main thread (ANR
        // risk). The local API server has to stay up until that close POST has
        // been sent, so the whole teardown runs on one background thread in the
        // original order: drain/close first, then server shutdown. Thread { }.start()
        // is the same off-main pattern used in MainActivity.
        Thread {
            LiveCapture.stop()
            synchronized(serverLock) {
                server?.stop()
                server = null
            }
        }.start()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
