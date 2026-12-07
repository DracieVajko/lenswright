package eu.dracievajko.lenswright

/**
 * How the on-device HTTP server lifecycle is managed. The mode is persisted in
 * the `settings` preferences under [KEY]; [LAST_RUNNING] remembers whether the
 * server was on when the process ended, and [STARTED_BY_TASK] marks a server
 * started only for a scheduled task so it can be stopped afterwards.
 */
enum class ServerMode(val key: String, val label: String) {
    MANUAL("manual", "Manual (start/stop yourself)"),
    ALWAYS("always", "Always on (keep running, restart after reboot)"),
    SCHEDULED("scheduled", "Scheduled only (run for tasks, then stop)"),
    STICKY("sticky", "Keep running once started");

    fun shouldStartAtBoot(wasRunning: Boolean): Boolean = when (this) {
        ALWAYS -> true
        STICKY -> wasRunning
        MANUAL, SCHEDULED -> false
    }

    fun shouldStartForTask(serverRunning: Boolean): Boolean =
        this == SCHEDULED && !serverRunning

    fun shouldStopAfterTask(startedByTask: Boolean): Boolean =
        this == SCHEDULED && startedByTask

    companion object {
        const val KEY = "server_mode"
        const val LAST_RUNNING = "server_last_running"
        const val STARTED_BY_TASK = "server_started_by_task"

        fun fromKey(value: String?): ServerMode =
            entries.firstOrNull { it.key == value } ?: MANUAL
    }
}
