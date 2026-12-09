package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class TaskScheduleTest {

    @Test
    fun clampsIntervalToWorkManagerFloor() {
        assertEquals(15, TaskSchedule.clampInterval(1))
        assertEquals(15, TaskSchedule.clampInterval(15))
        assertEquals(120, TaskSchedule.clampInterval(120))
        assertEquals(TaskSchedule.MAX_INTERVAL_MINUTES, TaskSchedule.clampInterval(999_999))
    }

    @Test
    fun dailyDelayMovesToTomorrowWhenTimePassed() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 2, 10, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val delay = TaskSchedule.delayUntil(9, 0, now)
        assertEquals(22.5 * 60 * 60 * 1000, delay.toDouble(), 1_000.0)
    }

    @Test
    fun dailyDelayUsesTodayWhenTimeIsAhead() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 2, 10, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val delay = TaskSchedule.delayUntil(14, 0, now)
        assertEquals(3.5 * 60 * 60 * 1000, delay.toDouble(), 1_000.0)
    }

    @Test
    fun outputNameSanitizesSource() {
        assertEquals(
            "my_recording-20261202-101500.txt",
            TaskSchedule.outputName("my recording!.mp3", "20261202-101500"),
        )
        assertEquals(
            "transcript-20261202-101500.txt",
            TaskSchedule.outputName("...", "20261202-101500"),
        )
    }

    @Test
    fun fingerprintChangesWhenFileChanges() {
        assertEquals("a.mp3|100|5", TaskSchedule.fingerprint("a.mp3", 100, 5))
        assertEquals("a.mp3|101|5", TaskSchedule.fingerprint("a.mp3", 101, 5))
        assertEquals("a.mp3|100|6", TaskSchedule.fingerprint("a.mp3", 100, 6))
    }

    @Test
    fun describeDailyAndInterval() {
        val base = ScheduledTask(
            id = "t",
            name = "n",
            folderUri = "u",
            folderLabel = "f",
            scheduleType = "daily",
            intervalMinutes = 60,
            dailyHour = 7,
            dailyMinute = 5,
            modelId = "m",
            language = "sk",
            deleteSource = false,
            enabled = true,
        )
        assertEquals("Daily at 07:05 · Transcribe audio", TaskSchedule.describe(base))
        assertEquals(
            "Every 90 min · Transcribe audio",
            TaskSchedule.describe(base.copy(scheduleType = "interval", intervalMinutes = 90)),
        )
        assertEquals(
            "Every 90 min · Generate image",
            TaskSchedule.describe(base.copy(
                scheduleType = "interval", intervalMinutes = 90, kind = TaskKind.IMAGE)),
        )
    }
}
