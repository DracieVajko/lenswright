package eu.dracievajko.lenswright

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import org.json.JSONObject

/** Server state and shortcuts to the tools. */
class HomeScreen(app: MainActivity, root: View) : Screen(app, root) {
    private val dot: View = id(R.id.statusDot)
    private val title: TextView = id(R.id.statusTitle)
    private val detail: TextView = id(R.id.statusDetail)
    private val toggle: MaterialButton = id(R.id.btnToggle)

    init {
        toggle.setOnClickListener { app.toggleServer() }
        id<View>(R.id.btnHomeModels).setOnClickListener { app.openModels() }
        showServer(running = false, starting = false, health = null)
    }

    override fun onShown() {
        id<View>(R.id.cardFirstModel).isVisible = app.downloader.allAssets().none { app.downloader.isReady(it.id) }
        val tiles = (0 until NavModel.SCREEN_COUNT).filter { it != 0 && it != NavModel.SETTINGS }
        app.fillTiles(id<LinearLayout>(R.id.homeTiles), tiles) { app.open(it) }
    }

    fun showServer(running: Boolean, starting: Boolean, health: JSONObject?) {
        val problem = DiffusionService.lastError
        update(title, s(when {
            running -> R.string.server_running
            problem.isNotBlank() -> R.string.server_failed
            starting -> R.string.server_starting
            else -> R.string.server_stopped
        }))
        update(detail, when {
            running -> runningDetail(health)
            problem.isNotBlank() -> problem
            starting -> s(R.string.server_starting_detail)
            else -> s(R.string.server_stopped_detail)
        })
        dot.setBackgroundResource(when {
            running -> R.drawable.dot_running
            starting -> R.drawable.dot_busy
            else -> R.drawable.dot_stopped
        })
        update(toggle, s(if (running || starting) R.string.btn_stop else R.string.btn_start))
    }

    private fun runningDetail(health: JSONObject?): String {
        val address = SettingsScreen.lanAddress()
        val reach = if (AppConfig.authToken.isBlank() || address == null) s(R.string.server_running_private)
        else s(R.string.server_running_lan, "http://$address:8101")
        val loaded = health?.optString("current_model").orEmpty()
        return if (loaded.isBlank()) reach else reach + "\n" + s(R.string.server_model_loaded, ModelCatalog.prettyName(loaded))
    }

    /** Setting an unchanged text would make TalkBack read it again every few seconds. */
    private fun update(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
    }
}

/** Settings plus the diagnostic log. The settings themselves live in [SettingsScreen]. */
class SettingsPage(app: MainActivity, root: View) : Screen(app, root) {
    private val console: TextView = id(R.id.consoleOut)
    private val show: MaterialButton = id(R.id.btnShowLog)

    init {
        show.setOnClickListener {
            console.isVisible = !console.isVisible
            render()
        }
        id<View>(R.id.btnCopyLog).setOnClickListener {
            app.copyText("Lenswright log", summary() + "\n\n" + ConsoleLogger.recent(300).joinToString("\n"))
            toast(R.string.copied)
        }
        id<View>(R.id.btnClearLog).setOnClickListener {
            ConsoleLogger.clear()
            render()
        }
    }

    override fun onShown() = render()

    private fun render() {
        id<TextView>(R.id.settingsInfo).text = summary()
        show.setText(if (console.isVisible) R.string.diag_hide else R.string.diag_show)
        // Newest first, so nobody has to scroll to the end of a long list.
        if (console.isVisible) {
            console.text = ConsoleLogger.recent(200).asReversed().joinToString("\n").ifEmpty { s(R.string.diag_empty) }
        }
    }

    private fun summary(): String {
        val memory = LlmBudget.probe(app)
        return "Lenswright ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
            "Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n" +
            "RAM ${Format.size(memory.totalRam)} · ${memory.cpuCores} CPU · ${memory.abi}\n" +
            "server ${if (DiffusionService.isRunning) "on" else "off"} · mode ${AppConfig.connectionMode}"
    }
}
