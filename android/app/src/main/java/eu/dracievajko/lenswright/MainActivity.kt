package eu.dracievajko.lenswright

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The app's frame: header, bottom bar, screen switching, the local server's
 * state and the helpers shared by the [Screen]s, which hold the features.
 */
class MainActivity : AppCompatActivity() {
    companion object {
        /** Int extra: index of the screen to open, see [NavModel]. */
        const val EXTRA_SCREEN = "screen"
        private const val STATE_TAB = "tab"
        private const val POLL_MS = 3000L
    }

    private class Destination(@StringRes val title: Int, @StringRes val hint: Int, val icon: Int, val screen: Screen)

    lateinit var downloader: ModelDownloader
        private set
    private lateinit var destinations: List<Destination>
    private lateinit var bottomNav: BottomNavigationView
    private lateinit var settings: SettingsScreen
    private var current = 0
    private var syncingBar = false
    private var busyJobs = 0
    private var serverWanted = false
    private var serverAnswers = false
    private var onNotificationAnswer: (() -> Unit)? = null

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) toast(getString(R.string.notifications_denied))
            onNotificationAnswer?.invoke()
            onNotificationAnswer = null
        }

    /** Back leads home first, then out of the app. */
    private val backHome = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = open(0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.applyDefaultLanguage(this)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ConsoleLogger.setStore(FileConsoleStore(File(filesDir, "console.jsonl")))
        downloader = ModelDownloader(this)
        RuntimePackManager.init(this)
        NavModel.load(AppConfig.prefs(this).getString(NavModel.PREF_KEY, null))

        fun view(id: Int): View = findViewById(id)
        destinations = listOf(
            Destination(R.string.tab_server, R.string.sub_home, R.drawable.ic_tab_overview, HomeScreen(this, view(R.id.screenServer))),
            Destination(R.string.tab_generate, R.string.sub_generate, R.drawable.ic_tab_generate, GenerateScreen(this, view(R.id.screenGenerate))),
            Destination(R.string.tab_transcribe, R.string.sub_transcribe, R.drawable.ic_tab_transcribe, TranscribeScreen(this, view(R.id.screenTranscribe))),
            Destination(R.string.tab_video, R.string.sub_video, R.drawable.ic_output_video, VideoScreen(this, view(R.id.screenVideo))),
            Destination(R.string.tab_upscale, R.string.sub_upscale, R.drawable.ic_tab_upscale, UpscaleScreen(this, view(R.id.screenUpscale))),
            Destination(R.string.tab_caption, R.string.sub_caption, R.drawable.ic_tab_caption, ReadImageScreen(this, view(R.id.screenCaption))),
            Destination(R.string.tab_inpaint, R.string.sub_inpaint, R.drawable.ic_tab_edit, EditImageScreen(this, view(R.id.screenInpaint))),
            Destination(R.string.tab_tools, R.string.sub_tools, R.drawable.ic_tab_tools, ToolsScreen(this, view(R.id.screenTools))),
            Destination(R.string.title_voice, R.string.sub_voice, R.drawable.ic_mic, VoiceScreen(this, view(R.id.screenVoice))),
            Destination(R.string.tab_outputs, R.string.sub_outputs, R.drawable.ic_tab_outputs, OutputsScreen(this, view(R.id.screenOutputs))),
            Destination(R.string.tab_models, R.string.sub_models, R.drawable.ic_tab_models, ModelsScreen(this, view(R.id.screenModels))),
            Destination(R.string.tab_settings, R.string.sub_settings, R.drawable.ic_tab_settings, SettingsPage(this, view(R.id.screenSettings))),
            Destination(R.string.tab_tasks, R.string.sub_tasks, R.drawable.ic_tab_tasks, TasksScreen(this, view(R.id.screenTasks))),
        )
        check(destinations.size == NavModel.SCREEN_COUNT)

        bottomNav = findViewById(R.id.bottomNav)
        bottomNav.setOnItemSelectedListener { item ->
            if (syncingBar) return@setOnItemSelectedListener true
            val target = NavModel.screenFor(item.itemId)
            if (target == null) showAllScreens() else open(target)
            target != null
        }
        // Tapping the open screen again scrolls it to the top; "More" always opens the list.
        bottomNav.setOnItemReselectedListener { item ->
            if (syncingBar) return@setOnItemReselectedListener
            if (item.itemId == NavModel.MORE_ID) showAllScreens()
            else (destinations[current].screen.root as? NestedScrollView)?.smoothScrollTo(0, 0)
        }
        findViewById<View>(R.id.btnMenu).setOnClickListener { showAllScreens() }
        onBackPressedDispatcher.addCallback(this, backHome)
        applyInsets()
        rebuildBar()

        settings = SettingsScreen(this, findViewById(R.id.settingsHost), settingsListener)
        settings.render()
        serverWanted = DiffusionService.isRunning

        savedInstanceState?.let { state -> destinations.forEach { it.screen.restore(state) } }
        open(savedInstanceState?.getInt(STATE_TAB) ?: 0, animate = false)
        if (savedInstanceState == null) handleIntent(intent)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    pollServer()
                    delay(POLL_MS)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val screen = intent?.getIntExtra(EXTRA_SCREEN, -1) ?: -1
        if (screen in destinations.indices) open(screen)
        // Any app can send this activity an intent, so only a debug build starts the server on request.
        if (BuildConfig.DEBUG && intent?.getBooleanExtra("start_server", false) == true) startServer()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, current)
        destinations.forEach { it.screen.save(outState) }
    }

    override fun onResume() {
        super.onResume()
        // Permissions, battery rules and files may have changed outside the app.
        settings.render()
        destinations[current].screen.onShown()
    }

    override fun onStop() {
        destinations.forEach { it.screen.onStop() }
        super.onStop()
    }

    override fun onDestroy() {
        settings.dispose()
        destinations.forEach { it.screen.onDestroy() }
        super.onDestroy()
    }

    // --------------------------------------------------------- navigation

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { root, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val typing = insets.isVisible(WindowInsetsCompat.Type.ime())
            root.updatePadding(bars.left, bars.top, bars.right, if (typing) keyboard else 0)
            // The bar would only take space away from the field being filled in.
            bottomNav.isVisible = !typing
            insets
        }
    }

    fun title(screen: Int): String = getString(destinations[screen].title)
    fun icon(screen: Int): Int = destinations[screen].icon

    fun open(index: Int, animate: Boolean = true) {
        val target = index.coerceIn(destinations.indices)
        val before = destinations[current].screen.root
        val after = destinations[target].screen.root
        val forward = NavModel.transitionOrder(target) >= NavModel.transitionOrder(current)
        destinations.forEach { it.screen.root.animate().cancel() }
        destinations.forEach { it.screen.root.isVisible = it.screen.root === after }
        after.alpha = 1f
        after.translationX = 0f
        if (animate && before !== after) {
            // A short nudge from the side the user is heading to. Android ends it at once when animations are off.
            after.alpha = 0f
            after.translationX = dp(if (forward) 24 else -24).toFloat()
            after.animate().alpha(1f).translationX(0f).setDuration(180)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
        current = target
        backHome.isEnabled = target != 0
        findViewById<TextView>(R.id.headerTitle).setText(destinations[target].title)
        findViewById<TextView>(R.id.headerSub).setText(destinations[target].hint)
        syncBar()
        destinations[target].screen.onShown()
    }

    private fun syncBar() {
        syncingBar = true
        bottomNav.selectedItemId = NavModel.bottomItemFor(current)
        syncingBar = false
    }

    private fun rebuildBar() {
        syncingBar = true
        bottomNav.menu.clear()
        NavModel.slots.forEach { bottomNav.menu.add(0, NavModel.itemIdFor(it), 0, title(it)).setIcon(icon(it)) }
        bottomNav.menu.add(0, NavModel.MORE_ID, 1, R.string.nav_more).setIcon(R.drawable.ic_menu)
        syncBar()
    }

    private fun togglePin(screen: Int) {
        when (NavModel.togglePin(screen)) {
            NavModel.PinResult.FULL -> return toast(getString(R.string.pin_full, NavModel.MAX_SLOTS))
            NavModel.PinResult.KEEP_ONE -> return toast(getString(R.string.pin_keep_one))
            else -> saveBar()
        }
    }

    private fun saveBar() {
        AppConfig.prefs(this).edit().putString(NavModel.PREF_KEY, NavModel.encode()).apply()
        rebuildBar()
    }

    private fun showAllScreens() {
        val sheet = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_screens, null)
        val grid = view.findViewById<LinearLayout>(R.id.screensGrid)
        fun fill() = fillTiles(grid, destinations.indices.toList(), pins = { togglePin(it); true }) {
            sheet.dismiss()
            open(it)
        }
        grid.setTag(R.id.screensGrid, Runnable { fill() })
        fill()
        view.findViewById<View>(R.id.btnResetBar).setOnClickListener {
            NavModel.reset()
            saveBar()
            fill()
        }
        sheet.setContentView(view)
        sheet.behavior.skipCollapsed = true
        sheet.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        sheet.setOnDismissListener { syncBar() }
        sheet.show()
    }

    /** Tiles in as many columns as fit; one column when the text is very large. */
    fun fillTiles(grid: LinearLayout, screens: List<Int>, pins: ((Int) -> Boolean)? = null, onOpen: (Int) -> Unit) {
        grid.removeAllViews()
        val config = resources.configuration
        val columns = (minOf(config.screenWidthDp, 720) / (165 * config.fontScale.coerceAtLeast(1f))).toInt().coerceIn(1, 4)
        for (line in screens.chunked(columns)) {
            val row = LinearLayout(this).apply { isBaselineAligned = false }
            for (screen in line) {
                val tile = layoutInflater.inflate(R.layout.item_tile, row, false)
                tile.findViewById<ImageView>(R.id.tileIcon).setImageResource(icon(screen))
                tile.findViewById<TextView>(R.id.tileTitle).text = title(screen)
                tile.setOnClickListener { onOpen(screen) }
                tile.findViewById<ImageButton>(R.id.tilePin).apply {
                    isVisible = pins != null
                    val pinned = NavModel.isPinned(screen)
                    setImageResource(if (pinned) R.drawable.ic_star_filled else R.drawable.ic_star)
                    contentDescription = getString(if (pinned) R.string.unpin_screen else R.string.pin_screen, title(screen))
                    setOnClickListener {
                        pins?.invoke(screen)
                        (grid.getTag(R.id.screensGrid) as? Runnable)?.run()
                    }
                }
                row.addView(tile)
            }
            repeat(columns - line.size) {
                row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { marginEnd = dp(8) })
            }
            // The last column ends where the cards above it end.
            (row.getChildAt(columns - 1).layoutParams as LinearLayout.LayoutParams).marginEnd = 0
            grid.addView(row)
        }
    }

    // ------------------------------------------------------------- server

    fun startServer() {
        if (serverWanted && DiffusionService.isRunning) return
        try {
            ContextCompat.startForegroundService(this, Intent(this, DiffusionService::class.java))
            serverWanted = true
            AppConfig.prefs(this).edit().putBoolean(ServerMode.LAST_RUNNING, true)
                .putBoolean(ServerMode.STARTED_BY_TASK, false).apply()
        } catch (e: Exception) {
            ConsoleLogger.log(ConsoleLogger.Level.ERROR, "server", "start refused: ${e.message}")
            toast(getString(R.string.server_start_refused))
        }
        renderServer(null)
    }

    fun toggleServer() {
        if (serverWanted || serverAnswers) {
            stopService(Intent(this, DiffusionService::class.java))
            serverWanted = false
            serverAnswers = false
            AppConfig.prefs(this).edit().putBoolean(ServerMode.LAST_RUNNING, false).apply()
            renderServer(null)
        } else {
            // The notification is how the user sees, and stops, a server that runs in the background.
            askForNotifications { startServer() }
        }
    }

    private suspend fun pollServer() {
        val reply = withContext(Dispatchers.IO) { ApiClient.get("${ApiClient.PHONE}/health", 2000, quiet = true) }
        // Android, a task or the notification can stop the service without this screen.
        serverWanted = DiffusionService.isRunning
        serverAnswers = reply.ok && serverWanted
        renderServer(reply)
    }

    private fun renderServer(reply: Reply?) {
        (destinations[0].screen as HomeScreen).showServer(
            running = serverAnswers, starting = serverWanted && !serverAnswers, health = reply?.json)
    }

    /** Start the phone's server when a job needs it; [phone]: even if jobs go to the PC. False: it did not come up. */
    private suspend fun serverReady(phone: Boolean): Boolean {
        if (!phone && ApiClient.base() != ApiClient.PHONE) return true
        repeat(40) { attempt ->
            if (withContext(Dispatchers.IO) { ApiClient.get("${ApiClient.PHONE}/health", 1500, quiet = true) }.ok) {
                serverAnswers = true
                return true
            }
            if (attempt == 0) startServer()
            if (DiffusionService.lastError.isNotBlank()) return false
            delay(300)
        }
        return false
    }

    /**
     * Run one job: start the server, block the button against a second tap, show
     * the busy line, and put errors into [status]. [block] runs on the main thread.
     */
    fun job(button: View, status: TextView, @StringRes working: Int, needsServer: Boolean = true, phone: Boolean = false,
            block: suspend () -> Unit): Job =
        lifecycleScope.launch {
            button.isEnabled = false
            status.setText(working)
            busy(1)
            try {
                if (needsServer && !serverReady(phone)) status.text = getString(R.string.error_server, DiffusionService.lastError).trim()
                else block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ConsoleLogger.log(ConsoleLogger.Level.ERROR, "job", e.toString())
                status.text = getString(R.string.error_with_reason, e.message ?: e.javaClass.simpleName)
            } finally {
                button.isEnabled = true
                busy(-1)
            }
        }

    private fun busy(change: Int) {
        busyJobs += change
        findViewById<View>(R.id.busyBar)?.visibility = if (busyJobs > 0) View.VISIBLE else View.INVISIBLE
    }

    /** User-facing sentence for a failed call. */
    fun failure(reply: Reply): String =
        if (reply.code == 0) getString(R.string.error_no_answer) else getString(R.string.error_with_reason, reply.problem())

    // ------------------------------------------------- shared by the screens

    fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    fun <T> launchPicker(launcher: ActivityResultLauncher<T>, input: T) = try {
        launcher.launch(input)
    } catch (_: ActivityNotFoundException) {
        toast(getString(R.string.error_no_picker))
    }

    fun start(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: Exception) {
        toast(getString(R.string.error_no_app))
        false
    }

    fun openFile(file: File, mime: String) {
        val uri = try {
            FileProvider.getUriForFile(this, "$packageName.files", file)
        } catch (_: IllegalArgumentException) {
            return toast(getString(R.string.error_no_app))
        }
        start(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    fun openOutputs() = open(NavModel.OUTPUTS)
    fun openModels() = open(NavModel.MODELS)

    /** The models on this phone or the connection changed: refresh whoever lists them. */
    fun modelsChanged() {
        destinations[current].screen.onShown()
        settings.render()
    }

    /** Ask once per call; [then] runs whatever the answer is. */
    fun askForNotifications(then: () -> Unit = {}) {
        if (Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) return then()
        onNotificationAnswer = then
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** Confirm something that cannot be taken back. */
    fun confirmDelete(title: String, message: String, onYes: () -> Unit) {
        dialog(title).setMessage(message)
            .setPositiveButton(R.string.btn_delete) { _, _ -> onYes() }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    // ----------------------------------------------------------- settings

    private val settingsListener = object : SettingsScreen.Listener {
        override fun onConnectionChanged() = destinations[current].screen.onShown()

        override fun onAccelerationChanged() {
            // Loaded engines keep the old choice, so let them load again.
            lifecycleScope.launch(Dispatchers.IO) {
                if (AppGraph.manager.status().active == 0) EngineRelease.releaseForKind("image")
            }
        }

        override fun batteryUnrestricted(): Boolean =
            (getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

        override fun onBatteryClicked() {
            val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            // Some vendors removed the direct question; the general list still works there.
            val shown = !batteryUnrestricted() && runCatching { startActivity(direct) }.isSuccess
            if (!shown) this@MainActivity.start(list)
        }

        override fun ensureNotificationPermission() = askForNotifications()

        override fun confirmDeleteOutputs() {
            val (count, bytes) = OutputStore.total(this@MainActivity)
            if (count == 0) return toast(getString(R.string.nothing_to_delete))
            confirmDelete(getString(R.string.set_delete_outputs),
                getString(R.string.delete_outputs_message, count, Format.size(bytes))) {
                OutputStore.deleteAll(this@MainActivity)
                settings.render()
            }
        }

        override fun confirmDeleteModels() {
            val ids = installedModelIds()
            if (ids.isEmpty()) return toast(getString(R.string.nothing_to_delete))
            confirmDelete(getString(R.string.set_delete_models), getString(R.string.delete_models_message, ids.size)) {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { ids.forEach { downloader.uninstall(it) } }
                    settings.render()
                }
            }
        }

        override fun storageSummary(): Pair<String, String> {
            val (count, bytes) = OutputStore.total(this@MainActivity)
            val ids = installedModelIds()
            val models = ids.sumOf { downloader.installedSizeMb(it) } * 1_000_000
            return getString(R.string.files_and_size, count, Format.size(bytes)) to
                getString(R.string.models_and_size, ids.size, Format.size(models))
        }
    }

    private fun installedModelIds(): List<String> =
        (downloader.allAssets().map { it.id }.filter { downloader.isReady(it) } + downloader.orphanIds()).distinct()

    // ------------------------------------------------------------- memory

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Freeing a native engine under a running request would crash the app.
        if (AppGraph.manager.status().active > 0) return
        val everything = when (level) {
            TRIM_MEMORY_UI_HIDDEN, TRIM_MEMORY_RUNNING_LOW -> false
            TRIM_MEMORY_RUNNING_CRITICAL, TRIM_MEMORY_BACKGROUND, TRIM_MEMORY_MODERATE, TRIM_MEMORY_COMPLETE -> true
            else -> return
        }
        Thread {
            runCatching {
                EngineRelease.releaseForKind("image")
                if (everything) {
                    EngineRelease.releaseVlm()
                    EngineRelease.releaseColorize()
                    EngineRelease.releaseForKind("audio")
                }
            }.onFailure { ConsoleLogger.log(ConsoleLogger.Level.WARN, "memory", "release failed: ${it.message}") }
        }.start()
    }
}
