package eu.dracievajko.lenswright

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Opens every screen the way the app does. Catches crashes, missing resources,
 * small touch targets and unnamed buttons without a phone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScreensTest {
    private val names = listOf("home", "create", "transcribe", "video", "enlarge", "read", "edit", "tools", "voice",
        "files", "models", "settings", "tasks")

    private fun idle() = Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400))

    private fun walk(view: View, visit: (View) -> Unit) {
        if (view.visibility != View.VISIBLE) return
        visit(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i), visit)
    }

    private fun check(qualifiers: String, label: String, fontScale: Float = 1f) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        RuntimeEnvironment.setFontScale(fontScale)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val app = controller.get()
        assertEquals(names.size, NavModel.SCREEN_COUNT)
        val problems = mutableListOf<String>()
        for ((index, name) in names.withIndex()) {
            app.open(index)
            idle()
            if (index == NavModel.MODELS) {
                // The list is loaded in the background; check it, not the empty screen.
                val list = app.findViewById<ViewGroup>(R.id.modelsContainer)
                val limit = System.currentTimeMillis() + 10_000
                while (list.childCount == 0 && System.currentTimeMillis() < limit) { Thread.sleep(20); idle() }
                assertTrue("the model list stayed empty", list.childCount > 0)
            }
            val density = app.resources.displayMetrics.density
            walk(app.window.decorView) { view ->
                val id = runCatching { app.resources.getResourceEntryName(view.id) }.getOrDefault(view.javaClass.simpleName)
                val prose = view is TextView && view.isTextSelectable
                if (view.isClickable && !prose && view.height > 0 && view.width > 0) {
                    if (view.height < 47 * density || view.width < 47 * density)
                        problems += "$name/$id is ${(view.width / density).toInt()}x${(view.height / density).toInt()} dp"
                    val iconOnly = view is ImageButton || (view is MaterialButton && view.text.isNullOrBlank())
                    if (iconOnly && view.contentDescription.isNullOrBlank()) problems += "$name/$id has no name"
                }
                val layout = (view as? TextView)?.layout
                if (view is MaterialButton && layout != null && layout.height > view.height) problems += "$name/$id text is cut off"
            }
            picture(app.window.decorView, "$label-$name")
        }
        controller.pause().stop().destroy()
        assertTrue(problems.distinct().joinToString("\n"), problems.isEmpty())
    }

    private fun picture(view: View, name: String) {
        val dir = System.getProperty("screenshotDir") ?: return
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun slovakLight() = check("sk-w411dp-h891dp-notnight-xhdpi", "sk-light")
    @Test fun englishDark() = check("en-w411dp-h891dp-night-xhdpi", "en-dark")
    @Test fun englishLight() = check("en-w411dp-h891dp-notnight-xhdpi", "en-light")
    @Test fun largeFont() = check("sk-w360dp-h740dp-notnight-xhdpi", "sk-font200", 2f)
    @Test fun czech() = check("cs-w360dp-h740dp-notnight-xhdpi", "cs")
    @Test fun german() = check("de-w360dp-h740dp-notnight-xhdpi", "de")
    @Test fun spanish() = check("es-w360dp-h740dp-notnight-xhdpi", "es")
    @Test fun french() = check("fr-w360dp-h740dp-notnight-xhdpi", "fr")
    @Test fun hungarian() = check("hu-w360dp-h740dp-notnight-xhdpi", "hu")
    @Test fun italian() = check("it-w360dp-h740dp-notnight-xhdpi", "it")
    @Test fun polish() = check("pl-w360dp-h740dp-notnight-xhdpi", "pl")
    @Test fun ukrainian() = check("uk-w360dp-h740dp-notnight-xhdpi", "uk")
    @Test fun tabletLandscape() = check("en-w1280dp-h800dp-land-notnight-mdpi", "en-tablet")

    @Test fun chatOpens() {
        RuntimeEnvironment.setQualifiers("sk-w411dp-h891dp-notnight-xhdpi")
        val controller = Robolectric.buildActivity(LocalLlmActivity::class.java).setup()
        idle()
        picture(controller.get().window.decorView, "sk-light-chat")
        controller.pause().stop().destroy()
    }

    @Test fun stateSurvivesRecreation() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        controller.get().open(NavModel.SETTINGS)
        controller.recreate()
        idle()
        val app = controller.get()
        assertEquals(app.title(NavModel.SETTINGS), app.findViewById<TextView>(R.id.headerTitle).text.toString())
    }
}
