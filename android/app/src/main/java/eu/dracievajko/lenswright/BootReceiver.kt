package eu.dracievajko.lenswright

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * Restarts the on-device server after a reboot when the user left the
 * "start after reboot" option enabled. BOOT_COMPLETED is an allowed exception
 * for starting a foreground service from the background.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("boot_start", true)) {
            ConsoleLogger.log(ConsoleLogger.Level.INFO, "boot", "server autostart disabled")
            return
        }
        try {
            ContextCompat.startForegroundService(
                context, Intent(context, DiffusionService::class.java))
            ConsoleLogger.log(ConsoleLogger.Level.SUCCESS, "boot", "server started after reboot")
        } catch (e: Exception) {
            ConsoleLogger.log(
                ConsoleLogger.Level.ERROR, "boot", "could not start server: ${e.message}")
        }
    }
}
