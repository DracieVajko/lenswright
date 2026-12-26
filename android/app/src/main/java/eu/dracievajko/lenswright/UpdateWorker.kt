package eu.dracievajko.lenswright

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Opt-in daily look for a new version. It only notifies; the download is always the user's tap. */
class UpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val prefs = AppConfig.prefs(applicationContext)
        if (!prefs.getBoolean(AppUpdate.KEY_AUTO_CHECK, false)) return Result.success()
        val release = try {
            withContext(Dispatchers.IO) { AppUpdate.fetchLatest() }
        } catch (e: Exception) {
            ConsoleLogger.log(ConsoleLogger.Level.INFO, "update", "daily check failed: ${e.message}")
            return Result.success()
        } ?: return Result.success()
        if (!AppUpdate.isNewer(release.version, BuildConfig.VERSION_NAME)) return Result.success()
        if (prefs.getString(AppUpdate.KEY_NOTIFIED, "") == release.version) return Result.success()
        if (notifyUser(release.version)) {
            prefs.edit().putString(AppUpdate.KEY_NOTIFIED, release.version).apply()
        }
        return Result.success()
    }

    private fun notifyUser(version: String): Boolean {
        val ctx = applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, ctx.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            ctx, 20,
            Intent(ctx, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_SCREEN, NavModel.SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(NOTIFICATION_ID, NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(ctx.getString(R.string.update_available_title, version))
            .setContentText(ctx.getString(R.string.update_notification_text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
        return true
    }

    companion object {
        private const val CHANNEL = "updates"
        private const val NOTIFICATION_ID = 3
        private const val WORK = "lenswright-update-check"

        fun apply(ctx: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(ctx)
            if (!enabled) { wm.cancelUniqueWork(WORK); return }
            wm.enqueueUniquePeriodicWork(
                WORK, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<UpdateWorker>(24, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true).build())
                    .build())
        }
    }
}
