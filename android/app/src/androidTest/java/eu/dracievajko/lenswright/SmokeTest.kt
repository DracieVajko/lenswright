package eu.dracievajko.lenswright

import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Smoke tier on a device/emulator: the app launches and the main shell is
 * usable. Kept minimal and deterministic - no server start, no permissions.
 */
@RunWith(AndroidJUnit4::class)
class SmokeTest {

    @Test
    fun mainActivityLaunches() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assert(!activity.isFinishing) { "MainActivity finished right after launch" }
            }
            onView(withId(R.id.btnMenu)).check(matches(isDisplayed()))
            onView(withId(R.id.headerTitle)).check(matches(isDisplayed()))
        }
    }
}
