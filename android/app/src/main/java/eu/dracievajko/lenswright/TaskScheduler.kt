package eu.dracievajko.lenswright

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * WorkManager glue for [ScheduledTask]s.
 *
 * Periodic work is the only mechanism Android allows to run without the app
 * in the foreground, and its floor is 15 minutes. Daily tasks are 24 h
 * periodic work with an initial delay to the chosen wall-clock time; DST
 * shifts the run by an hour until the next edit, which is an accepted
 * WorkManager limitation.
 */
object TaskScheduler {
    private const val PREFIX = "lenswright-task-"

    private fun workName(taskId: String) = PREFIX + taskId

    private fun constraints(): Constraints = Constraints.Builder()
        .setRequiresStorageNotLow(true)
        .build()

    fun schedule(ctx: Context, task: ScheduledTask) {
        if (!task.enabled) {
            cancel(ctx, task.id)
            return
        }
        val builder = if (task.scheduleType == "daily") {
            PeriodicWorkRequestBuilder<TaskWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(
                    TaskSchedule.delayUntil(task.dailyHour, task.dailyMinute),
                    TimeUnit.MILLISECONDS,
                )
        } else {
            PeriodicWorkRequestBuilder<TaskWorker>(
                TaskSchedule.clampInterval(task.intervalMinutes).toLong(),
                TimeUnit.MINUTES,
            )
        }
        val request = builder
            .setInputData(workDataOf(TaskWorker.KEY_TASK_ID to task.id))
            .setConstraints(constraints())
            .addTag(workName(task.id))
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            workName(task.id),
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    fun cancel(ctx: Context, taskId: String) {
        WorkManager.getInstance(ctx).apply {
            cancelUniqueWork(workName(taskId))
            cancelUniqueWork(workName(taskId) + "-now")
        }
    }

    /** Manual run, independent of the enabled flag and the periodic schedule. */
    fun runNow(ctx: Context, task: ScheduledTask) {
        val request = OneTimeWorkRequestBuilder<TaskWorker>()
            .setInputData(
                workDataOf(
                    TaskWorker.KEY_TASK_ID to task.id,
                    TaskWorker.KEY_FORCE to true,
                )
            )
            .setConstraints(constraints())
            .addTag(workName(task.id) + "-now")
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            workName(task.id) + "-now",
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}
