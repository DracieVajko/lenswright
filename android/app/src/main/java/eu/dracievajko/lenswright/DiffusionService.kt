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
        private const val WATCHDOG_MS = 60_000L

        /** Process-wide view of the server service, for task lifecycle logic. */
        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private var server: ApiServer? = null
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
        // Live capture is owned by this service so it survives backgrounding.
        LiveCapture.attach(applicationContext)
        val ch = NotificationChannel("srv", "Diffusion server", NotificationManager.IMPORTANCE_LOW)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        try {
            startWithType(buildNotification("Server running on :8101"))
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
    private fun startWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(1, notification)
        }
    }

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

    private fun buildNotification(text: String): Notification =
        NotificationCompat.Builder(this, "srv")
            .setContentTitle("Lenswright")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .setContentIntent(openIntent())
            .addAction(0, "Restart", serviceIntent(ACTION_RESTART, 11))
            .addAction(0, "Stop", serviceIntent(ACTION_STOP, 12))
            .build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                ConsoleLogger.log(ConsoleLogger.Level.BTN, "server", "stop from notification")
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                ConsoleLogger.log(ConsoleLogger.Level.BTN, "server", "restart from notification")
                restartServer()
            }
        }
        // Every startForegroundService() call must be answered by startForeground(),
        // including a second one while the service is already running. Without this
        // Android throws ForegroundServiceDidNotStartInTimeException and kills the
        // whole process (observed on the V2415 while a transcription was in flight).
        val notification = buildNotification("Server running on :8101")
        try {
            startWithType(notification)
        } catch (e: Throwable) {
            android.util.Log.w("DiffusionService", "startForeground failed: ${e.message}")
            if (server == null) {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (server == null) {
            server = ApiServer(AppGraph.manager, ModelDownloader(this), applicationContext)
                .also { it.start(wait = false) }
            isRunning = true
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .notify(1, notification)
        }
        return START_STICKY
    }

    private fun restartServer() {
        Thread {
            try {
                server?.stop()
            } catch (e: Exception) {
                android.util.Log.w("DiffusionService", "stop before restart: ${e.message}")
            }
            server = ApiServer(AppGraph.manager, ModelDownloader(this), applicationContext)
                .also { it.start(wait = false) }
            failures = 0
            ConsoleLogger.log(ConsoleLogger.Level.SUCCESS, "server", "watchdog restart complete")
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

    private fun acquireWifiLockIfEnabled() {
        if (!getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean("wifi_lock", false)) return
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val lock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "lenswright-server")
            } else {
                @Suppress("DEPRECATION")
                wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "lenswright-server")
            }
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
        try {
            wifiLock?.release()
        } catch (_: Exception) {
            // The system releases it with the process anyway.
        }
        wifiLock = null
        // LiveCapture.stop() drains in-flight commits (bounded ~5 s) and issues
        // the session-close POST, so it must never run on the main thread (ANR
        // risk). The local API server has to stay up until that close POST has
        // been sent, so the whole teardown runs on one background thread in the
        // original order: drain/close first, then server shutdown. Thread { }.start()
        // is the same off-main pattern used in MainActivity.
        val api = server
        server = null
        Thread {
            LiveCapture.stop()
            api?.stop()
        }.start()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
