package eu.dracievajko.lenswright

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * Restarts the on-device server after a reboot when the user
 * chose a start mode that asks for it (the default never does). BOOT_COMPLETED is an allowed exception
 * for starting a foreground service from the background.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val mode = ServerMode.fromKey(prefs.getString(ServerMode.KEY, ServerMode.MANUAL.key))
        val wasRunning = prefs.getBoolean(ServerMode.LAST_RUNNING, false)
        if (!mode.shouldStartAtBoot(wasRunning)) {
            ConsoleLogger.log(
                ConsoleLogger.Level.INFO, "boot",
                "server not started after reboot (mode=${mode.key}, wasRunning=$wasRunning)")
            return
        }
        try {
            ContextCompat.startForegroundService(
                context, Intent(context, DiffusionService::class.java))
            ConsoleLogger.log(
                ConsoleLogger.Level.SUCCESS, "boot", "server started after reboot (mode=${mode.key})")
        } catch (e: Exception) {
            ConsoleLogger.log(
                ConsoleLogger.Level.ERROR, "boot", "could not start server: ${e.message}")
        }
    }
}
