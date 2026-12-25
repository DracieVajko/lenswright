package eu.dracievajko.lenswright

import kotlinx.coroutines.*

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
* UI: status card (server running/stopped + detail), model manager,
* models grouped by kind (transcription / image / upscale /
* VLM / custom) with collapsible sections and real progress, activity log.
 *
* Downloads are handled by ModelDownloader (own engine, resume, multi-file
* models) — not DownloadManager, which cannot handle LCM DreamShaper (7 files).
 */
class MainActivity : AppCompatActivity() {
    private companion object {
        const val NO_IMAGE_MODEL = "(no image model installed)"
    }

    private lateinit var manager: ModelManager
    private lateinit var downloader: ModelDownloader

    private lateinit var statusDot: View
    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var btnToggle: MaterialButton
    private lateinit var btnAddModel: MaterialButton
    private lateinit var modelsContainer: LinearLayout
    private lateinit var settingsInfo: TextView
    private lateinit var btnOutputs: android.widget.Button

    // action UI
    private lateinit var genPrompt: EditText
    private lateinit var genModel: android.widget.Spinner
    private lateinit var genStatus: TextView
    private lateinit var genImage: android.widget.ImageView
    private lateinit var btnGenerate: MaterialButton
    private lateinit var btnParameters: MaterialButton
    private lateinit var genParamsSummary: TextView
    private lateinit var genMetaRow: View
    private lateinit var genThumbsScroll: View
    private lateinit var genThumbs: LinearLayout
    private lateinit var genMetaSize: TextView
    private lateinit var genMetaSeed: TextView
    private lateinit var genMetaTime: TextView
    private lateinit var genPromptCaption: TextView
    private lateinit var btnOpenLibrary: MaterialButton
    private var genParams = GenerateParams()
    private lateinit var btnPickAudio: MaterialButton
    private lateinit var btnRecordAudio: MaterialButton
    private lateinit var audioFileLabel: TextView
    private lateinit var spinnerModel: android.widget.Spinner
    private lateinit var spinnerLang: android.widget.Spinner
    private lateinit var spinnerOutput: android.widget.Spinner
    private lateinit var spinnerQuality: android.widget.Spinner
    private lateinit var switchDeleteSource: androidx.appcompat.widget.SwitchCompat
    private lateinit var switchGemma: androidx.appcompat.widget.SwitchCompat
    private lateinit var spinnerGemmaMode: android.widget.Spinner
    private lateinit var btnTranscribe: MaterialButton
    private lateinit var transcribeOut: android.widget.EditText
    private lateinit var transcribeProgress: android.widget.ProgressBar
    private lateinit var transcribeStatus: TextView
    private lateinit var consoleOut: TextView
    private lateinit var consoleScroll: android.widget.ScrollView
    private lateinit var btnConsoleClear: MaterialButton
    private lateinit var btnClearTranscript: MaterialButton
    private lateinit var btnPickImage: MaterialButton
    private lateinit var imageFileLabel: TextView
    private lateinit var btnUpscale: MaterialButton
    private lateinit var btnColorize: MaterialButton
    private lateinit var btnCaption: MaterialButton
    private lateinit var btnOcr: MaterialButton
    private lateinit var ocrOut: TextView
    private lateinit var visionOut: TextView
    private lateinit var btnCopyLog: TextView
    private lateinit var btnSaveImage: MaterialButton
    private lateinit var btnSaveTranscript: MaterialButton
    private lateinit var btnCopyTranscript: MaterialButton
    private lateinit var btnLiveStart: MaterialButton
    private lateinit var btnLiveStop: MaterialButton
    private lateinit var switchLiveMic: androidx.appcompat.widget.SwitchCompat
    private lateinit var switchLiveDevice: androidx.appcompat.widget.SwitchCompat
    private lateinit var spinnerLiveModel: android.widget.Spinner
    private lateinit var spinnerLiveLang: android.widget.Spinner
    private lateinit var liveStatus: TextView
    private lateinit var liveTailMic: TextView
    private lateinit var liveTailDevice: TextView
    private lateinit var btnLiveOutputs: MaterialButton
    private var inpaintUri: android.net.Uri? = null
    private var maskUri: android.net.Uri? = null
    private var lastInpaintBitmap: android.graphics.Bitmap? = null
    private var lastBitmap: android.graphics.Bitmap? = null
    private var lastTranscript: String = ""
    private var lastTranscriptTitle: String = ""
    private var liveSessionId: String = ""
    private var liveProjectionIntent: android.content.Intent? = null
    private var pendingLiveStart: Boolean = false
    // navigation + screen refs
    private lateinit var tabBar: android.widget.LinearLayout
    private lateinit var bottomNav: com.google.android.material.bottomnavigation.BottomNavigationView
    private var syncingBottomNav = false
    private lateinit var drawer: androidx.drawerlayout.widget.DrawerLayout
    private lateinit var navView: com.google.android.material.navigation.NavigationView
    private lateinit var btnMenu: MaterialButton
    private val navIds = listOf(
        R.id.nav_overview, R.id.nav_generate, R.id.nav_transcribe, R.id.nav_video,
        R.id.nav_upscale, R.id.nav_caption, R.id.nav_inpaint,
        R.id.nav_tools, R.id.nav_voice, R.id.nav_outputs, R.id.nav_models,
        R.id.nav_settings, R.id.nav_tasks,
    )
    // tabs
    private lateinit var screenList: List<View>
    private lateinit var tabLabels: List<String>
    private var tabIcons: List<Int> = emptyList()
    private val tabButtons = mutableListOf<MaterialButton>()
    private var currentTab = 0

    // scheduled tasks
    private lateinit var screenTasks: View
    private lateinit var screenVoice: View
    private lateinit var voiceText: EditText
    private lateinit var spinnerEmotion: android.widget.Spinner
    private lateinit var spinnerVoiceLang: android.widget.Spinner
    private lateinit var spinnerVoice: android.widget.Spinner
    private data class VoiceChoice(val id: String, val label: String, val kind: String)
    private var voiceChoices: List<VoiceChoice> = emptyList()
    private lateinit var btnVoiceGenerate: MaterialButton
    private lateinit var voiceStatus: TextView
    private lateinit var btnCloneVoice: MaterialButton
    private lateinit var cloneStatus: TextView
    private var voiceRefUri: android.net.Uri? = null
    private var ttsPlayer: android.media.MediaPlayer? = null
    private val voiceLangList = listOf("sk", "en", "cs", "de", "pl", "hu", "uk", "es", "fr", "it")
    private lateinit var tasksContainer: LinearLayout
    private lateinit var tasksEmpty: TextView
    private lateinit var btnAddTask: MaterialButton
    private var onFolderPicked: ((android.net.Uri) -> Unit)? = null

    private lateinit var screenHost: android.widget.FrameLayout
    private lateinit var screenServer: View
    private lateinit var screenGenerate: View
    private lateinit var screenTranscribe: View
    private lateinit var screenVideo: View
    private lateinit var screenUpscale: View
    private lateinit var screenCaption: View
    private lateinit var screenOutputs: View
    private lateinit var screenModels: View
    private lateinit var screenSettings: View
    private lateinit var outputsList: android.widget.ListView
    private lateinit var outputsSearch: EditText
    private lateinit var outputsFilters: com.google.android.material.chip.ChipGroup
    private lateinit var outputsCount: TextView
    private lateinit var outputsEmpty: TextView
    private lateinit var btnSaveAllOutputs: MaterialButton
    private var outputsAdapter: OutputsAdapter? = null
    private var outputsAll: List<OutputFile> = emptyList()
    private var outputsKind: String? = null

    private lateinit var spinnerTheme: android.widget.Spinner
    private lateinit var spinnerLanguage: android.widget.Spinner
    private lateinit var spinnerAcceleration: android.widget.Spinner
    private lateinit var spinnerConnectionMode: android.widget.Spinner
    private lateinit var spinnerDeviceRole: android.widget.Spinner
    private lateinit var editRemoteHost: EditText
    private lateinit var spinnerServerMode: android.widget.Spinner
    private lateinit var switchWifiLock: androidx.appcompat.widget.SwitchCompat
    private lateinit var btnBattery: MaterialButton
    private lateinit var spinnerEndpoint: android.widget.Spinner
    private lateinit var btnAddEndpoint: MaterialButton
    private lateinit var btnDeleteEndpoint: MaterialButton
    private lateinit var textEndpointHint: TextView
    private lateinit var editCorsOrigins: EditText
    private var endpointProfiles: List<EndpointProfile> = emptyList()
    private lateinit var textBatteryStatus: TextView
    private lateinit var cardPcModels: com.google.android.material.card.MaterialCardView
    private lateinit var pcModelsStatus: TextView
    private lateinit var pcModelsContainer: LinearLayout
    private lateinit var btnRefreshPcModels: com.google.android.material.button.MaterialButton
    private lateinit var btnLlmSettings: android.widget.Button
    private lateinit var textRemoteStatus: TextView
    private var settingsReady = false
    private var videoUri: android.net.Uri? = null
    private var videoJobId: String = ""
    private lateinit var btnPickVideo: MaterialButton
    private lateinit var videoFileLabel: TextView
    private lateinit var checkVideoAsr: android.widget.CheckBox
    private lateinit var checkVideoOcr: android.widget.CheckBox
    private lateinit var videoOrderGroup: android.widget.RadioGroup
    private lateinit var spinnerVideoLang: android.widget.Spinner
    private lateinit var btnAnalyzeVideo: MaterialButton
    private lateinit var btnCancelVideo: MaterialButton
    private lateinit var videoProgress: android.widget.ProgressBar
    private lateinit var videoStatus: TextView
    private lateinit var videoOut: TextView
    private lateinit var screenInpaint: View
    private lateinit var btnPickInpaint: MaterialButton
    private lateinit var inpaintFileLabel: TextView
    private lateinit var btnPickMask: MaterialButton
    private lateinit var maskFileLabel: TextView
    private lateinit var spinnerPaintMode: android.widget.Spinner
    private lateinit var paintColor: EditText
    private lateinit var paintPrompt: EditText
    private lateinit var paintNegative: EditText
    private lateinit var paintGuidance: EditText
    private lateinit var paintStrength: android.widget.SeekBar
    private lateinit var btnInpaint: MaterialButton
    private lateinit var paintStatus: TextView
    private lateinit var paintImage: android.widget.ImageView
    private lateinit var btnSaveInpaint: MaterialButton
    private lateinit var screenTools: View
    private lateinit var captionOut: TextView
    private lateinit var captionImageLabel: TextView
    private lateinit var btnPickImageCaption: MaterialButton
    private lateinit var toolsInfo: TextView
    private lateinit var cadPrompt: EditText
    private lateinit var cadFormat: android.widget.Spinner
    private lateinit var btnCadGenerate: MaterialButton
    private lateinit var cadStatus: TextView

    private lateinit var activityLog: TextView
    private lateinit var btnClearLog: TextView
    private lateinit var btnCleanup: TextView

    private val logLines = ArrayDeque<String>()
    private val handler = Handler(Looper.getMainLooper())
    private var serverRunning = false

    // id modelu -> (progressBar, actionButton, meta)
    private val modelViews = mutableMapOf<String, Triple<ProgressBar, MaterialButton, TextView>>()
    private val finishedNotified = mutableSetOf<String>()

// UI state of sections: closed by default, open state survives re-render
    private val expandedKinds = mutableSetOf<String>()
    // Install rows rendered inside the curated catalogue, keyed by asset id.
    private val catalogueViews = mutableMapOf<String, Triple<ProgressBar, MaterialButton, TextView>>()

    private val livePoller = android.os.Handler(android.os.Looper.getMainLooper())
    private val liveTailExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var liveTailGeneration: Int = 0
    private val livePollRunnable = object : Runnable {        override fun run() {
            updateLiveUi()
            if (LiveCapture.status()["running"] == true) {
                livePoller.postDelayed(this, 500)
            }
        }
    }
    private val ticker = object : Runnable {
        override fun run() {
            refreshServerState()
            refreshDownloads()
            handler.postDelayed(this, 1500)
        }
    }

    private fun moveViewTo(viewId: Int, hostId: Int) {
        val v = findViewById<View>(viewId)
        val host = findViewById<android.view.ViewGroup>(hostId)
        (v.parent as? android.view.ViewGroup)?.removeView(v)
        host.addView(v)
    }

    private fun relocateOverviewCards() {
        moveViewTo(R.id.cardModels, R.id.modelsHost)
        moveViewTo(R.id.cardSettings, R.id.settingsHost)
        moveViewTo(R.id.cardActivity, R.id.activityHost)
    }

    private fun setupOutputsLibrary() {
        outputsList = findViewById(R.id.outputsList)
        outputsSearch = findViewById(R.id.outputsSearch)
        outputsFilters = findViewById(R.id.outputsFilters)
        outputsCount = findViewById(R.id.outputsCount)
        outputsEmpty = findViewById(R.id.outputsEmpty)
        btnSaveAllOutputs = findViewById(R.id.btnSaveAllOutputs)

        outputsAdapter = OutputsAdapter(
            this,
            mutableListOf(),
            { item -> openOutputFile(item) },
            { item -> if (deleteOutputFile(item)) refreshOutputsNative() },
            selectable = false,
        )
        outputsList.adapter = outputsAdapter
        outputsList.emptyView = outputsEmpty
        outputsSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { applyOutputsFilter() }
        })

        val filters = listOf(
            null to "All",
            "image" to "Images",
            "audio" to "Audio",
            "text" to "Text",
            "video" to "Video",
        )
        for ((kind, label) in filters) {
            val chip = com.google.android.material.chip.Chip(this).apply {
                id = View.generateViewId()
                text = label
                isCheckable = true
                isChecked = kind == null
                tag = kind
                textSize = 11f
                chipMinHeight = dp(30).toFloat()
                setOnCheckedChangeListener { _, checked ->
                    if (checked) {
                        outputsKind = kind
                        applyOutputsFilter()
                    }
                }
            }
            outputsFilters.addView(chip)
        }

        findViewById<MaterialButton>(R.id.btnRefreshOutputs).setOnClickListener {
            refreshOutputsNative()
        }
        findViewById<MaterialButton>(R.id.btnManageOutputs).setOnClickListener {
            showOutputsDialog()
        }
        btnSaveAllOutputs.setOnClickListener {
            Thread {
                val n = OutputStore.saveAllToDownloads(this)
                handler.post { toast("Saved $n file(s) to Download/Lenswright") }
            }.start()
        }
    }

    private fun refreshOutputsNative() {
        Thread {
            val items = OutputStore.list(this, limit = 500)
            val count = items.size
            val bytes = items.sumOf { it.size }
            handler.post {
                outputsAll = items
                outputsCount.text = "$count files · ${bytes / 1048576} MB"
                applyOutputsFilter()
            }
        }.start()
    }

    private fun applyOutputsFilter() {
        val byKind = if (outputsKind == null) outputsAll
        else outputsAll.filter { it.kind == outputsKind }
        val filtered = OutputSearch.filter(byKind, outputsSearch.text.toString())
        outputsAdapter?.setItems(filtered)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        manager = AppGraph.manager
        downloader = ModelDownloader(this)
        RuntimePackManager.init(this)

        statusDot = findViewById(R.id.statusDot)
        statusTitle = findViewById(R.id.statusTitle)
        statusDetail = findViewById(R.id.statusDetail)
        btnToggle = findViewById(R.id.btnToggle)
        btnAddModel = findViewById(R.id.btnAddModel)
        modelsContainer = findViewById(R.id.modelsContainer)
        settingsInfo = findViewById(R.id.settingsInfo)
        btnOutputs = findViewById(R.id.btnOutputs)
        btnOutputs.setOnClickListener { openOutputsTab() }
        spinnerTheme = findViewById(R.id.spinnerTheme)
        spinnerLanguage = findViewById(R.id.spinnerLanguage)
        spinnerAcceleration = findViewById(R.id.spinnerAcceleration)
        spinnerConnectionMode = findViewById(R.id.spinnerConnectionMode)
        spinnerDeviceRole = findViewById(R.id.spinnerDeviceRole)
        editRemoteHost = findViewById(R.id.editRemoteHost)
        spinnerServerMode = findViewById(R.id.spinnerServerMode)
        switchWifiLock = findViewById(R.id.switchWifiLock)
        btnBattery = findViewById(R.id.btnBattery)
        spinnerEndpoint = findViewById(R.id.spinnerEndpoint)
        btnAddEndpoint = findViewById(R.id.btnAddEndpoint)
        btnDeleteEndpoint = findViewById(R.id.btnDeleteEndpoint)
        textEndpointHint = findViewById(R.id.textEndpointHint)
        editCorsOrigins = findViewById(R.id.editCorsOrigins)
        textBatteryStatus = findViewById(R.id.textBatteryStatus)
        cardPcModels = findViewById(R.id.cardPcModels)
        pcModelsStatus = findViewById(R.id.pcModelsStatus)
        pcModelsContainer = findViewById(R.id.pcModelsContainer)
        btnRefreshPcModels = findViewById(R.id.btnRefreshPcModels)
        btnLlmSettings = findViewById(R.id.btnLlmSettings)
        textRemoteStatus = findViewById(R.id.textRemoteStatus)

        genPrompt = findViewById(R.id.genPrompt)
        genModel = findViewById(R.id.genModel)
        genStatus = findViewById(R.id.genStatus)
        genImage = findViewById(R.id.genImage)
        btnGenerate = findViewById(R.id.btnGenerate)
        btnParameters = findViewById(R.id.btnParameters)
        genParamsSummary = findViewById(R.id.genParamsSummary)
        genMetaRow = findViewById(R.id.genMetaRow)
        genThumbsScroll = findViewById(R.id.genThumbsScroll)
        genThumbs = findViewById(R.id.genThumbs)
        genMetaSize = findViewById(R.id.genMetaSize)
        genMetaSeed = findViewById(R.id.genMetaSeed)
        genMetaTime = findViewById(R.id.genMetaTime)
        genPromptCaption = findViewById(R.id.genPromptCaption)
        btnOpenLibrary = findViewById(R.id.btnOpenLibrary)
        btnPickAudio = findViewById(R.id.btnPickAudio)
        btnRecordAudio = findViewById(R.id.btnRecordAudio)
        audioFileLabel = findViewById(R.id.audioFileLabel)
        spinnerModel = findViewById(R.id.spinnerModel)
        spinnerLang = findViewById(R.id.spinnerLang)
        spinnerOutput = findViewById(R.id.spinnerOutput)
        spinnerQuality = findViewById(R.id.spinnerQuality)
        switchDeleteSource = findViewById(R.id.switchDeleteSource)
        switchGemma = findViewById(R.id.switchGemma)
        spinnerGemmaMode = findViewById(R.id.spinnerGemmaMode)
        btnTranscribe = findViewById(R.id.btnTranscribe)
        transcribeOut = findViewById(R.id.transcribeOut)
        transcribeProgress = findViewById(R.id.transcribeProgress)
        transcribeStatus = findViewById(R.id.transcribeStatus)
        btnPickVideo = findViewById(R.id.btnPickVideo)
        videoFileLabel = findViewById(R.id.videoFileLabel)
        checkVideoAsr = findViewById(R.id.checkVideoAsr)
        checkVideoOcr = findViewById(R.id.checkVideoOcr)
        videoOrderGroup = findViewById(R.id.videoOrderGroup)
        spinnerVideoLang = findViewById(R.id.spinnerVideoLang)
        btnAnalyzeVideo = findViewById(R.id.btnAnalyzeVideo)
        btnCancelVideo = findViewById(R.id.btnCancelVideo)
        videoProgress = findViewById(R.id.videoProgress)
        videoStatus = findViewById(R.id.videoStatus)
        videoOut = findViewById(R.id.videoOut)
        consoleOut = findViewById(R.id.consoleOut)
        consoleScroll = findViewById(R.id.consoleScroll)
        btnConsoleClear = findViewById(R.id.btnConsoleClear)
        btnConsoleClear.setOnClickListener {
            ConsoleLogger.clear()
            consoleOut.text = ""
            ConsoleLogger.log(ConsoleLogger.Level.BTN, "btn_console_clear", "clicked")
        }
        ConsoleLogger.setStore(FileConsoleStore(File(filesDir, "console.jsonl")))
        ConsoleLogger.setSink { entry -> handler.post { appendConsole(entry) } }
        ConsoleLogger.recent(300).forEach { consoleOut.append(it + "\n") }
        ConsoleLogger.log(
            ConsoleLogger.Level.INFO,
            "app",
            "MainActivity created · mode=${AppConfig.connectionMode} host=${AppConfig.remoteHost.ifBlank { "local" }}",
        )
        btnClearTranscript = findViewById(R.id.btnClearTranscript)
        btnPickImage = findViewById(R.id.btnPickImage)
        imageFileLabel = findViewById(R.id.imageFileLabel)
        btnUpscale = findViewById(R.id.btnUpscale)
        btnColorize = findViewById(R.id.btnColorize)
        btnCaption = findViewById(R.id.btnCaption)
        btnOcr = findViewById(R.id.btnOcr)
        visionOut = findViewById(R.id.visionOut)
        btnCopyLog = findViewById(R.id.btnCopyLog)
        btnSaveImage = findViewById(R.id.btnSaveImage)
        btnSaveTranscript = findViewById(R.id.btnSaveTranscript)
        btnCopyTranscript = findViewById(R.id.btnCopyTranscript)
        btnLiveStart = findViewById(R.id.btnLiveStart)
        btnLiveStop = findViewById(R.id.btnLiveStop)
        switchLiveMic = findViewById(R.id.switchLiveMic)
        switchLiveDevice = findViewById(R.id.switchLiveDevice)
        spinnerLiveModel = findViewById(R.id.spinnerLiveModel)
        spinnerLiveLang = findViewById(R.id.spinnerLiveLang)
        liveStatus = findViewById(R.id.liveStatus)
        liveTailMic = findViewById(R.id.liveTailMic)
        liveTailDevice = findViewById(R.id.liveTailDevice)
        btnLiveOutputs = findViewById(R.id.btnLiveOutputs)
        tabBar = findViewById(R.id.tabBar)
        bottomNav = findViewById(R.id.bottomNav)
        NavModel.load(getSharedPreferences("settings", MODE_PRIVATE).getString(NavModel.PREF_KEY, null))
        drawer = findViewById(R.id.drawerRoot)
        navView = findViewById(R.id.navView)
        // The 13-item drawer is retired in favour of the five-item bottom bar
        // plus the More sheet; keep the view for state compatibility only.
        drawer.setDrawerLockMode(androidx.drawerlayout.widget.DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
        btnMenu = findViewById(R.id.btnMenu)
        btnMenu.setOnClickListener {
            showNavSheet()
            ConsoleLogger.log(ConsoleLogger.Level.BTN, "btn_menu", "opened the More sheet")
        }
        bottomNav.setOnItemSelectedListener { item ->
            if (syncingBottomNav) return@setOnItemSelectedListener true
            val target = NavModel.screenFor(item.itemId)
            if (target == null) {
                showNavSheet()
                false
            } else {
                selectTab(target)
                true
            }
        }
        findViewById<MaterialButton>(R.id.btnRefresh).setOnClickListener {
            ConsoleLogger.log(ConsoleLogger.Level.BTN, "btn_refresh", "clicked")
            refreshServerState()
            refreshTasks()
            refreshOutputsNative()
        }
        navView.setNavigationItemSelectedListener { item ->
            val index = navIds.indexOf(item.itemId)
            if (index >= 0) selectTab(index)
            drawer.closeDrawers()
            true
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawer.isDrawerOpen(androidx.core.view.GravityCompat.START)) {
                    drawer.closeDrawer(androidx.core.view.GravityCompat.START)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
        screenHost = findViewById(R.id.screenHost)
        screenServer = findViewById(R.id.screenServer)
        screenGenerate = findViewById(R.id.screenGenerate)
        screenTranscribe = findViewById(R.id.screenTranscribe)
        screenVideo = findViewById(R.id.screenVideo)
        screenUpscale = findViewById(R.id.screenUpscale)
        screenCaption = findViewById(R.id.screenCaption)
        screenOutputs = findViewById(R.id.screenOutputs)
        screenModels = findViewById(R.id.screenModels)
        screenSettings = findViewById(R.id.screenSettings)
        screenTools = findViewById(R.id.screenTools)
        screenInpaint = findViewById(R.id.screenInpaint)
        screenTasks = findViewById(R.id.screenTasks)
        screenVoice = findViewById(R.id.screenVoice)
        voiceText = findViewById(R.id.voiceText)
        spinnerEmotion = findViewById(R.id.spinnerEmotion)
        spinnerVoiceLang = findViewById(R.id.spinnerVoiceLang)
        spinnerVoice = findViewById(R.id.spinnerVoice)
        btnVoiceGenerate = findViewById(R.id.btnVoiceGenerate)
        voiceStatus = findViewById(R.id.voiceStatus)
        btnCloneVoice = findViewById(R.id.btnCloneVoice)
        cloneStatus = findViewById(R.id.cloneStatus)
        btnAddTask = findViewById(R.id.btnAddTask)
        tasksContainer = findViewById(R.id.tasksContainer)
        tasksEmpty = findViewById(R.id.tasksEmpty)
        btnPickInpaint = findViewById(R.id.btnPickInpaint)
        inpaintFileLabel = findViewById(R.id.inpaintFileLabel)
        btnPickMask = findViewById(R.id.btnPickMask)
        maskFileLabel = findViewById(R.id.maskFileLabel)
        spinnerPaintMode = findViewById(R.id.spinnerPaintMode)
        paintColor = findViewById(R.id.paintColor)
        paintPrompt = findViewById(R.id.paintPrompt)
        paintNegative = findViewById(R.id.paintNegative)
        paintGuidance = findViewById(R.id.paintGuidance)
        paintStrength = findViewById(R.id.paintStrength)
        btnInpaint = findViewById(R.id.btnInpaint)
        paintStatus = findViewById(R.id.paintStatus)
        paintImage = findViewById(R.id.paintImage)
        btnSaveInpaint = findViewById(R.id.btnSaveInpaint)

        captionOut = findViewById(R.id.captionOut)
        ocrOut = findViewById(R.id.ocrOut)
        captionImageLabel = findViewById(R.id.captionImageLabel)
        btnPickImageCaption = findViewById(R.id.btnPickImageCaption)
        toolsInfo = findViewById(R.id.toolsInfo)
        cadPrompt = findViewById(R.id.cadPrompt)
        cadFormat = findViewById(R.id.cadFormat)
        btnCadGenerate = findViewById(R.id.btnCadGenerate)
        cadStatus = findViewById(R.id.cadStatus)
        cadFormat.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("glb", "stl", "step", "obj"))
        btnCadGenerate.setOnClickListener { runCadGenerate() }

        activityLog = findViewById(R.id.activityLog)
        btnClearLog = findViewById(R.id.btnClearLog)
        btnCleanup = findViewById(R.id.btnCleanup)

        relocateOverviewCards()
        btnToggle.setOnClickListener { toggleServer() }
        btnAddModel.setOnClickListener { showAddModelDialog() }
        btnAddTask.setOnClickListener { showAddTaskDialog() }
        btnClearLog.setOnClickListener { logLines.clear(); renderLog() }
        btnCleanup.setOnClickListener {
            val n = OutputStore.deleteAll(this, null)
            downloader.allAssets().forEach { a -> downloader.uninstall(a.id) }
            log("cleanup: removed $n output file(s) + all installed models")
            renderModels()
        }
        btnCopyLog.setOnClickListener {
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Lenswright log", logLines.joinToString("\n")))
            toast("Full log copied (${logLines.size} lines)")
        }
        btnSaveImage.setOnClickListener {
            val bmp = lastBitmap
            if (bmp == null) { toast("No image"); return@setOnClickListener }
            if (saveBitmapToGallery(bmp)) toast("Saved to Pictures/Lenswright") else toast("Save failed")
        }
        btnSaveTranscript.setOnClickListener {
            if (lastTranscript.isBlank()) { toast("No transcript"); return@setOnClickListener }
            val title = lastTranscriptTitle.ifBlank { null }
            if (saveTextToDownloads(lastTranscript, title)) toast("Saved to Download/Lenswright") else toast("Save failed")
        }
        btnCopyTranscript.setOnClickListener {
            if (lastTranscript.isBlank()) { toast("No transcript"); return@setOnClickListener }
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Lenswright transcript", lastTranscript))
            toast("Transcript copied (${lastTranscript.length} chars)")
        }


        renderModels()
        initActions()

        tabLabels = listOf(
            getString(R.string.tab_server), getString(R.string.tab_generate),
            getString(R.string.tab_transcribe), "Video", getString(R.string.tab_upscale),
            getString(R.string.tab_caption), getString(R.string.tab_inpaint),
            getString(R.string.tab_tools), getString(R.string.title_voice),
            getString(R.string.tab_outputs), getString(R.string.tab_models),
            getString(R.string.tab_settings), getString(R.string.tab_tasks))
        screenList = listOf(
            screenServer, screenGenerate, screenTranscribe, screenVideo,
            screenUpscale, screenCaption, screenInpaint, screenTools, screenVoice,
            screenOutputs, screenModels, screenSettings, screenTasks,
        )
        tabIcons = listOf(
            R.drawable.ic_tab_overview, R.drawable.ic_tab_generate,
            R.drawable.ic_tab_transcribe, R.drawable.ic_output_video,
            R.drawable.ic_tab_upscale, R.drawable.ic_tab_caption, R.drawable.ic_tab_edit,
            R.drawable.ic_tab_tools, R.drawable.ic_mic,
            R.drawable.ic_tab_outputs, R.drawable.ic_tab_models,
            R.drawable.ic_tab_settings, R.drawable.ic_tab_tasks)
        val tabWidth = (100 * resources.displayMetrics.density).toInt()
        for ((index, label) in tabLabels.withIndex()) {
            val btn = MaterialButton(this).apply {
                text = label
                textSize = 10f
                isAllCaps = false
                isSingleLine = true
                cornerRadius = 12
                minWidth = tabWidth
                minimumWidth = tabWidth
                setPadding(8, 8, 8, 8)
                minHeight = 72
                insetTop = 0
                insetBottom = 0
                iconGravity = MaterialButton.ICON_GRAVITY_TOP
                iconSize = dp(20)
                iconPadding = dp(2)
                setIconResource(tabIcons[index])
                iconTint = android.content.res.ColorStateList.valueOf(getColor(R.color.lenswright_text))
                gravity = android.view.Gravity.CENTER
                textAlignment = android.view.View.TEXT_ALIGNMENT_CENTER
                layoutParams = android.widget.LinearLayout.LayoutParams(tabWidth, 72)
                setOnClickListener { selectTab(index) }
            }
            tabBar.addView(btn)
            tabButtons.add(btn)
        }
        applyBottomNav()
        selectTab(0)
        // Headless start for tests / automation:
        //   adb shell am start -n eu.odysseus.diffusion/eu.dracievajko.lenswright.MainActivity --ez start_server true
        if (intent?.getBooleanExtra("start_server", false) == true) {
            window.decorView.post { ensureServerStarted() }
        }
        tabBar.post { selectTab(0) }

        renderLog()
        settingsInfo.text = "loading..."
        log("app started")
        refreshServerState()
        refreshTasks()
        setupOutputsLibrary()
        refreshOutputsNative()
        handler.postDelayed(ticker, 1500)
    }

    override fun onNewIntent(intent: android.content.Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        // `am start` on an already running activity delivers here, not to onCreate.
        if (intent?.getBooleanExtra("start_server", false) == true) {
            window.decorView.post { ensureServerStarted() }
        }
    }

    /** Default output folder browser: open, share and clear what the jobs produced. */
    private fun showOutputsDialog() {
        val fullItems = OutputStore.list(this).toMutableList()
        val (count, bytes) = OutputStore.total(this)
        if (fullItems.isEmpty()) {
            toast("No outputs yet")
            return
        }

        val dialog = android.app.AlertDialog.Builder(this)
        val view = layoutInflater.inflate(R.layout.dialog_outputs, null)
        dialog.setView(view)

        val rv: android.widget.ListView = view.findViewById(R.id.listOutputs)
        val search: EditText = view.findViewById(R.id.editSearchOutputs)
        val emptyView: TextView = view.findViewById(R.id.textOutputsEmpty)
        val spinnerSort: android.widget.Spinner = view.findViewById(R.id.spinnerSortOutputs)
        val btnSelectAll: com.google.android.material.button.MaterialButton = view.findViewById(R.id.btnSelectAllOutputs)
        val btnDeleteSelected: com.google.android.material.button.MaterialButton = view.findViewById(R.id.btnDeleteSelectedOutputs)
        val btnDeleteAll: com.google.android.material.button.MaterialButton = view.findViewById(R.id.btnDeleteAllOutputs)
        val btnDownloadAll: com.google.android.material.button.MaterialButton = view.findViewById(R.id.btnDownloadAllOutputs)
        rv.emptyView = emptyView

        // Sort spinner
        val sortAdapter = android.widget.ArrayAdapter.createFromResource(
            this, R.array.sort_options, android.R.layout.simple_spinner_dropdown_item)
        spinnerSort.adapter = sortAdapter
        spinnerSort.setSelection(0) // date by default

        // Adapter. The delete callback drops the row immediately.
        lateinit var adapter: OutputsAdapter
        var currentSort = "date"
        fun applyFilter() {
            val sorted = when (currentSort) {
                "name" -> fullItems.sortedBy { it.name.lowercase() }
                "size" -> fullItems.sortedBy { it.size }
                else -> fullItems.sortedByDescending { it.lastModified }
            }
            adapter.setItems(OutputSearch.filter(sorted, search.text.toString()))
        }
        adapter = OutputsAdapter(this, fullItems.toMutableList(),
            { item -> openOutputFile(item) }, // onItemClick - open file
            { item ->
                if (deleteOutputFile(item)) {
                    adapter.removeItem(item)
                    fullItems.remove(item)
                }
            } // onDelete
        )
        rv.adapter = adapter
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { applyFilter() }
        })

        // Sort spinner change
        spinnerSort.setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>, view: android.view.View?, position: Int, id: Long) {
                currentSort = when (position) {
                    0 -> "date"
                    1 -> "name"
                    2 -> "size"
                    else -> "date"
                }
                applyFilter()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>) {}
        })

        // Select all
        btnSelectAll.setOnClickListener {
            adapter.selectAll()
        }

        // Delete selected
        btnDeleteSelected.setOnClickListener {
            val selected = adapter.getSelectedItems()
            if (selected.isEmpty()) {
                toast("No items selected")
                return@setOnClickListener
            }
            android.app.AlertDialog.Builder(this)
                .setTitle("Delete ${selected.size} item(s)?")
                .setMessage("Are you sure you want to delete the selected files?")
                .setPositiveButton("Delete") { _, _ -> adapter.deleteSelected() }
                .setNegativeButton("Cancel", null)
                .show()
            }

        // Delete all
        btnDeleteAll.setOnClickListener {
            android.app.AlertDialog.Builder(this)
                .setTitle("Delete all outputs?")
                .setMessage("Are you sure you want to delete all ${OutputStore.total(this).first} files?")
                .setPositiveButton("Delete All") { _, _ ->
                    val n = OutputStore.deleteAll(this)
                    adapter.setItems(emptyList())
                    fullItems.clear()
                    toast("Deleted $n file(s)")
                }
                .setNegativeButton("Cancel", null)
                .show()
            }

        // Download all to Downloads
        btnDownloadAll.setOnClickListener {
            Thread {
                val n = OutputStore.saveAllToDownloads(this)
                handler.post { toast("Saved $n file(s) to Download/Lenswright") }
            }.start()
        }

        dialog.setTitle("Outputs ($count files, ${bytes / 1048576} MB)")
            .setNegativeButton("Close", null)
            .show()
    }

    private fun deleteOutputFile(file: OutputFile): Boolean {
        val ok = OutputStore.deleteByPath(this, file.path)
        toast(if (ok) "Deleted ${file.name}" else "Delete failed")
        return ok
    }

    private fun openOutputFile(file: OutputFile) {
        val f = java.io.File(OutputStore.root(this), file.path)
        val mime = when (f.extension.lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "mp4" -> "video/mp4"
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            else -> "text/plain"
        }
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                this, "$packageName.files", f)
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: Exception) {
            toast("No app can open ${file.name}")
            log("open output failed: ${e.message}")
        }
    }

    override fun onDestroy() {
        if (isRecording) { try { mediaRecorder?.stop() } catch (_: Exception) { /* cleanup */ } }
        mediaRecorder?.release()
        mediaRecorder = null
        handler.removeCallbacks(ticker)
        livePoller.removeCallbacks(livePollRunnable)
        liveTailGeneration++
        liveTailExecutor.shutdownNow()
        super.onDestroy()    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 2003) {
            if (resultCode == android.app.Activity.RESULT_OK && data != null) {
                liveProjectionIntent = data
                startLiveCapture()
            } else {
                toast("Screen capture permission denied")
                pendingLiveStart = false
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2001 && grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (pendingLiveStart) {
                if (switchLiveDevice.isChecked) {
                    launchLiveProjectionConsent()
                } else {
                    startLiveCapture()
                }
            } else {
                startRecording()
            }
        } else if (requestCode == 2001) {
            toast("Microphone permission denied")
            pendingLiveStart = false
        }
    }

    // ---------- live transcription ----------
    private fun beginLiveStart() {
        pendingLiveStart = true
        val mic = switchLiveMic.isChecked
        val device = switchLiveDevice.isChecked
        if (!mic && !device) { toast("Select at least one source"); pendingLiveStart = false; return }
        if (!serverRunning) toggleServer()
        if (mic || device) {
            val granted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 2001)
                return
            }
        }
        if (device) {
            launchLiveProjectionConsent()
        } else {
            startLiveCapture()
        }
    }

    private fun launchLiveProjectionConsent() {
        val mpm = getSystemService(android.content.Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), 2003)
    }

    private fun startLiveCapture() {
        pendingLiveStart = false
        Thread {
            try {
                LiveCapture.attach(this@MainActivity)
                val model = (spinnerLiveModel.selectedItem as? SpinnerItem)?.id
                    ?.takeIf { it.isNotBlank() }
                    ?: (downloader.allAssets().filter {
                        it.kind == "audio" && !it.id.startsWith("qwen3-asr")
                    }.firstOrNull()?.id ?: "whisper-tiny")
                val lang = spinnerLiveLang.selectedItem?.toString()?.takeIf { it.isNotBlank() } ?: "auto"
                val sources = mutableListOf<String>()
                if (switchLiveMic.isChecked) sources.add("mic")
                if (switchLiveDevice.isChecked) sources.add("device")                // create session
                val body = org.json.JSONObject().put("language", lang).put("model", model).toString()
                val resp = httpPostJson("http://127.0.0.1:8101/v1/live/sessions", body)
                val sid = if (resp != null) org.json.JSONObject(resp).optString("id") else ""
                if (sid.isBlank()) {
                    handler.post { toast("Failed to create live session"); updateLiveUi() }
                    return@Thread
                }
                liveSessionId = sid
                LiveCapture.start(this@MainActivity, sid, sources, model, lang, liveProjectionIntent)
                handler.post {
                    updateLiveUi()
                    livePoller.removeCallbacks(livePollRunnable)
                    livePoller.post(livePollRunnable)
                }
            } catch (e: Exception) {
                handler.post { toast("Live start failed: ${e.message}") }
            }
        }.start()
    }

    private fun updateLiveUi() {
        val st = LiveCapture.status()
        val running = st["running"] == true
        val reasons = st["source_reasons"] as? Map<*, *>
        val reasonText = reasons?.entries?.joinToString("; ") { "${it.key}: ${it.value}" } ?: ""
        liveStatus.text = if (running) {
            if (reasonText.isBlank()) "running: ${st["session_id"]}" else "running: ${st["session_id"]} (skipped: $reasonText)"
        } else "idle"
        btnLiveStart.isEnabled = !running
        btnLiveStop.isEnabled = running
        if (!running || liveSessionId.isBlank()) {
            if (!running) {
                liveTailGeneration++
                liveTailMic.text = ""
                liveTailDevice.text = ""
            }
            return
        }
        val gen = liveTailGeneration
        val sid = liveSessionId
        if (liveTailExecutor.isShutdown) return
        try {
            liveTailExecutor.execute {
                try {
                    val resp = httpGet("http://127.0.0.1:8101/v1/live/sessions/$sid")
                    if (resp == null) return@execute
                    val obj = org.json.JSONObject(resp)
                    val descs = obj.optJSONObject("descriptors")
                    val micUrl = descs?.optJSONObject("mic")?.optString("url")
                    val devUrl = descs?.optJSONObject("device")?.optString("url")
                    val micTail = fetchLastLine(micUrl)
                    val devTail = fetchLastLine(devUrl)
                    handler.post {
                        if (liveTailGeneration != gen) return@post
                        liveTailMic.text = micTail
                        liveTailDevice.text = devTail
                    }
                } catch (_: Exception) { }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { }
    }

    private fun fetchLastLine(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return try {
            val text = httpGet("http://127.0.0.1:8101" + url) ?: ""
            text.lines().lastOrNull { it.trim().isNotEmpty() } ?: ""
        } catch (_: Exception) { "" }
    }

    // ---------- server ----------


    /**
     * Idempotent start used by the `start_server` extra. The optimistic
     * `serverRunning` flag can be stale after the service died or the APK was
     * replaced, so check the real port before deciding.
     */
    private fun ensureServerStarted() {
        Thread {
            val alive = try {
                java.net.Socket("127.0.0.1", 8101).use { true }
            } catch (_: Exception) {
                false
            }
            handler.post {
                if (alive) {
                    serverRunning = true
                    renderServerState()
                } else {
                    serverRunning = false
                    toggleServer()
                }
            }
        }.start()
    }

    private fun toggleServer() {
        val prefs = getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
        if (serverRunning) {
            stopService(Intent(this, DiffusionService::class.java))
            serverRunning = false
            prefs.edit().putBoolean(ServerMode.LAST_RUNNING, false).apply()
            log("server stop requested")
            renderServerState()
        } else {
            val i = Intent(this, DiffusionService::class.java).apply {
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i)
                else startService(i)
                serverRunning = true
                prefs.edit().putBoolean(ServerMode.LAST_RUNNING, true)
                    .putBoolean(ServerMode.STARTED_BY_TASK, false).apply()
                log("server starting…")
            } catch (e: Throwable) {
                // Background start restrictions: report it instead of crashing.
                serverRunning = false
                log("server start blocked: ${e.message}. Open the app and tap START.")
                toast("Open the app and tap START")
            }
            renderServerState()
        }
    }

    /** Ping local :8101/health on a background thread; updates the status card. */

    /** Set a MaterialButton's fill and text colour while keeping its rounded shape. */
    private fun tintButton(btn: com.google.android.material.button.MaterialButton, bg: Int, fg: Int) {
        val bgColor = androidx.core.content.ContextCompat.getColor(this, bg)
        val fgColor = androidx.core.content.ContextCompat.getColor(this, fg)
        btn.backgroundTintList = android.content.res.ColorStateList.valueOf(bgColor)
        btn.setTextColor(fgColor)
        btn.iconTint = android.content.res.ColorStateList.valueOf(fgColor)
    }

    private fun refreshServerState() {
        Thread {
            val json = httpGet("http://127.0.0.1:8101/health")
            val parsed = try {
                if (json != null) JSONObject(json) else null
            } catch (_: Exception) { null }
            handler.post {
                findViewById<TextView>(R.id.navHeaderStatus)?.text = if (parsed != null)
                    "server running · :8101" else "server stopped"
                if (parsed != null) {
                    serverRunning = true
                    val loaded = parsed.optString("current_model", "")
                    val device = parsed.optString("device", "?")
                    val loading = parsed.optBoolean("loading", false)
                    val model = parsed.optString("model", "?")
                    statusTitle.text = getString(R.string.server_running)
                    statusDetail.text = buildString {
                        append("http://127.0.0.1:8101  ·  device=$device\n")
                        if (model.isNotBlank()) append("default=$model") else append("no default model")
                        if (loaded.isNotBlank()) append("  loaded=$loaded")
                        if (loading) append("  loading…")
                    }
                    btnToggle.text = getString(R.string.btn_stop)
                    tintButton(btnToggle, R.color.lenswright_red, R.color.lenswright_white)
                    statusDot.setBackgroundResource(R.drawable.dot_running)
                    refreshSettings()
                            } else {
                    if (serverRunning) {
                        statusTitle.text = getString(R.string.server_starting)
                        statusDetail.text = "waiting for http://127.0.0.1:8101/health"
                        statusDot.setBackgroundResource(R.drawable.dot_busy)
                    } else {
                        renderServerState()
                    }
                }
            }
        }.start()
    }

    private fun renderServerState() {
        if (serverRunning) {
            statusTitle.text = getString(R.string.server_starting)
            statusDetail.text = "waiting for http://127.0.0.1:8101/health"
            statusDot.setBackgroundResource(R.drawable.dot_busy)
            btnToggle.text = getString(R.string.btn_stop)
            tintButton(btnToggle, R.color.lenswright_red, R.color.lenswright_white)
        } else {
            statusTitle.text = getString(R.string.server_stopped)
            statusDetail.text = "Press START to run the local API on port 8101"
            statusDot.setBackgroundResource(R.drawable.dot_stopped)
            btnToggle.text = getString(R.string.btn_start)
            tintButton(btnToggle, R.color.lenswright_accent, R.color.lenswright_accent_on)
        }
    }


    /** Text-to-3D: the PC server builds the model, this app only sends the prompt. */
    private fun runCadGenerate() {
        val prompt = cadPrompt.text.toString().trim()
        if (prompt.isEmpty()) { toast("Describe the 3D model"); return }
        val base = AppConfig.activeBaseUrl()
        if (base.isBlank()) {
            cadStatus.text = "Set the PC server URL in Settings first (3D runs on the PC)."
            return
        }
        val fmt = cadFormat.selectedItem?.toString() ?: "glb"
        cadStatus.text = "Generating on PC…"
        btnCadGenerate.isEnabled = false
        Thread {
            val body = org.json.JSONObject().apply {
                put("prompt", prompt)
                put("format", fmt)
                put("request_id", "android-cad-" + System.currentTimeMillis())
            }.toString()
            val resp = httpPostJson("$base/v1/3d/generate", body)
            handler.post {
                btnCadGenerate.isEnabled = true
                val j = try {
                    if (resp != null) org.json.JSONObject(resp) else null
                } catch (_: Exception) { null }
                cadStatus.text = when {
                    j == null -> "No response from the PC server"
                    j.has("error") ->
                        ("Error: " + j.optString("error") + " " + j.optString("detail")).trim()
                    else -> {
                        val art = j.optJSONObject("artifact")
                        "Done: " + (art?.optString("path") ?: "model") +
                            "  (" + j.optString("engine") + ")"
                    }
                }
            }
        }.start()
    }

    private fun refreshSettings() {
        Thread {
            val json = httpGet("http://127.0.0.1:8101/v1/settings")
            val parsed = try { if (json != null) org.json.JSONObject(json) else null } catch (_: Exception) { null }
            handler.post {
                if (parsed != null) {
                    val sb = StringBuilder()
                    sb.append("version: ").append(parsed.optString("version")).append("\n")
                    sb.append("port: ").append(parsed.optInt("port")).append("\n")
                    sb.append("models_dir: ").append(parsed.optString("models_dir")).append("\n")
                    sb.append("default_audio: ").append(parsed.optString("default_audio_model")).append("\n")
                    sb.append("audio_models: ").append(parsed.optJSONArray("audio_models")?.join(", ") ?: "").append("\n")
                    val engines = parsed.optJSONObject("engines")
                    if (engines != null) {
                        sb.append("engines: torch=").append(engines.optBoolean("torch"))
                            .append(" cuda=").append(engines.optBoolean("cuda"))
                            .append(" onnx=").append(engines.optBoolean("onnxruntime"))
                            .append(" whisper=").append(engines.optBoolean("whisper_native")).append("\n")
                        sb.append("heap_free=").append(engines.optInt("java_heap_free_mb")).append("MB")
                            .append(" heap_max=").append(engines.optInt("java_heap_max_mb")).append("MB")
                    }
                    settingsInfo.text = sb.toString()
                } else {
                    settingsInfo.text = "server not running"
                }
            }
        }.start()
    }

    private fun pollPcInstallProgress(modelId: String) {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            var done = false
            while (!done) {
                kotlinx.coroutines.delay(2000)
                try {
                    val progress = PcModelClient.progress(modelId)
                    val json = org.json.JSONObject(progress)
                    val state = json.optString("state", "idle")
                    val pct = json.optInt("percent", 0)
                    pcModelsStatus.text = "$modelId: $state $pct%"
                    if (state == "done" || state == "error" || state == "cancelled") {
                        done = true
                        refreshPcModels()
                    }
                } catch (e: Exception) {
                    done = true
                }
            }
        }
    }

    private fun refreshAudioModels() {
        val local = (downloader.allAssets() + downloader.orphanAssets())
            .filter { it.kind == "audio" }
        val mode = AppConfig.connectionMode
        val previous = (spinnerModel.selectedItem as? SpinnerItem)?.id
        if (mode == "local") {
            applyAudioPicker(ModelPicker.build(local, emptyList(), mode, { downloader.isReady(it) }, previous))
            return
        }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            val pc = runCatching { PcModelClient.listModels() }.getOrElse { emptyList() }
            applyAudioPicker(ModelPicker.build(local, pc, mode, { downloader.isReady(it) }, previous))
        }
    }

    private fun applyAudioPicker(result: ModelPicker.PickerResult) {
        val items = if (result.empty) listOf(SpinnerItem("", getString(R.string.label_no_installed_model)))
        else result.choices.map { SpinnerItem(it.id, it.label) }
        spinnerModel.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, items)
        // Qwen3-ASR is offline mtmd inference, not a streaming Whisper model.
        val liveItems = items.filterNot { it.id.startsWith("qwen3-asr") }
            .ifEmpty { listOf(SpinnerItem("", getString(R.string.label_no_installed_model))) }
        spinnerLiveModel.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, liveItems)
        if (!result.empty) {
            val index = result.choices.indexOfFirst { it.id == result.selectedId }.coerceAtLeast(0)
            spinnerModel.setSelection(index)
            spinnerLiveModel.setSelection(index)
            transcribeStatus.text = ""
            btnTranscribe.isEnabled = true
            ConsoleLogger.log(
                ConsoleLogger.Level.INFO,
                "models",
                "installed audio models: ${result.choices.joinToString { it.id }} · selected=${result.selectedId}",
            )
        } else {
            transcribeStatus.text = getString(R.string.hint_no_installed_model)
            btnTranscribe.isEnabled = false
            ConsoleLogger.log(ConsoleLogger.Level.WARN, "models", "no installed audio model; transcribe disabled")
        }
    }

    private fun refreshPcModels() {
        val host = AppConfig.remoteHost.trim()
        if (host.isBlank()) {
            pcModelsStatus.text = "No PC URL set. Configure in Settings."
            cardPcModels.visibility = View.GONE
            return
        }
        cardPcModels.visibility = View.VISIBLE
        pcModelsStatus.text = "Loading PC models..."
        pcModelsContainer.removeAllViews()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            try {
                val models = PcModelClient.listModels()
                pcModelsStatus.text = "${models.size} models on PC"
                for (m in models) {
                    val row = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(0, 8, 0, 8)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                    }
                    val topRow = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                    }
                    val label = TextView(this@MainActivity).apply {
                        text = "${m.label}  ${if (m.installed) "[installed]" else "[not installed]"}"
                        textSize = 13f
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val btn = com.google.android.material.button.MaterialButton(this@MainActivity).apply {
                        text = if (m.installed) "Uninstall" else "Install"
                        textSize = 11f
                        isAllCaps = false
                        setPadding(12, 4, 12, 4)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                        setOnClickListener {
                            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                                try {
                                    if (m.installed) PcModelClient.uninstall(m.id)
                                    else {
                                        PcModelClient.install(m.id)
                                        // Poll progress
                                        pollPcInstallProgress(m.id)
                                    }
                                    refreshPcModels()
                                } catch (e: Exception) {
                                    pcModelsStatus.text = "Error: ${e.message}"
                                }
                            }
                        }
                    }
                    topRow.addView(label)
                    topRow.addView(btn)
                    row.addView(topRow)

                    // Progress bar (shown for downloading models)
                    if (m.installState == "downloading" || m.installState == "preparing") {
                        val progress = android.widget.ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                            isIndeterminate = false
                            max = 100
                            progress = m.installProgress
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            ).apply { topMargin = 4 }
                        }
                        row.addView(progress)
                        val progressText = TextView(this@MainActivity).apply {
                            text = "${m.installProgress}%  ${m.installState}"
                            textSize = 10f
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            )
                        }
                        row.addView(progressText)
                    }
                    pcModelsContainer.addView(row)
                }
            } catch (e: Exception) {
                pcModelsStatus.text = "Failed to load PC models: ${e.message}"
            }
        }
    }

    private fun updateRemoteStatusText() {
        val host = AppConfig.remoteHost.trim()
        val mode = AppConfig.connectionMode
        textRemoteStatus.text = when (mode) {
            "remote" -> if (host.isBlank()) "Remote mode — no PC URL set, jobs cannot be forwarded"
                       else "Remote mode — this PC is the server: $host"
            "auto" -> if (host.isBlank()) "Auto mode — no PC URL set, phone server only"
                      else "Auto mode — PC server at $host first, then phone fallback"
            else -> "Local mode — this phone is the server (offline)"
        }
    }

    // ---------- models ----------

/** Models grouped by kind; sections are closed by default and animated. */
    private fun renderModels() {
        modelsContainer.removeAllViews()
        modelViews.clear()
        catalogueViews.clear()
        val assets = downloader.allAssets()
        val installedIds = assets.map { it.id }.toHashSet()
        val catalogue = runCatching { Catalogue.loadWithOverlay(this) }.getOrElse { emptyList() }

        fun catalogueCategoryToKind(cat: String): String? = when (cat.lowercase()) {
            "image_generation", "image_generation_editing" -> "image"
            "ocr", "ocr_document_ai" -> "ocr"
            "transcription" -> "audio"
            "vision_language", "vision_language_vision_tasks" -> "vlm"
            "upscaling_restoration", "face_restoration", "colorization" -> "upscale"
            "background_removal", "segmentation" -> "colorize"
            else -> null
        }

        for (kind in ModelCatalog.kinds) {
            val group = assets.filter { it.kind == kind }
            val catGroup = catalogue.filter { 
                catalogueCategoryToKind(it.category) == kind && 
                !installedIds.contains(it.id) &&
                !installedIds.contains(it.id.replace("-android", ""))
            }

            val total = group.size + catGroup.size
            if (total == 0) continue

            val header = layoutInflater.inflate(R.layout.item_model_section, modelsContainer, false)
            val chevron = header.findViewById<ImageView>(R.id.sectionChevron)
            val title = header.findViewById<TextView>(R.id.sectionTitle)
            val count = header.findViewById<TextView>(R.id.sectionCount)
            title.text = ModelCatalog.kindLabel(kind)
            count.text = "$total models"

            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }

            header.setOnClickListener { toggleSection(kind, chevron, body) }

            modelsContainer.addView(header)
            modelsContainer.addView(body)

            fun addAssetRow(asset: ModelAsset) {
                val row = layoutInflater.inflate(R.layout.item_model, body, false)
                val name = row.findViewById<TextView>(R.id.modelName)
                val meta = row.findViewById<TextView>(R.id.modelMeta)
                val action = row.findViewById<MaterialButton>(R.id.modelAction)
                val progress = row.findViewById<ProgressBar>(R.id.modelProgress)

                name.text = asset.title
                val quant = if (asset.quant == "unknown") "" else " · ${asset.quant}"
                val format = if (asset.format.isBlank()) "" else " · ${asset.format}"
                meta.text = "${asset.sizeMb} MB$quant$format · ${asset.engine}"
                action.setOnClickListener {
                    if (downloader.isReady(asset.id)) confirmUninstall(asset) else startDownload(asset)
                }

                body.addView(row)
                modelViews[asset.id] = Triple(progress, action, meta)
                renderModelRow(asset)
            }

            fun addSubHeader(text: String) {
                body.addView(TextView(this).apply {
                    this.text = text
                    textSize = 11f
                    setTextColor(getColor(R.color.lenswright_muted))
                    setPadding(dp(12), dp(8), dp(12), dp(2))
                })
            }

            // Split each section into Installed / Available when both exist,
            // so installed models are easy to find at the top.
            val installedGroup = group.filter { downloader.isReady(it.id) }
            val availableGroup = group.filter { !downloader.isReady(it.id) }
            if (installedGroup.isNotEmpty() && availableGroup.isNotEmpty()) {
                addSubHeader("INSTALLED")
                installedGroup.forEach { addAssetRow(it) }
                addSubHeader("AVAILABLE")
                availableGroup.forEach { addAssetRow(it) }
            } else {
                group.forEach { addAssetRow(it) }
            }

            for (model in catGroup) {
                val row = layoutInflater.inflate(R.layout.item_model, body, false)
                val name = row.findViewById<TextView>(R.id.modelName)
                val meta = row.findViewById<TextView>(R.id.modelMeta)
                val action = row.findViewById<MaterialButton>(R.id.modelAction)
                val progress = row.findViewById<ProgressBar>(R.id.modelProgress)

                name.text = "${model.tier} · ${model.name}"
                val size = model.downloadGb?.let { "$it GB" } ?: "size unknown"
                val ram = model.freeRamTargetGb?.let { " · $it GB target" } ?: ""
                val licence = model.license.lowercase()
                val licenceWarning = licence.isEmpty() ||
                    listOf("non-commercial", "research", "community", "bria",
                        "gemma terms", "check", "verify").any { it in licence }
                val profile = runCatching { DeviceProfiler.profile(this) }.getOrNull()
                val fit = profile?.let { Compatibility.evaluate(model, it) }
                val status = fit?.get("status") as? String ?: "UNKNOWN_REQUIREMENTS"
                meta.text =
                    "${if (licenceWarning) "⚠ " else ""}$status · $size$ram · " +
                    "${model.category.replace('_', ' ')} · ${model.license} · ${model.runtime}"
                val androidAsset = downloader.findAsset(model.id)
                if (androidAsset != null && androidAsset.hasSource) {
                    action.text = "Download"
                    action.setOnClickListener { startDownload(androidAsset) }
                } else {
                    action.text = "Source"
                    action.setOnClickListener {
                        if (model.downloadUrl.isNotBlank()) {
                            startActivity(Intent(Intent.ACTION_VIEW,
                                android.net.Uri.parse(model.downloadUrl)))
                        }
                    }
                }
                progress.visibility = View.GONE

                body.addView(row)
            }

// Restore open sections without animation (e.g. after adding a custom model).
            if (kind in expandedKinds) {
                body.visibility = View.VISIBLE
                chevron.rotation = 90f
            }
        }
        renderOrphanSection()
    }

    /** Folders left behind by removed catalogue entries still occupy disk. */
    private fun renderOrphanSection() {
        val ids = downloader.orphanIds()
        if (ids.isEmpty()) return
        val header = layoutInflater.inflate(R.layout.item_model_section, modelsContainer, false)
        header.findViewById<TextView>(R.id.sectionTitle).text = "Obsolete downloads"
        header.findViewById<TextView>(R.id.sectionCount).text = ids.size.toString()
        val chevron = header.findViewById<ImageView>(R.id.sectionChevron)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        header.setOnClickListener { toggleSection("orphans", chevron, body) }
        modelsContainer.addView(header)
        modelsContainer.addView(body)
        for (id in ids) {
            val row = layoutInflater.inflate(R.layout.item_model, body, false)
            row.findViewById<TextView>(R.id.modelName).text = id
            row.findViewById<TextView>(R.id.modelMeta).text =
                "${downloader.installedSizeMb(id)} MB · removed from the catalogue"
            row.findViewById<ProgressBar>(R.id.modelProgress).visibility = View.GONE
            val action = row.findViewById<MaterialButton>(R.id.modelAction)
            action.text = "Delete"
            action.setOnClickListener {
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Delete $id?")
                    .setMessage("Removes ${downloader.installedSizeMb(id)} MB from this phone.")
                    .setPositiveButton("Delete") { _, _ ->
                        downloader.uninstall(id)
                        log("deleted obsolete model $id")
                        renderModels()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            body.addView(row)
        }
        if ("orphans" in expandedKinds) body.visibility = View.VISIBLE
    }

    /**
     * Catalogue entries that have no local install package. Entries whose
     * package is already listed in the sections above are intentionally not
     * repeated: the Models tab is one list, not a list inside a list.
     */
    private fun renderCatalogueSection() {
        val models = runCatching { Catalogue.loadWithOverlay(this) }.getOrElse { return }
        if (models.isEmpty()) return
        val aliases = runCatching { Catalogue.loadAliases(this) }.getOrElse { emptyList() }
            .filter { it.platform == "android" }
            .groupBy { it.catalogueId }
        fun localAsset(model: CatalogueModel): ModelAsset? =
            downloader.findAsset(model.id)
                ?: aliases[model.id]?.firstNotNullOfOrNull { a -> downloader.findAsset(a.localId) }
        val visible = models.filter { localAsset(it) == null }
        if (visible.isEmpty()) return

        val header = layoutInflater.inflate(R.layout.item_model_section, modelsContainer, false)
        header.findViewById<TextView>(R.id.sectionTitle).text = "Catalogue sources (not installed)"
        header.findViewById<TextView>(R.id.sectionCount).text = visible.size.toString()
        val chevron = header.findViewById<ImageView>(R.id.sectionChevron)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        header.setOnClickListener { toggleSection("catalogue", chevron, body) }
        modelsContainer.addView(header)
        modelsContainer.addView(body)
        val profile = runCatching { DeviceProfiler.profile(this) }.getOrNull()
        for ((category, group) in visible.groupBy { it.category }.toSortedMap()) {
            val categoryLabel = category.replace('_', ' ')
                .replaceFirstChar { it.uppercase() }
            val subKey = "catalogue:$category"
            val subHeader = layoutInflater.inflate(R.layout.item_model_section, body, false)
            subHeader.findViewById<TextView>(R.id.sectionTitle).text = categoryLabel
            subHeader.findViewById<TextView>(R.id.sectionCount).text = group.size.toString()
            val subChevron = subHeader.findViewById<ImageView>(R.id.sectionChevron)
            val subBody = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
            }
            subHeader.setOnClickListener { toggleSection(subKey, subChevron, subBody) }
            body.addView(subHeader)
            body.addView(subBody)

            for (model in group) {
                val row = layoutInflater.inflate(R.layout.item_model, subBody, false)
                row.findViewById<TextView>(R.id.modelName).text = "${model.tier} · ${model.name}"
                val size = model.downloadGb?.let { "$it GB" } ?: "size unknown"
                val ram = model.freeRamTargetGb?.let { " · $it GB target" } ?: ""
                val fit = profile?.let { Compatibility.evaluate(model, it) }
                val status = fit?.get("status") as? String ?: "UNKNOWN_REQUIREMENTS"
                val licence = model.license.lowercase()
                val licenceWarning = licence.isEmpty() ||
                    listOf("non-commercial", "research", "community", "bria",
                        "gemma terms", "check", "verify").any { it in licence }
                val meta = row.findViewById<TextView>(R.id.modelMeta)
                meta.text =
                    "${if (licenceWarning) "⚠ " else ""}$status · " +
                    "${model.category.replace('_', ' ')} · $size$ram · " +
                    "${model.license} · ${model.runtime}"
                val action = row.findViewById<MaterialButton>(R.id.modelAction)
                val progress = row.findViewById<ProgressBar>(R.id.modelProgress)
                val androidAsset = downloader.findAsset(model.id)
                if (androidAsset != null && androidAsset.hasSource) {
                    action.text = "Download"
                    action.setOnClickListener { startDownload(androidAsset) }
                } else {
                    action.text = "Source"
                    action.setOnClickListener {
                        if (model.downloadUrl.isNotBlank()) {
                            startActivity(Intent(Intent.ACTION_VIEW,
                                android.net.Uri.parse(model.downloadUrl)))
                        }
                    }
                }
                progress.visibility = View.GONE
                row.setOnClickListener {
                    val reasons = (fit?.get("warnings") as? List<*>)?.filterNotNull()
                        ?.joinToString("\n").orEmpty()
                    val evidence = (fit?.get("evidence") as? List<*>)?.filterNotNull()
                        ?.joinToString("\n").orEmpty()
                    android.widget.Toast.makeText(
                        this,
                        listOf(model.role, status, reasons, evidence)
                            .filter { it.isNotBlank() }.joinToString("\n"),
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
                subBody.addView(row)
            }
        }
        if ("catalogue" in expandedKinds) body.visibility = View.VISIBLE
    }

// ---------- collapsible sections (animated) ----------

    private fun toggleSection(kind: String, chevron: ImageView, body: LinearLayout) {
        val expanded = body.visibility == View.VISIBLE
        if (expanded) {
            collapse(body)
            expandedKinds.remove(kind)
            chevron.animate().rotation(0f).setDuration(220)
                .setInterpolator(DecelerateInterpolator()).start()
        } else {
            expand(body)
            expandedKinds.add(kind)
            chevron.animate().rotation(90f).setDuration(220)
                .setInterpolator(DecelerateInterpolator()).start()
        }
    }

    private fun expand(view: View) {
        view.visibility = View.VISIBLE
        view.measure(
            View.MeasureSpec.makeMeasureSpec(
                modelsContainer.width.coerceAtLeast(1),
                View.MeasureSpec.EXACTLY,
            ),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val target = view.measuredHeight
        if (target <= 0) {
            view.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            view.requestLayout()
            return
        }
        val lp = view.layoutParams
        lp.height = 0
        view.layoutParams = lp

        ValueAnimator.ofInt(0, target).apply {
            duration = 260
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                lp.height = it.animatedValue as Int
                view.requestLayout()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    view.requestLayout()
                }
            })
            start()
        }
    }

    private fun collapse(view: View) {
        val start = view.height.takeIf { it > 0 } ?: run {
            view.visibility = View.GONE
            return
        }
        val lp = view.layoutParams
        ValueAnimator.ofInt(start, 0).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                lp.height = it.animatedValue as Int
                view.requestLayout()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    view.visibility = View.GONE
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    view.requestLayout()
                }
            })
            start()
        }
    }

    private fun renderModelRow(asset: ModelAsset) {
        modelViews[asset.id]?.let { renderModelRowFor(asset, it) }
        catalogueViews[asset.id]?.let { renderModelRowFor(asset, it) }
    }

    private fun renderModelRowFor(
        asset: ModelAsset,
        views: Triple<ProgressBar, MaterialButton, TextView>,
    ) {
        val (progress, action, meta) = views
        val ready = downloader.isReady(asset.id)
        val p = downloader.progress(asset.id)
        val downloading = p != null && (p.state == InstallState.QUEUED ||
            p.state == InstallState.DOWNLOADING || p.state == InstallState.VERIFYING)

        when {
            downloading -> {
                progress.visibility = ProgressBar.VISIBLE
                progress.progress = p!!.percent
                action.text = "Stop ${p.percent}%"
                action.isEnabled = true
                tintButton(action, R.color.lenswright_red, R.color.lenswright_white)
                action.setOnClickListener {
                    ConsoleLogger.log(ConsoleLogger.Level.BTN, "model_cancel", asset.id)
                    downloader.cancel(asset.id)
                    log("cancelled ${asset.id}")
                    renderModelRow(asset)
                }
                meta.text = if (p.state == InstallState.VERIFYING) "verifying…"
                else "${fmtBytes(p.bytesDone)} / ${fmtBytes(p.bytesTotal)} · ${asset.engine}"
            }
            ready -> {
                val mb = downloader.installedSizeMb(asset.id)
                action.text = "Uninstall"
                action.isEnabled = true
                tintButton(action, R.color.lenswright_red, R.color.lenswright_white)
                action.setOnClickListener { confirmUninstall(asset) }
                progress.visibility = ProgressBar.GONE
                meta.text = "${asset.sizeMb} MB · ${asset.engine} · installed ($mb MB)"
            }
            p?.state == InstallState.FAILED -> {
                progress.visibility = ProgressBar.GONE
                action.text = "Retry"
                action.isEnabled = true
                tintButton(action, R.color.lenswright_accent, R.color.lenswright_accent_on)
                action.setOnClickListener { startDownload(asset) }
                meta.text = "${asset.sizeMb} MB · failed: ${p.error.take(70)}"
            }
            !asset.hasSource -> {
                action.text = "N/A"
                action.isEnabled = false
                progress.visibility = ProgressBar.GONE
                meta.text = "${asset.sizeMb} MB · no source"
            }
            else -> {
                action.text = if (asset.custom) "Download" else "Install"
                action.isEnabled = true
                tintButton(action, R.color.lenswright_accent, R.color.lenswright_accent_on)
                action.setOnClickListener { startDownload(asset) }
                progress.visibility = ProgressBar.GONE
                val badge = if (asset.runsOnDevice) asset.engine else asset.engine + " (experimental)"
                val warn = modelDeviceWarning(asset)
                meta.text = "${asset.sizeMb} MB · $badge" + (if (warn.isNotEmpty()) "\n$warn" else "")
            }
        }
    }

    /**
     * Honest size warning for large models on this phone. The Download button
     * stays enabled: the user may still install and try the model, it just
     * warns that it is tight for the device's RAM.
     */
    private fun modelDeviceWarning(asset: ModelAsset): String {
        val sizeMb = asset.sizeMb
        if (sizeMb <= 0) return ""
        val am = getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val totalMb = mi.totalMem / 1048576L
        if (totalMb <= 0) return if (sizeMb > 4096) "⚠ large download (${sizeMb / 1024} GB)" else ""
        val totalGb = totalMb / 1024.0
        val sizeGb = sizeMb / 1024.0
        return when {
            sizeMb >= totalMb -> String.format(
                java.util.Locale.US,
                "⚠ too tight: %.1f GB model vs %.1f GB RAM — may fail to load, download still works",
                sizeGb, totalGb)
            sizeMb >= totalMb * 0.5 -> String.format(
                java.util.Locale.US,
                "⚠ large for this phone: %.1f GB model, %.1f GB RAM", sizeGb, totalGb)
            sizeMb > 4096 -> "⚠ large download (${(sizeGb + 0.5).toInt()} GB)"
            else -> ""
        }
    }

    private fun confirmUninstall(asset: ModelAsset) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Remove ${asset.id}?")
            .setMessage("Deletes weights (${downloader.installedSizeMb(asset.id)} MB on disk).")
            .setPositiveButton("Remove") { _, _ ->
                val ok = downloader.uninstall(asset.id)
                log(if (ok) "removed ${asset.id}" else "remove ${asset.id} FAILED")
                ConsoleLogger.log(
                    if (ok) ConsoleLogger.Level.SUCCESS else ConsoleLogger.Level.ERROR,
                    "model_uninstall",
                    "${asset.id} ${if (ok) "removed" else "FAILED"}",
                )
                renderModelRow(asset)
                refreshAudioModels()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startDownload(asset: ModelAsset) {
        if (!asset.hasSource) {
            log("${asset.id}: no verified download source")
            return
        }
        try {
            ConsoleLogger.log(
                ConsoleLogger.Level.INFO,
                "model_download",
                "enqueue ${asset.id} (${asset.sizeMb} MB, ${asset.files.size} files)",
            )
            downloader.enqueue(asset)
            log("downloading ${asset.id} (${asset.sizeMb} MB, ${asset.files.size} files)…")
            renderModelRow(asset)
        } catch (e: Exception) {
            ConsoleLogger.log(ConsoleLogger.Level.ERROR, "model_download", "${asset.id}: ${e.message}")
            log("download ${asset.id} failed: ${e.message}")
        }
    }

/** Poll progress directly from the downloader (no DownloadManager). */
    private fun refreshDownloads() {
        for ((assetId, views) in modelViews.entries + catalogueViews.entries) {
            val p = downloader.progress(assetId) ?: continue
            if (p.state == InstallState.DOWNLOADING || p.state == InstallState.QUEUED ||
                p.state == InstallState.VERIFYING
            ) {
                val (progress, action, meta) = views
                progress.visibility = ProgressBar.VISIBLE
                progress.progress = p.percent
                action.text = "Stop ${p.percent}%"
                meta.text = "${fmtBytes(p.bytesDone)} / ${fmtBytes(p.bytesTotal)}"
            } else if ((p.state == InstallState.DONE || p.state == InstallState.FAILED) &&
                finishedNotified.add("$assetId:${p.state}")
            ) {
                val asset = downloader.findAsset(assetId) ?: continue
                if (p.state == InstallState.DONE) {
                    log("${assetId} READY")
                    ConsoleLogger.log(ConsoleLogger.Level.SUCCESS, "model_download", "${assetId} READY")
                } else {
                    log("${assetId} FAILED: ${p.error}")
                    ConsoleLogger.log(ConsoleLogger.Level.ERROR, "model_download", "${assetId} FAILED: ${p.error}")
                }
                renderModelRow(asset)
                refreshAudioModels()
            }
        }
    }

/** Custom model: name + direct URL + kind. */
    private fun showAddModelDialog() {
        val pad = dp(16)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, 0)
        }
        val name = EditText(this).apply {
            hint = "name (e.g. my-model)"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val url = EditText(this).apply {
            hint = "https://…/model.gguf"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        val kind = EditText(this).apply {
            hint = "kind: audio / image / upscale / vlm / custom"
            inputType = InputType.TYPE_CLASS_TEXT
            setText("custom")
        }
        box.addView(name)
        box.addView(url)
        box.addView(kind)

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Add a model")
            .setMessage(
                "Download from a direct URL, or import a GGUF/ONNX/bin/safetensors " +
                    "file already on this phone. Both land in models/<name>/.")
            .setView(box)
            .setNeutralButton("Import file") { _, _ ->
                pendingModelName = name.text.toString().trim()
                pendingModelKind = kind.text.toString().trim().ifBlank { "custom" }
                pendingModelEngine = "auto"
                pickModelFile.launch(arrayOf("*/*"))
            }
            .setPositiveButton("Download") { _, _ ->
                val n = name.text.toString().trim()
                val u = url.text.toString().trim()
                val k = kind.text.toString().trim().ifBlank { "custom" }
                try {
                    val asset = downloader.addCustom(n, k, u)
                    log("added ${asset.id} (${asset.kind}) → models/${asset.id}")
                    renderModels()
                } catch (e: Exception) {
                    log("add model failed: ${e.message}")
                    toast(e.message ?: "add failed")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- actions (generate / transcribe / upscale / caption) ----------

    private var audioUri: android.net.Uri? = null
    private var imageUri: android.net.Uri? = null
    private var mediaRecorder: android.media.MediaRecorder? = null
    private var isRecording = false
    private var recordingFile: java.io.File? = null

    private val pickAudio = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                audioUri = uri
                audioFileLabel.text = uri.lastPathSegment ?: uri.toString()
            }
        }
    }

    private val pickVideo = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                videoUri = uri
                videoFileLabel.text = displayName(uri) ?: uri.toString()
            }
        }
    }

    private val pickVoiceRef = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                voiceRefUri = uri
                cloneStatus.text = uri.lastPathSegment ?: uri.toString()
                confirmCloneConsent(uri)
            }
        }
    }

    private val pickImage = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                imageUri = uri
                imageFileLabel.text = uri.lastPathSegment ?: uri.toString()
                captionImageLabel.text = uri.lastPathSegment ?: uri.toString()
            }
        }
    }


    private val pickInpaint = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                inpaintUri = uri
                inpaintFileLabel.text = uri.lastPathSegment ?: uri.toString()
            }
        }
    }

    private val pickMask = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                maskUri = uri
                maskFileLabel.text = uri.lastPathSegment ?: uri.toString()
            }
        }
    }

    private val pickTaskFolder = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        // Delete-source needs write access, so persist both flags. A provider
        // that only grants read still works for transcription.
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (e: Exception) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (e2: Exception) {
                log("folder permission: ${e2.message}")
            }
        }
        onFolderPicked?.invoke(uri)
    }

    private var toolsOp: String = ""
    private var pendingModelName: String = ""
    private var pendingModelKind: String = "custom"
    private var pendingModelEngine: String = "custom"

    private val pickModelFile = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val fileName = displayName(uri) ?: "model.bin"
        val declared = openableSize(uri)
        val name = pendingModelName.ifBlank { fileName.substringBeforeLast('.') }
        val kind = pendingModelKind
        val engine = if (pendingModelEngine == "auto") {
            LocalImportPlan.engineFor(kind, fileName)
        } else {
            pendingModelEngine
        }
        log("importing $fileName as $kind/$engine...")
        Thread {
            val result = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    downloader.importLocalStream(
                        name = name,
                        kind = kind,
                        engine = engine,
                        fileName = fileName,
                        input = input,
                        declaredBytes = declared,
                    )
                } ?: throw IllegalStateException("cannot open the selected file")
            } catch (e: Exception) {
                null.also { log("import failed: ${e.message}") }
            }
            handler.post {
                if (result != null) {
                    toast("Imported ${result.id}")
                    log("imported ${result.id} (${result.sizeMb} MB)")
                    renderModels()
                    refreshGenerateModels()
                } else {
                    toast("Import failed — see Console")
                }
            }
        }.start()
    }

    private fun openableSize(uri: android.net.Uri): Long = try {
        contentResolver.query(
            uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        } ?: 0L
    } catch (_: Exception) {
        0L
    }

    private val pickToolsMedia = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val op = toolsOp
        val name = displayName(uri) ?: "input.bin"
        val ext = name.substringAfterLast('.', "bin")
        val file = File(cacheDir, "tools-${System.nanoTime()}.$ext")
        val copied = try {
            contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            file.isFile && file.length() > 0
        } catch (e: Exception) {
            log("tools: cannot read $name: ${e.message}")
            false
        }
        if (!copied) {
            toast("Cannot read that file")
            file.delete()
            return@registerForActivityResult
        }
        val status = findViewById<TextView>(R.id.toolsStatus)
        val info = findViewById<TextView>(R.id.toolsInfo)
        status.text = "Working on ${name.take(40)}…"
        Thread {
            val message = try {
                when (op) {
                    "audio" -> saveToolOutput(MediaTools.convertAudio(file, "aac-192"))
                    "image" -> saveToolOutput(MediaTools.convertImage(file, "jpg-95"))
                    "extract" -> saveToolOutput(MediaTools.extractAudio(file))
                    else -> org.json.JSONObject(MediaTools.info(file)).toString(2)
                }
            } catch (e: Exception) {
                "error: ${e.message}"
            } finally {
                file.delete()
            }
            handler.post {
                status.text = if (op == "info") "Media info" else "Last result"
                info.text = message
            }
        }.start()
    }

    private fun displayName(uri: android.net.Uri): String? = try {
        contentResolver.query(
            uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    private fun saveToolOutput(out: MediaTools.Output): String {
        val kind = when {
            out.mime.startsWith("audio/") -> "audio"
            out.mime.startsWith("video/") -> "video"
            out.mime.startsWith("image/") -> "image"
            else -> "text"
        }
        val ext = out.name.substringAfterLast('.', "bin")
        OutputStore.store(
            this, kind, ".$ext", out.bytes, "tools",
            mapOf("engine" to "mediacodec", "file" to out.name),
        )
        return "Saved ${out.name} (${out.bytes.size / 1024} KB) to Outputs and Download/Lenswright."
    }

    private fun openDocument(mime: String, initialPath: String, launcher: androidx.activity.result.ActivityResultLauncher<android.content.Intent>) {
        val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = mime
            putExtra(
                "android.provider.extra.INITIAL_URI",
                android.net.Uri.parse("content://com.android.externalstorage.documents/document/primary%3A" + android.net.Uri.encode(initialPath)),
            )
        }
        launcher.launch(intent)
    }

    private fun initActions() {
        // model spinner: audio models only
        val audio = downloader.allAssets().filter { it.kind == "audio" }
        spinnerModel.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, audio.map { it.id })
        spinnerLang.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("sk", "cs", "en", "de", "fr", "es", "it", "pl", "ru", "uk", "hu", "auto"))
        spinnerVideoLang.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("sk", "cs", "en", "de", "auto"))
        spinnerOutput.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            OutputChoices.labels.map { it.first })
        spinnerQuality.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            RecordingQuality.labels.map { it.first })
        spinnerQuality.setSelection(1)
        spinnerLiveModel.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, audio.map { it.id })
        spinnerLiveLang.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("sk", "cs", "en", "de", "fr", "es", "it", "pl", "ru", "uk", "hu", "auto"))
        spinnerGemmaMode.adapter = android.widget.ArrayAdapter(            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("cleanup", "translate", "summarize", "rewrite"))

        refreshGenerateModels()

        spinnerPaintMode.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("add", "remove", "color", "outpaint (25%)"))

        btnPickInpaint.setOnClickListener { openDocument("image/*", "Pictures", pickInpaint) }
        btnPickMask.setOnClickListener { openDocument("image/*", "Pictures", pickMask) }
        btnInpaint.setOnClickListener { runInpaint() }
        btnSaveInpaint.setOnClickListener {
            val bmp = lastInpaintBitmap
            if (bmp == null) toast("No image") else if (saveBitmapToGallery(bmp)) toast("Saved to Pictures/Lenswright") else toast("Save failed")
        }


        // ---------- settings: theme / language / acceleration ----------
        val prefs = getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
        val theme = prefs.getString("theme", "system") ?: "system"
        val lang = prefs.getString("language", "en") ?: "en"
        val accel = prefs.getString("acceleration", "auto") ?: "auto"
        AppConfig.acceleration = accel

        val themeModes = listOf("system" to "System", "light" to "Light", "dark" to "Dark")
        val langs = listOf(
            "en" to "English", "sk" to "Slovak", "cs" to "Czech", "de" to "German",
            "pl" to "Polish", "hu" to "Hungarian", "uk" to "Ukrainian",
            "es" to "Spanish", "fr" to "French", "it" to "Italian")
        val accels = listOf("auto" to "Auto", "cpu" to "CPU", "gpu" to "GPU (NNAPI, deprecated)")

        spinnerTheme.adapter = android.widget.ArrayAdapter(this,
            android.R.layout.simple_spinner_dropdown_item, themeModes.map { it.second })
        spinnerLanguage.adapter = android.widget.ArrayAdapter(this,
            android.R.layout.simple_spinner_dropdown_item, langs.map { it.second })
        spinnerAcceleration.adapter = android.widget.ArrayAdapter(this,
            android.R.layout.simple_spinner_dropdown_item, accels.map { it.second })

        spinnerTheme.setSelection(themeModes.indexOfFirst { it.first == theme }.coerceAtLeast(0))
        spinnerLanguage.setSelection(langs.indexOfFirst { it.first == lang }.coerceAtLeast(0))
        spinnerAcceleration.setSelection(accels.indexOfFirst { it.first == accel }.coerceAtLeast(0))

        // ---------- connection mode (local / remote / auto) ----------
        val connModes = listOf("local" to "Local (offline)", "remote" to "Remote (PC server)", "auto" to "Auto (try local, then PC)")
        // Also check default SharedPreferences (eu.odysseus.diffusion_preferences.xml)
        // which is used by some flows (e.g., adb shell run-as cp)
        val defaultPrefs = android.preference.PreferenceManager.getDefaultSharedPreferences(this)
        val savedMode = prefs.getString("connection_mode", defaultPrefs.getString("connection_mode", "local")) ?: "local"
        val savedHost = prefs.getString("remote_host", defaultPrefs.getString("remote_host", "")) ?: ""
        AppConfig.connectionMode = savedMode
        AppConfig.remoteHost = savedHost
        spinnerConnectionMode.adapter = android.widget.ArrayAdapter(this,
            android.R.layout.simple_spinner_dropdown_item, connModes.map { it.second })
        spinnerConnectionMode.setSelection(connModes.indexOfFirst { it.first == savedMode }.coerceAtLeast(0))
        editRemoteHost.setText(savedHost)
        updateRemoteStatusText()
        refreshAudioModels()
        if (AppConfig.remoteHost.trim().isNotBlank()) {
            cardPcModels.visibility = View.VISIBLE
            refreshPcModels()
        } else {
            cardPcModels.visibility = View.GONE
        }
        btnRefreshPcModels.setOnClickListener { refreshPcModels() }

        // ---------- device role (server / client / slave / acceptor) ----------
        val roleModes = listOf(
            "server" to "Server (hosts API, others connect)",
            "client" to "Client (connects to remote server)",
            "slave" to "Slave (follows another device)",
            "acceptor" to "Acceptor (accepts incoming connections)",
        )
        val savedRole = prefs.getString("device_role", defaultPrefs.getString("device_role", "server")) ?: "server"
        AppConfig.deviceRole = savedRole
        spinnerDeviceRole.adapter = android.widget.ArrayAdapter(this,
            android.R.layout.simple_spinner_dropdown_item, roleModes.map { it.second })
        spinnerDeviceRole.setSelection(roleModes.indexOfFirst { it.first == savedRole }.coerceAtLeast(0))
        spinnerDeviceRole.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!settingsReady) return
                val role = roleModes[position].first
                prefs.edit().putString("device_role", role).apply()
                AppConfig.deviceRole = role
                ConsoleLogger.log(ConsoleLogger.Level.BTN, "device_role", role)
                log("device role -> $role")
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        // ---------- LLM provider settings ----------
        AppConfig.llmProvider = prefs.getString("llm_provider", "none") ?: "none"
        AppConfig.llmBaseUrl = prefs.getString("llm_base_url", "") ?: ""
        AppConfig.llmApiKey = prefs.getString("llm_api_key", "") ?: ""
        AppConfig.llmModel = prefs.getString("llm_model", "") ?: ""
        AppConfig.llmMaxContextTokens = prefs.getInt("llm_max_context", 4096)
        AppConfig.llmOutputReserve = prefs.getInt("llm_output_reserve", 1024)
        AppConfig.hfToken = prefs.getString("hf_token", defaultPrefs.getString("hf_token", "")) ?: ""
        AppConfig.authToken = prefs.getString("auth_token", defaultPrefs.getString("auth_token", "")) ?: ""
        AppConfig.endpointProfilesJson = prefs.getString("endpoint_profiles", defaultPrefs.getString("endpoint_profiles", "")) ?: ""
        AppConfig.activeEndpointId = prefs.getString("active_endpoint", defaultPrefs.getString("active_endpoint", "")) ?: ""
        // Sync default prefs back to "settings" prefs so UI changes persist correctly
        if (defaultPrefs.getString("connection_mode", "") != prefs.getString("connection_mode", "")) {
            prefs.edit().putString("connection_mode", defaultPrefs.getString("connection_mode", "local")).apply()
        }
        if (defaultPrefs.getString("remote_host", "") != prefs.getString("remote_host", "")) {
            prefs.edit().putString("remote_host", defaultPrefs.getString("remote_host", "")).apply()
        }
        if (defaultPrefs.getString("auth_token", "") != prefs.getString("auth_token", "")) {
            prefs.edit().putString("auth_token", defaultPrefs.getString("auth_token", "")).apply()
        }
        if (defaultPrefs.getString("device_role", "") != prefs.getString("device_role", "")) {
            prefs.edit().putString("device_role", defaultPrefs.getString("device_role", "server")).apply()
        }
        if (defaultPrefs.getString("endpoint_profiles", "") != prefs.getString("endpoint_profiles", "")) {
            prefs.edit().putString("endpoint_profiles", defaultPrefs.getString("endpoint_profiles", "")).apply()
        }
        if (defaultPrefs.getString("active_endpoint", "") != prefs.getString("active_endpoint", "")) {
            prefs.edit().putString("active_endpoint", defaultPrefs.getString("active_endpoint", "")).apply()
        }

        fun applyTheme(mode: String) {
            val m = when (mode) {
                "light" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                "dark" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            if (androidx.appcompat.app.AppCompatDelegate.getDefaultNightMode() != m) {
                androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(m)
            }
        }
        fun applyLanguage(tag: String) {
            val current = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales().toLanguageTags()
            if (current != tag && !current.startsWith(tag + "-")) {
                androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                    androidx.core.os.LocaleListCompat.forLanguageTags(tag))
            }
        }
        // apply on startup (before the user touches the spinners)
        applyTheme(theme)
        applyLanguage(lang)

        spinnerTheme.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!settingsReady) return
                val mode = themeModes[position].first
                prefs.edit().putString("theme", mode).apply()
                applyTheme(mode)
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        spinnerLanguage.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!settingsReady) return
                val tag = langs[position].first
                prefs.edit().putString("language", tag).apply()
                applyLanguage(tag)
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        spinnerAcceleration.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!settingsReady) return
                val mode = accels[position].first
                prefs.edit().putString("acceleration", mode).apply()
                AppConfig.acceleration = mode
                EngineRelease.releaseForKind("image")
                log("acceleration -> $mode (model will reload on next request)")
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        spinnerConnectionMode.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!settingsReady) return
                val mode = connModes[position].first
                prefs.edit().putString("connection_mode", mode).apply()
                AppConfig.connectionMode = mode
                updateRemoteStatusText()
                refreshGenerateModels()
                refreshAudioModels()
                ConsoleLogger.log(ConsoleLogger.Level.BTN, "connection_mode", mode)
                log("connection mode -> $mode")
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        val modes = ServerMode.entries
        spinnerServerMode.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, modes.map { it.label })
        spinnerServerMode.setSelection(modes.indexOf(ServerMode.fromKey(
            prefs.getString(ServerMode.KEY, ServerMode.MANUAL.key))).coerceAtLeast(0))
        spinnerServerMode.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                val mode = modes[position]
                prefs.edit().putString(ServerMode.KEY, mode.key).apply()
                ConsoleLogger.log(ConsoleLogger.Level.BTN, "server_mode", mode.key)
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        switchWifiLock.isChecked = prefs.getBoolean("wifi_lock", false)
        switchWifiLock.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("wifi_lock", checked).apply()
            ConsoleLogger.log(
                ConsoleLogger.Level.BTN, "wifi_lock", if (checked) "enabled" else "disabled")
            toast(if (checked) "Wi-Fi lock applies on the next server start"
            else "Wi-Fi lock disabled on the next server start")
        }
        btnBattery.setOnClickListener { requestBatteryExemption() }
        updateBatteryStatus()

        editRemoteHost.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                val host = editRemoteHost.text.toString().trim()
                prefs.edit().putString("remote_host", host).apply()
                AppConfig.remoteHost = host
                updateRemoteStatusText()
                refreshGenerateModels()
            }

        endpointProfiles = EndpointProfiles.decode(prefs.getString("endpoint_profiles", ""))
        AppConfig.endpointProfilesJson = EndpointProfiles.encode(endpointProfiles)
        AppConfig.activeEndpointId = prefs.getString("active_endpoint", "") ?: ""
        fun persistEndpoints() {
            AppConfig.endpointProfilesJson = EndpointProfiles.encode(endpointProfiles)
            prefs.edit()
                .putString("endpoint_profiles", AppConfig.endpointProfilesJson)
                .putString("active_endpoint", AppConfig.activeEndpointId).apply()
        }
        fun renderEndpoints() {
            val names = if (endpointProfiles.isEmpty()) listOf("No profiles (use URL above)")
                else endpointProfiles.map { it.name + if (it.isDefault) " (default)" else "" }
            spinnerEndpoint.adapter = android.widget.ArrayAdapter(
                this, android.R.layout.simple_spinner_dropdown_item, names)
            val index = endpointProfiles.indexOfFirst { it.id == AppConfig.activeEndpointId }
                .let { if (it >= 0) it else endpointProfiles.indexOfFirst { p -> p.isDefault } }
            if (index >= 0) spinnerEndpoint.setSelection(index)
            val active = EndpointProfiles.active(endpointProfiles, AppConfig.activeEndpointId)
            textEndpointHint.text = if (active == null) "Remote/Auto uses the URL above."
                else "Remote/Auto uses ${active.normalizedUrl()} · auth=${active.authMode}"
        }
        spinnerEndpoint.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                val profile = endpointProfiles.getOrNull(position) ?: return
                if (AppConfig.activeEndpointId == profile.id) return
                AppConfig.activeEndpointId = profile.id
                AppConfig.remoteHost = profile.normalizedUrl()
                editRemoteHost.setText(profile.normalizedUrl())
                persistEndpoints()
                updateRemoteStatusText()
                refreshAudioModels()
                ConsoleLogger.log(ConsoleLogger.Level.BTN, "endpoint", "selected ${profile.name}")
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        btnAddEndpoint.setOnClickListener {
            showEndpointDialog(
                onSaved = {
                    persistEndpoints()
                    editRemoteHost.setText(AppConfig.activeBaseUrl())
                    AppConfig.remoteHost = AppConfig.activeBaseUrl()
                    updateRemoteStatusText()
                    refreshAudioModels()
                },
                onRendered = { renderEndpoints() },
            )
        }
        btnDeleteEndpoint.setOnClickListener {
            val active = EndpointProfiles.active(endpointProfiles, AppConfig.activeEndpointId)
                ?: return@setOnClickListener
            endpointProfiles = EndpointProfiles.remove(endpointProfiles, active.id)
            AppConfig.activeEndpointId = EndpointProfiles.active(endpointProfiles, "")?.id ?: ""
            persistEndpoints()
            renderEndpoints()
            toast("Removed ${active.name}")
        }
        renderEndpoints()

        editCorsOrigins.setText(prefs.getString("cors_origins", ""))
        AppConfig.corsOrigins = prefs.getString("cors_origins", "") ?: ""
        editCorsOrigins.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                val value = editCorsOrigins.text.toString().trim()
                prefs.edit().putString("cors_origins", value).apply()
                AppConfig.corsOrigins = value
                ConsoleLogger.log(
                    ConsoleLogger.Level.BTN, "cors",
                    if (value.isBlank()) "deny all cross-origin requests" else value)
            }
        }

        btnLlmSettings.setOnClickListener {
            val prefs = getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
            val layout = android.widget.LinearLayout(this)
            layout.orientation = android.widget.LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            layout.setPadding(pad, pad, pad, pad)
            fun labeledEdit(label: String, value: String, hint: String = ""): android.widget.EditText {
                val tv = android.widget.TextView(this).apply { text = label; textSize = 12f }
                val et = android.widget.EditText(this).apply { setText(value); setHint(hint); textSize = 12f }
                layout.addView(tv)
                layout.addView(et)
                return et
            }
            val tvHf = android.widget.TextView(this).apply {
                text = "HuggingFace token (gated model downloads)"; textSize = 12f
                setPadding(0, pad, 0, 0)
            }
            val etHf = android.widget.EditText(this).apply {
                setText(AppConfig.hfToken); setHint("hf_..."); textSize = 12f
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            layout.addView(tvHf)
            layout.addView(etHf)
            val tvAuth = android.widget.TextView(this).apply {
                text = "API auth token (optional, protects /v1 routes)"; textSize = 12f
                setPadding(0, pad, 0, 0)
            }
            val etAuth = android.widget.EditText(this).apply {
                setText(AppConfig.authToken); setHint("leave empty to disable"); textSize = 12f
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            layout.addView(tvAuth)
            layout.addView(etAuth)
            val etProvider = labeledEdit("Provider (none/gemini/openai/mistral/custom/pc)", AppConfig.llmProvider)
            val etBase = labeledEdit("Base URL (OpenAI-compatible)", AppConfig.llmBaseUrl, "https://api.openai.com/v1")
            val etKey = labeledEdit("API key", AppConfig.llmApiKey, "sk-...")
            val etModel = labeledEdit("Model name", AppConfig.llmModel, "gpt-4o-mini")
            val etCtx = labeledEdit("Max context tokens", AppConfig.llmMaxContextTokens.toString(), "4096")
            val etReserve = labeledEdit("Output reserve tokens", AppConfig.llmOutputReserve.toString(), "1024")
            android.app.AlertDialog.Builder(this)
                .setTitle("API & model settings")
                .setView(android.widget.ScrollView(this).apply { addView(layout) })
                .setPositiveButton("Save") { _, _ ->
                    val hf = etHf.text.toString().trim()
                    val authToken = etAuth.text.toString().trim()
                    val provider = etProvider.text.toString().trim().ifEmpty { "none" }
                    val base = etBase.text.toString().trim()
                    val key = etKey.text.toString().trim()
                    val model = etModel.text.toString().trim()
                    val ctx = etCtx.text.toString().toIntOrNull() ?: 4096
                    val reserve = etReserve.text.toString().toIntOrNull() ?: 1024
                    AppConfig.hfToken = hf
                    AppConfig.authToken = authToken
                    AppConfig.llmProvider = provider
                    AppConfig.llmBaseUrl = base
                    AppConfig.llmApiKey = key
                    AppConfig.llmModel = model
                    AppConfig.llmMaxContextTokens = ctx
                    AppConfig.llmOutputReserve = reserve
                    prefs.edit()
                        .putString("hf_token", hf)
                        .putString("auth_token", authToken)
                        .putString("llm_provider", provider)
                        .putString("llm_base_url", base)
                        .putString("llm_api_key", key)
                        .putString("llm_model", model)
                        .putInt("llm_max_context", ctx)
                        .putInt("llm_output_reserve", reserve)
                        .apply()
                    toast("Settings saved")
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        }

        settingsReady = true

        btnPickAudio.setOnClickListener {
            ConsoleLogger.log(ConsoleLogger.Level.BTN, "btn_pick_audio", "clicked")
            openDocument("*/*", "Recordings", pickAudio)
        }
        btnPickVideo.setOnClickListener {
            ConsoleLogger.log(ConsoleLogger.Level.BTN, "btn_pick_video", "clicked")
            openDocument("video/*", "Movies", pickVideo)
        }
        btnAnalyzeVideo.setOnClickListener { runVideoAnalyze() }
        btnCancelVideo.setOnClickListener { cancelVideoAnalyze() }
        btnRecordAudio.setOnClickListener { toggleRecording() }
        btnPickImageCaption.setOnClickListener {
            ConsoleLogger.log(ConsoleLogger.Level.BTN, "btn_pick_caption", "clicked")
            openDocument("image/*", "Pictures", pickImage)
        }
        btnPickImage.setOnClickListener {
            ConsoleLogger.log(ConsoleLogger.Level.BTN, "btn_pick_image", "clicked")
            openDocument("image/*", "Pictures", pickImage)
        }

        findViewById<View>(R.id.btnSamplePrompts).setOnClickListener { showSamplePrompts() }
        findViewById<View>(R.id.btnAddStyles).setOnClickListener { showStyles() }
        btnGenerate.setOnClickListener {
            ConsoleLogger.log(ConsoleLogger.Level.BTN, "btn_generate", "clicked")
            runGenerate()
        }
        btnParameters.setOnClickListener { showGenerateParams() }
        genParamsSummary.setOnClickListener { showGenerateParams() }
        btnOpenLibrary.setOnClickListener { openOutputsTab() }
        loadGenerateParams()
        updateParamsSummary()
        btnTranscribe.setOnClickListener {
            ConsoleLogger.log(ConsoleLogger.Level.BTN, "btn_transcribe", "clicked")
            runTranscribe()
        }
        spinnerEmotion.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            VoiceProfiles.emotions.map { it.label })
        spinnerVoiceLang.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, voiceLangList)
        spinnerVoiceLang.setSelection(voiceLangList.indexOf("sk").coerceAtLeast(0))
        spinnerVoice.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("System voice (device)"))
        refreshVoices()
        btnVoiceGenerate.setOnClickListener {
            ConsoleLogger.log(ConsoleLogger.Level.BTN, "btn_voice_generate", "clicked")
            runVoiceGenerate()
        }
        btnCloneVoice.setOnClickListener {
            ConsoleLogger.log(ConsoleLogger.Level.BTN, "btn_clone_voice", "clicked")
            openDocument("audio/*", "Recordings", pickVoiceRef)
        }
        btnLiveStart.setOnClickListener { beginLiveStart() }
        btnLiveStop.setOnClickListener {
            Thread {
                LiveCapture.stop()
                handler.post { liveTailGeneration++; liveSessionId = ""; updateLiveUi(); livePoller.removeCallbacks(livePollRunnable) }
            }.start()
        }
        btnLiveOutputs.setOnClickListener { openOutputsTab() }
        btnClearTranscript.setOnClickListener {            transcribeOut.setText("")
            transcribeStatus.text = ""
            btnSaveTranscript.visibility = android.view.View.GONE
        }
        btnUpscale.setOnClickListener { runUpscale() }
        btnColorize.setOnClickListener { runColorize() }
        btnCaption.setOnClickListener { runCaption() }
        btnOcr.setOnClickListener { runOcr() }

        val ffmpeg = FfmpegEngine.status(this)
        findViewById<TextView>(R.id.toolsStatus).text = if (ffmpeg["available"] == true) {
            "FFmpeg 8.1.1 is bundled. MediaCodec powers the buttons below; FFmpeg handles the rest."
        } else {
            "FFmpeg binary not found; the built-in MediaCodec tools below still work."
        }
        val les = MiniCpmEngine.status(this)
        val lesModels = (les["models"] as? List<*>)?.size ?: 0
        findViewById<TextView>(R.id.lesStatus).text = if (les["available"] == true) {
            "LES engine ready (llama.cpp-omni). Installed MiniCPM models: $lesModels."
        } else {
            "LES engine not bundled. Build it with tools/build_llama_omni.ps1."
        }
        val lesPrompt = findViewById<EditText>(R.id.lesPrompt)
        val lesSlots = findViewById<EditText>(R.id.lesSlots)
        val lesOutput = findViewById<TextView>(R.id.lesOutput)
        val btnLesRun = findViewById<MaterialButton>(R.id.btnLesRun)
        btnLesRun.setOnClickListener {
            val prompt = lesPrompt.text.toString().trim()
            if (prompt.isEmpty()) {
                toast("Enter a prompt for MiniCPM")
                return@setOnClickListener
            }
            val modelId = (MiniCpmEngine.installedModels(this).firstOrNull()
                ?.get("id") as? String)
            if (modelId == null) {
                lesOutput.text = "No MiniCPM model installed. Models → MiniCPM 35B (LES) " +
                    "or MiniCPM 1B, or import the LCO GGUF + mmproj."
                return@setOnClickListener
            }
            val slots = lesSlots.text.toString().toIntOrNull() ?: MiniCpmArgs.DEFAULT_SLOTS
            // This is an experiment with a 16.6 GB model behind it; on the
            // test phone it has already caused a device restart.
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Run the LES experiment?")
                .setMessage(
                    "Loads $modelId (slots=$slots). First load can take minutes and " +
                        "the engine has restarted a test phone before. Keep the phone " +
                        "plugged in and don't run it unattended.")
                .setPositiveButton("Run") { _, _ ->
                    btnLesRun.isEnabled = false
                    lesOutput.text = "Running $modelId (slots=$slots, first load can take minutes)…"
                    Thread {
                val result = MiniCpmEngine.generate(
                    ctx = this,
                    modelDir = downloader.modelDir(modelId),
                    prompt = prompt,
                    maxTokens = 256,
                    slots = slots,
                )
                handler.post {
                    btnLesRun.isEnabled = true
                    lesOutput.text = if (result.ok) {
                        buildString {
                            append(result.text)
                            append("\n\n")
                            append("%.1f s".format(Locale.US, result.elapsedMs / 1000.0))
                            result.decodeTps?.let { append(" · %.2f tok/s".format(Locale.US, it)) }
                        }
                    } else {
                        "error: ${result.error}\n${result.text}"
                    }
                }
                    }.start()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        findViewById<MaterialButton>(R.id.btnToolsAudio).setOnClickListener {
            toolsOp = "audio"
            pickToolsMedia.launch(arrayOf("audio/*"))
        }
        findViewById<MaterialButton>(R.id.btnToolsImage).setOnClickListener {
            toolsOp = "image"
            pickToolsMedia.launch(arrayOf("image/*"))
        }
        findViewById<MaterialButton>(R.id.btnToolsExtract).setOnClickListener {
            toolsOp = "extract"
            pickToolsMedia.launch(arrayOf("video/*"))
        }
        findViewById<MaterialButton>(R.id.btnToolsInfo).setOnClickListener {
            toolsOp = "info"
            pickToolsMedia.launch(arrayOf("*/*"))
        }
    }

    /**
     * Colorize the picked photo with DeOldify (the default, same as the PC).
     * The endpoint returns a PNG; the result is shown in the preview and can be
     * saved with the existing Save button.
     */
    private fun runColorize() {
        val uri = imageUri ?: run { toast("Pick an image first"); return }
        visionOut.text = "colorizing…"
        btnColorize.isEnabled = false
        Thread {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes == null) {
                handler.post { btnColorize.isEnabled = true; visionOut.text = "error: cannot read file" }
                return@Thread
            }
            val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            val body = org.json.JSONObject()
                .put("image", b64)
                .put("model", "deoldify-artistic")
                .toString()
            val resp = httpPostJson("http://127.0.0.1:8101/v1/images/colorize", body)
            handler.post {
                btnColorize.isEnabled = true
                if (resp == null) {
                    visionOut.text = "error: no response"
                    return@post
                }
                try {
                    val j = org.json.JSONObject(resp)
                    val out = j.optString("image", "")
                    if (out.isEmpty()) {
                        visionOut.text = "error: " + j.optString("error", resp)
                        return@post
                    }
                    val outBytes = android.util.Base64.decode(out, android.util.Base64.DEFAULT)
                    val bmp = android.graphics.BitmapFactory.decodeByteArray(outBytes, 0, outBytes.size)
                    lastBitmap = bmp
                    genImage.setImageBitmap(bmp)
                    genImage.visibility = View.VISIBLE
                    btnSaveImage.visibility = View.VISIBLE
                    visionOut.text = "colorized (" + j.optString("engine", "?") + ", " +
                        j.optDouble("elapsed", 0.0) + " s)"
                } catch (e: Exception) {
                    visionOut.text = "error: ${e.message}"
                }
            }
        }.start()
    }

    private fun activeBaseUrl(): String {
        val mode = AppConfig.connectionMode
        val host = AppConfig.activeBaseUrl()
        return if ((mode == "remote" || mode == "auto") && host.isNotBlank()) host else "http://127.0.0.1:8101"
    }

    private fun refreshGenerateModels() {
        Thread {
            val base = activeBaseUrl()
            val ids = mutableListOf<String>()
            val json = httpGet("$base/v1/models")
            if (json != null) {
                try {
                    val arr = org.json.JSONObject(json).optJSONArray("data")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            if (o.optString("kind") == "image" && o.optBoolean("installed")) {
                                ids.add(o.optString("id"))
                            }
                        }
                    }
                } catch (_: Exception) {}
            }
            // The phone's own models are always considered when the local
            // server is the active one. Custom/orphan GGUF checkpoints are
            // image-capable too; filtering on kind == "image" alone hid them
            // from the Generate screen even after a successful download.
            val local = base == "http://127.0.0.1:8101"
            if (local) {
                val capable = downloader.allAssets().filter {
                    downloader.isReady(it.id) && ImageModels.isImageCapable(it)
                }.map { it.id }
                ids.addAll(capable)
                ids.addAll(downloader.orphanAssets()
                    .filter { ImageModels.isImageCapable(it) }
                    .map { it.id })
            }
            val distinct = ids.distinct()
            val previous = genModel.selectedItem?.toString()
            val finalIds = if (distinct.isEmpty()) listOf(NO_IMAGE_MODEL) else distinct
            handler.post {
                genModel.adapter = android.widget.ArrayAdapter(
                    this, android.R.layout.simple_spinner_dropdown_item, finalIds)
                if (previous != null && previous in finalIds) {
                    genModel.setSelection(finalIds.indexOf(previous))
                }
            }
        }.start()
    }

    private fun runGenerate() {
        val prompt = genPrompt.text.toString().trim()
        if (prompt.isEmpty()) { toast("Enter a prompt"); return }
        val p = genParams
        val size = p.sizeString()
        val model = genModel.selectedItem?.toString() ?: ""
        if (model == NO_IMAGE_MODEL) {
            toast("Download an image model first")
            return
        }
        genStatus.text = "generating…"
        btnGenerate.isEnabled = false
        // Adding the result image grows the scroll content; on several phones
        // that steals focus from the prompt and closes the keyboard. Remember
        // whether the user was typing and restore it when the render ends.
        val promptHadFocus = genPrompt.hasFocus()
        Thread {
            val body = org.json.JSONObject()
                .put("prompt", prompt).put("negative_prompt", p.negative)
                .put("guidance", p.guidance).put("quality", "medium")
                .put("size", size).put("n", p.repeats)
                .put("model", model).put("steps", p.steps)
            if (p.lockSeed) body.put("seed", p.seed)
            val resp = httpPostJson("${activeBaseUrl()}/v1/images/generations", body.toString())
            handler.post {
                btnGenerate.isEnabled = true
                if (resp == null) { genStatus.text = "error: no response"; return@post }
                try {
                    val j = org.json.JSONObject(resp)
                    val data = j.optJSONArray("data")
                    val bitmaps = ArrayList<android.graphics.Bitmap>()
                    if (data != null) {
                        for (i in 0 until data.length()) {
                            val b64 = data.optJSONObject(i)?.optString("b64_json") ?: continue
                            if (b64.isEmpty()) continue
                            val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                            val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                            bitmaps.add(bmp)
                        }
                    }
                    if (bitmaps.isEmpty()) {
                        genStatus.text = "error: " + j.optString("error", "no image")
                        return@post
                    }
                    val first = bitmaps.first()
                    lastBitmap = first
                    genImage.setImageBitmap(first)
                    genImage.visibility = View.VISIBLE
                    btnSaveImage.visibility = View.VISIBLE
                    val actualSize = j.optString("size", size)
                    val actualSteps = j.optInt("steps", p.steps)
                    val actualSeed = if (j.has("seed")) j.optLong("seed") else p.seed
                    val seeds = j.optJSONArray("seeds")
                    val elapsed = j.optDouble("elapsed", 0.0)
                    genMetaSize.text = actualSize.replace("x", "×")
                    genMetaSeed.text = "# SEED $actualSeed"
                    genMetaTime.text = if (elapsed > 0.0)
                        "⏱ ${"%.1f".format(Locale.US, elapsed)}s" else "⏱ —"
                    genMetaRow.visibility = View.VISIBLE
                    genPromptCaption.text = prompt
                    genPromptCaption.visibility = View.VISIBLE
                    genThumbs.removeAllViews()
                    if (bitmaps.size > 1) {
                        genThumbsScroll.visibility = View.VISIBLE
                        bitmaps.forEachIndexed { index, bitmap ->
                            val thumb = ImageView(this).apply {
                                setImageBitmap(bitmap)
                                scaleType = ImageView.ScaleType.CENTER_CROP
                                layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply {
                                    marginEnd = dp(6)
                                }
                                setOnClickListener {
                                    lastBitmap = bitmap
                                    genImage.setImageBitmap(bitmap)
                                    val seed = seeds?.optLong(index, actualSeed) ?: actualSeed
                                    genMetaSeed.text = "# SEED $seed"
                                }
                            }
                            genThumbs.addView(thumb)
                        }
                    } else {
                        genThumbsScroll.visibility = View.GONE
                    }
                    if (!p.lockSeed && j.has("seed")) {
                        genParams = p.copy(seed = actualSeed)
                        saveGenerateParams()
                        updateParamsSummary()
                    }
                    rememberPrompt(prompt)
                    genStatus.text = "done ($actualSize, $actualSteps steps, ${bitmaps.size} image(s))"
                } catch (e: Exception) {
                    genStatus.text = "error: ${e.message}"
                }
            }
            handler.post {
                if (promptHadFocus && genPrompt.visibility == View.VISIBLE &&
                    screenGenerate.visibility == View.VISIBLE
                ) {
                    genPrompt.requestFocus()
                    genPrompt.post {
                        (getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                            as? android.view.inputmethod.InputMethodManager)
                            ?.showSoftInput(genPrompt, 0)
                    }
                }
            }
        }.start()
    }

    private fun generatePrefs() = getSharedPreferences("generate", MODE_PRIVATE)

    private fun loadGenerateParams() {
        val p = generatePrefs()
        genParams = GenerateParams(
            aspect = p.getString("aspect", "1:1") ?: "1:1",
            width = p.getInt("width", 512),
            height = p.getInt("height", 512),
            seed = p.getLong("seed", 42L),
            lockSeed = p.getBoolean("lock_seed", false),
            steps = p.getInt("steps", 6),
            negative = p.getString("negative", "blurry, low quality, distorted, watermark") ?: "",
            guidance = p.getFloat("guidance", 1.0f),
            repeats = p.getInt("repeats", 1),
        )
    }

    private fun saveGenerateParams() {
        generatePrefs().edit()
            .putString("aspect", genParams.aspect)
            .putInt("width", genParams.width)
            .putInt("height", genParams.height)
            .putLong("seed", genParams.seed)
            .putBoolean("lock_seed", genParams.lockSeed)
            .putInt("steps", genParams.steps)
            .putString("negative", genParams.negative)
            .putFloat("guidance", genParams.guidance)
            .putInt("repeats", genParams.repeats)
            .apply()
    }

    private fun updateParamsSummary() {
        genParamsSummary.text = genParams.summary()
    }

    private fun rememberPrompt(prompt: String) {
        if (prompt.isBlank()) return
        val history = loadPromptHistory().toMutableList()
        history.remove(prompt)
        history.add(0, prompt)
        val arr = org.json.JSONArray()
        history.take(10).forEach { arr.put(it) }
        generatePrefs().edit().putString("prompt_history", arr.toString()).apply()
    }

    private fun loadPromptHistory(): List<String> {
        val raw = generatePrefs().getString("prompt_history", "") ?: ""
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optString(i, "").takeIf { it.isNotBlank() }
            }
        }.getOrDefault(emptyList())
    }

    private fun showGenerateParams() {
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.dialog_generate_params, null)
        dialog.setContentView(view)

        val aspects = listOf("1:1", "4:3", "3:4", "16:9", "9:16", "custom")
        val sizes = listOf(256, 512, 768, 1024)
        val aspectSpinner = view.findViewById<android.widget.Spinner>(R.id.paramAspect)
        val sizeSpinner = view.findViewById<android.widget.Spinner>(R.id.paramSize)
        val widthField = view.findViewById<EditText>(R.id.paramWidth)
        val heightField = view.findViewById<EditText>(R.id.paramHeight)
        val sizeHint = view.findViewById<TextView>(R.id.paramSizeHint)
        val seedField = view.findViewById<EditText>(R.id.paramSeed)
        val lockSeed = view.findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.paramLockSeed)
        val stepsField = view.findViewById<EditText>(R.id.paramSteps)
        val negativeField = view.findViewById<EditText>(R.id.paramNegative)
        val guidanceField = view.findViewById<EditText>(R.id.paramGuidance)
        val repeatsField = view.findViewById<EditText>(R.id.paramRepeats)

        aspectSpinner.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            aspects.map { GenerateMath.aspectLabel(it) })
        sizeSpinner.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            sizes.map { "${it}×${it}" } + "Custom")

        var syncing = true
        fun sizeIndex(w: Int, h: Int): Int {
            val i = sizes.indexOf(w)
            return if (w == h && i >= 0) i else sizes.size
        }
        fun updateHint() {
            val (w, h) = GenerateMath.normalizeCustomSize(
                widthField.text.toString().toIntOrNull(),
                heightField.text.toString().toIntOrNull())
            sizeHint.text = "Using ${w}×${h}; rounded to 32 px."
        }

        widthField.setText(genParams.width.toString())
        heightField.setText(genParams.height.toString())
        aspectSpinner.setSelection(aspects.indexOf(genParams.aspect).coerceAtLeast(0))
        sizeSpinner.setSelection(sizeIndex(genParams.width, genParams.height))
        seedField.setText(genParams.seed.toString())
        lockSeed.isChecked = genParams.lockSeed
        seedField.isEnabled = genParams.lockSeed
        stepsField.setText(genParams.steps.toString())
        negativeField.setText(genParams.negative)
        guidanceField.setText(genParams.guidance.toString())
        repeatsField.setText(genParams.repeats.toString())
        updateHint()

        var lastAspect = aspects.getOrElse(aspectSpinner.selectedItemPosition) { "custom" }
        var lastSize = sizeSpinner.selectedItemPosition
        aspectSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, v: View?, position: Int, id: Long) {
                if (syncing) return
                val aspect = aspects.getOrNull(position) ?: return
                if (aspect == lastAspect) return
                lastAspect = aspect
                if (aspect == "custom") return
                val (w, h) = GenerateMath.aspectSize(aspect)
                syncing = true
                widthField.setText(w.toString())
                heightField.setText(h.toString())
                val idx = sizeIndex(w, h)
                sizeSpinner.setSelection(idx)
                lastSize = idx
                syncing = false
                updateHint()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        sizeSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, v: View?, position: Int, id: Long) {
                if (syncing || position == lastSize) return
                lastSize = position
                val side = sizes.getOrNull(position) ?: return
                syncing = true
                widthField.setText(side.toString())
                heightField.setText(side.toString())
                val ai = aspects.indexOf("1:1")
                aspectSpinner.setSelection(ai)
                lastAspect = "1:1"
                syncing = false
                updateHint()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        val watcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (syncing) return
                lastAspect = "custom"
                lastSize = sizes.size
                aspectSpinner.setSelection(aspects.indexOf("custom"))
                sizeSpinner.setSelection(sizes.size)
                updateHint()
            }
        }
        widthField.addTextChangedListener(watcher)
        heightField.addTextChangedListener(watcher)

        view.findViewById<MaterialButton>(R.id.paramSeedRandom).setOnClickListener {
            seedField.setText(GenerateMath.randomSeed().toString())
            lockSeed.isChecked = true
            seedField.isEnabled = true
        }
        lockSeed.setOnCheckedChangeListener { _, checked -> seedField.isEnabled = checked }
        view.findViewById<MaterialButton>(R.id.paramStepsMinus).setOnClickListener {
            val next = (stepsField.text.toString().toIntOrNull() ?: 6) - 1
            stepsField.setText(GenerateMath.clampSteps(next).toString())
        }
        view.findViewById<MaterialButton>(R.id.paramStepsPlus).setOnClickListener {
            val next = (stepsField.text.toString().toIntOrNull() ?: 6) + 1
            stepsField.setText(GenerateMath.clampSteps(next).toString())
        }
        view.findViewById<MaterialButton>(R.id.paramCancel).setOnClickListener { dialog.dismiss() }
        view.findViewById<MaterialButton>(R.id.paramApply).setOnClickListener {
            val (w, h) = GenerateMath.normalizeCustomSize(
                widthField.text.toString().toIntOrNull(),
                heightField.text.toString().toIntOrNull())
            val seed = GenerateMath.clampSeed(
                seedField.text.toString().toLongOrNull() ?: GenerateMath.randomSeed())
            genParams = GenerateParams(
                aspect = aspects.getOrElse(aspectSpinner.selectedItemPosition) { "custom" },
                width = w,
                height = h,
                seed = seed,
                lockSeed = lockSeed.isChecked,
                steps = GenerateMath.clampSteps(stepsField.text.toString().toIntOrNull() ?: 6),
                negative = negativeField.text.toString().trim(),
                guidance = guidanceField.text.toString().toFloatOrNull()?.coerceIn(0f, 10f) ?: 1.0f,
                repeats = repeatsField.text.toString().toIntOrNull()?.coerceIn(1, 4) ?: 1,
            )
            saveGenerateParams()
            updateParamsSummary()
            dialog.dismiss()
        }

        syncing = false
        dialog.show()
    }

    private fun showSamplePrompts() {
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.dialog_sample_prompts, null)
        dialog.setContentView(view)
        val list = view.findViewById<LinearLayout>(R.id.sampleList)

        fun addLabel(text: String) {
            list.addView(TextView(this).apply {
                this.text = text.uppercase()
                setTextColor(getColor(R.color.lenswright_muted))
                textSize = 10f
                setPadding(0, dp(8), 0, dp(4))
            })
        }
        fun addPrompt(prompt: String) {
            list.addView(MaterialButton(this).apply {
                text = prompt
                isAllCaps = false
                textSize = 12f
                isSingleLine = false
                maxLines = 3
                gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                setTextColor(getColor(R.color.lenswright_text))
                backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
                strokeColor = android.content.res.ColorStateList.valueOf(getColor(R.color.lenswright_border))
                strokeWidth = dp(1)
                cornerRadius = dp(12)
                minHeight = dp(40)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) }
                setOnClickListener {
                    genPrompt.setText(prompt)
                    dialog.dismiss()
                }
            })
        }

        addLabel("Curated")
        resources.getStringArray(R.array.sample_prompts).forEach { addPrompt(it) }
        val recent = loadPromptHistory()
        if (recent.isNotEmpty()) {
            addLabel("Recent")
            recent.forEach { addPrompt(it) }
        }
        view.findViewById<MaterialButton>(R.id.btnCloseSamples).setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private fun showStyles() {
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.dialog_styles, null)
        dialog.setContentView(view)
        val container = view.findViewById<LinearLayout>(R.id.stylesContainer)
        val selectedView = view.findViewById<TextView>(R.id.stylesSelected)
        val selected = linkedSetOf<String>()

        fun updateSelected() {
            selectedView.text = if (selected.isEmpty()) "No style tags selected."
            else selected.joinToString(", ")
        }
        fun addGroup(title: String, items: Array<String>) {
            container.addView(TextView(this).apply {
                text = title.uppercase()
                setTextColor(getColor(R.color.lenswright_muted))
                textSize = 10f
                setPadding(0, dp(10), 0, dp(4))
            })
            val group = com.google.android.material.chip.ChipGroup(this).apply {
                isSingleLine = false
                chipSpacingHorizontal = dp(4)
                chipSpacingVertical = dp(4)
            }
            items.forEach { label ->
                val chip = com.google.android.material.chip.Chip(this).apply {
                    text = label
                    isCheckable = true
                    isClickable = true
                    textSize = 11f
                    chipMinHeight = dp(30).toFloat()
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) selected.add(label) else selected.remove(label)
                        updateSelected()
                    }
                }
                group.addView(chip)
            }
            container.addView(group)
        }

        addGroup("Colors", resources.getStringArray(R.array.style_colors))
        addGroup("Styles", resources.getStringArray(R.array.style_styles))
        addGroup("Adjectives", resources.getStringArray(R.array.style_adjectives))

        view.findViewById<MaterialButton>(R.id.btnStylesClear).setOnClickListener {
            selected.clear()
            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i)
                if (child is com.google.android.material.chip.ChipGroup) {
                    for (j in 0 until child.childCount) {
                        (child.getChildAt(j) as? com.google.android.material.chip.Chip)?.isChecked = false
                    }
                }
            }
            updateSelected()
        }
        view.findViewById<MaterialButton>(R.id.btnStylesApply).setOnClickListener {
            val current = genPrompt.text.toString().trim()
            val missing = selected.filter { !current.lowercase().contains(it.lowercase()) }
            if (missing.isNotEmpty()) {
                genPrompt.setText(
                    if (current.isEmpty()) missing.joinToString(", ")
                    else "$current, ${missing.joinToString(", ")}")
            }
            dialog.dismiss()
        }

        updateSelected()
        dialog.show()
    }

    private fun runTranscribe() {
        val uri = audioUri ?: run { toast("Pick or record an audio file first"); return }
        val model = (spinnerModel.selectedItem as? SpinnerItem)?.id ?: ""
        val lang = spinnerLang.selectedItem?.toString() ?: "sk"
        val output = OutputChoices.value(spinnerOutput.selectedItem?.toString() ?: "both")
        val responseFormat = if (output == "both") "json" else output
        val deleteRequested = switchDeleteSource.isChecked
        ConsoleLogger.log(
            ConsoleLogger.Level.INFO,
            "transcribe",
            "start model=$model lang=$lang output=$output deleteSource=$deleteRequested source=$uri",
        )
        transcribeOut.setText("")
        transcribeStatus.text = "transcribing…"
        transcribeProgress.visibility = android.view.View.VISIBLE
        transcribeProgress.isIndeterminate = false
        transcribeProgress.progress = 10
        btnTranscribe.isEnabled = false
        btnSaveTranscript.visibility = android.view.View.GONE
        Thread {
            val bytes = if (uri.scheme == "file") {
                java.io.File(uri.path!!).readBytes()
            } else {
                contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }
            if (bytes == null) {
                handler.post {
                    btnTranscribe.isEnabled = true
                    transcribeProgress.visibility = android.view.View.GONE
                    transcribeStatus.text = "error: cannot read file"
                }
                return@Thread
            }
            val name = uri.lastPathSegment ?: "audio.wav"
            handler.post {
                transcribeStatus.text = "uploading ${bytes.size / 1024} KB…"
                transcribeProgress.progress = 20
            }
            val resp = httpMultipart(
                "${activeBaseUrl()}/v1/audio/transcriptions",
                mapOf(
                    "model" to model,
                    "language" to lang,
                    "output_format" to output,
                    "response_format" to responseFormat,
                    "delete_source" to deleteRequested.toString(),
                ),
                "file", name, "application/octet-stream", bytes,
            )
            handler.post {
                btnTranscribe.isEnabled = true
                transcribeProgress.progress = 90
                if (resp == null) {
                    transcribeProgress.visibility = android.view.View.GONE
                    transcribeStatus.text = "error: no response"
                    ConsoleLogger.log(ConsoleLogger.Level.ERROR, "transcribe", "no response")
                    return@post
                }
                if (output in setOf("txt", "md", "srt", "vtt")) {
                    lastTranscript = resp
                    transcribeOut.setText(resp)
                    transcribeStatus.text = "done: ${resp.length} chars ($output)"
                    transcribeProgress.progress = 100
                    transcribeProgress.postDelayed({ transcribeProgress.visibility = android.view.View.GONE }, 600)
                    btnSaveTranscript.visibility = android.view.View.VISIBLE
                    ConsoleLogger.log(
                        ConsoleLogger.Level.SUCCESS,
                        "transcribe",
                        "done ${resp.length} chars ($output); source kept because delete needs confirmed JSON outputs",
                    )
                    return@post
                }
                try {
                    val j = org.json.JSONObject(resp)
                    val text = j.optString("text", "")
                    if (text.isNotEmpty()) {
                        var finalText = text
                        lastTranscriptTitle = ""
                        // Only claim Gemma4 ran when it actually produced the text.
                        var ppNote = ""
                        if (switchGemma.isChecked) {
                            transcribeStatus.text = "post-processing..."
                            transcribeProgress.visibility = android.view.View.VISIBLE
                            try {
                                val mode = spinnerGemmaMode.selectedItem?.toString() ?: "cleanup"
                                val targetLang = spinnerLang.selectedItem?.toString() ?: "sk"
                                val provider = AppConfig.llmProvider
                                // Split long transcripts so the model context window is never exceeded.
                                val maxInputChars = ((AppConfig.llmMaxContextTokens - AppConfig.llmOutputReserve) * 4 / 5).toInt().coerceAtLeast(500)
                                val chunks = mutableListOf<String>()
                                var remaining = text
                                while (remaining.length > maxInputChars) {
                                    var cut = remaining.lastIndexOf(". ", maxInputChars)
                                    if (cut < maxInputChars / 2) cut = remaining.lastIndexOf(" ", maxInputChars)
                                    if (cut < maxInputChars / 2) cut = maxInputChars
                                    chunks.add(remaining.substring(0, cut + 1).trim())
                                    remaining = remaining.substring(cut + 1).trim()
                                }
                                if (remaining.isNotEmpty()) chunks.add(remaining)
                                if (chunks.isEmpty()) chunks.add(text)
                                val results = mutableListOf<String>()
                                for (chunk in chunks) {
                                    val prompt = when (mode) {
                                        "cleanup" -> "Fix spelling, grammar, and punctuation in this transcription. Keep the original language. Return only the corrected text:\n\n$chunk"
                                        "translate" -> "Translate the following text to ${langName(targetLang)}. Return only the translation:\n\n$chunk"
                                        "summarize" -> "Summarize the following text in a few sentences. Return only the summary:\n\n$chunk"
                                        "rewrite" -> "Rewrite the following text to be clearer and more readable. Return only the rewritten text:\n\n$chunk"
                                        else -> chunk
                                    }
                                    val result = if (provider == "gemma" || provider == "gemini") {
                                        val modelPath = findGemmaModelPath()
                                        if (modelPath == null) null
                                        else {
                                            val handle = GemmaLib.loadTextModel(modelPath)
                                            if (handle == 0L) null
                                            else {
                                                val r = GemmaLib.generateText(handle, prompt, AppConfig.llmOutputReserve)
                                                GemmaLib.releaseTextModel(handle)
                                                r
                                            }
                                        }
                                    } else {
                                        LlmClient.complete(prompt)
                                    }
                                    if (result != null && result.isNotBlank() && !result.contains('\uFFFD')) {
                                        results.add(result.trim())
                                    } else {
                                        results.add(chunk)
                                    }
                                }
                                val processedText = results.joinToString("\n\n")
                                ppNote = if (provider == "gemma" || provider == "gemini") {
                                    " (Gemma4 $mode${if (chunks.size > 1) ", ${chunks.size} chunks" else ""})"
                                } else {
                                    " (${provider} $mode${if (chunks.size > 1) ", ${chunks.size} chunks" else ""})"
                                }
                                try {
                                    val tp = "Generate a short (max 6 words) title for this text. Return only the title, no quotes:\n\n${processedText.take(2000)}"
                                    val tr = if (provider == "gemma" || provider == "gemini") {
                                        val modelPath = findGemmaModelPath()
                                        if (modelPath == null) null
                                        else {
                                            val handle = GemmaLib.loadTextModel(modelPath)
                                            if (handle == 0L) null
                                            else {
                                                val r = GemmaLib.generateText(handle, tp, 32)
                                                GemmaLib.releaseTextModel(handle)
                                                r
                                            }
                                        }
                                    } else {
                                        LlmClient.complete(tp)
                                    }
                                    if (tr != null && tr.isNotBlank()) {
                                        lastTranscriptTitle = tr.trim().trim('"').take(60)
                                    }
                                } catch (_: Exception) { /* ignore */ }
                                if (processedText.isBlank()) {
                                    ppNote = " (LLM returned nothing usable)"
                                }
                                finalText = processedText
                            } catch (e: Exception) {
                                ppNote = " (LLM error: ${e.message})"
                            }
                            transcribeProgress.visibility = android.view.View.GONE
                        }
                        lastTranscript = finalText
                        transcribeOut.setText(finalText)
                        transcribeStatus.text = "done: ${finalText.length} chars, " +
                            "${j.optInt("chunks", 1)} chunk(s)$ppNote"
                        val outputPaths = mutableListOf<String>()
                        val outputArray = j.optJSONArray("outputs")
                        if (outputArray != null) {
                            for (i in 0 until outputArray.length()) {
                                outputArray.optJSONObject(i)?.optString("path")?.takeIf { it.isNotBlank() }
                                    ?.let { outputPaths.add(it) }
                            }
                        }
                        val deletedByServer = j.optBoolean("deleted_source", false)
                        if (deleteRequested && !deletedByServer) {
                            if (DeleteSourceGuard.shouldDelete(true, outputPaths, "done") && deleteSourceUri(uri)) {
                                ConsoleLogger.log(
                                    ConsoleLogger.Level.WARN,
                                    "transcribe",
                                    "source deleted after outputs: ${outputPaths.joinToString()}",
                                )
                            } else {
                                ConsoleLogger.log(
                                    ConsoleLogger.Level.WARN,
                                    "transcribe",
                                    "delete requested but source kept (no confirmed output path)",
                                )
                            }
                        }
                        ConsoleLogger.log(
                            ConsoleLogger.Level.SUCCESS,
                            "transcribe",
                            "done ${finalText.length} chars · ${j.optInt("chunks", 1)} chunk(s) · ${j.optString("model", model)}$ppNote",
                        )
                        transcribeProgress.progress = 100
                        transcribeProgress.postDelayed({ transcribeProgress.visibility = android.view.View.GONE }, 600)
                        btnSaveTranscript.visibility = android.view.View.VISIBLE
                    } else {
                        transcribeStatus.text = "error: " + j.optString("error", resp)
                        ConsoleLogger.log(
                            ConsoleLogger.Level.ERROR,
                            "transcribe",
                            "server error: ${j.optString("error", resp).take(300)}",
                        )
                    }
                } catch (e: Exception) {
                    transcribeStatus.text = "error: ${e.message}"
                    ConsoleLogger.log(ConsoleLogger.Level.ERROR, "transcribe", "parse error: ${e.message}")
                }
            }
        }.start()
    }

    private fun deleteSourceUri(uri: android.net.Uri): Boolean {
        return try {
            val ok = if (uri.scheme == "file") {
                uri.path?.let { java.io.File(it).delete() } ?: false
            } else {
                contentResolver.delete(uri, null, null) > 0
            }
            if (ok) audioUri = null
            ok
        } catch (e: Exception) {
            ConsoleLogger.log(ConsoleLogger.Level.ERROR, "transcribe", "delete source failed: ${e.message}")
            false
        }
    }

    /** Load neural + cloned voice profiles from the local server into the Voice spinner. */
    private fun refreshVoices() {
        if (!::spinnerVoice.isInitialized) return
        Thread {
            val json = httpGet("${activeBaseUrl()}/v1/audio/voices")
            val items = mutableListOf(VoiceChoice("system", "System voice (device)", "system"))
            if (json != null) {
                try {
                    val arr = org.json.JSONObject(json).optJSONArray("voices")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            val id = o.optString("id")
                            if (id.isBlank()) continue
                            val src = o.optString("source")
                            val kind = when (src) {
                                "neural" -> "neural"
                                "cloned" -> "cloned"
                                else -> "preset"
                            }
                            val prefix = when (kind) {
                                "neural" -> "Neural · "
                                "cloned" -> "Cloned · "
                                else -> ""
                            }
                            val name = o.optString("name", id)
                            items.add(VoiceChoice(id, prefix + name, kind))
                        }
                    }
                } catch (_: Exception) { /* keep system voice only */ }
            }
            handler.post {
                val prev = voiceChoices.getOrNull(spinnerVoice.selectedItemPosition)?.id
                voiceChoices = items
                spinnerVoice.adapter = android.widget.ArrayAdapter(
                    this, android.R.layout.simple_spinner_dropdown_item,
                    items.map { it.label })
                val keep = items.indexOfFirst { it.id == prev }
                if (keep >= 0) spinnerVoice.setSelection(keep)
            }
        }.start()
    }

    private fun runVoiceGenerate() {
        val text = voiceText.text.toString().trim()
        if (text.isEmpty()) { toast("Enter text first"); return }
        val emotion = VoiceProfiles.emotions
            .getOrNull(spinnerEmotion.selectedItemPosition)?.id ?: "neutral"
        val lang = voiceLangList.getOrNull(spinnerVoiceLang.selectedItemPosition) ?: "sk"
        val choice = voiceChoices.getOrNull(spinnerVoice.selectedItemPosition)
        btnVoiceGenerate.isEnabled = false
        voiceStatus.text = "generating…"
        Thread {
            val payload = org.json.JSONObject()
                .put("input", text).put("emotion", emotion).put("language", lang)
            when (choice?.kind) {
                "neural" -> payload.put("voice", choice.id)
                "cloned" -> payload.put("voice_id", choice.id)
                "system" -> payload.put("model", "system")
                else -> {}
            }
            val bytes = httpPostBytes("${activeBaseUrl()}/v1/audio/speech", payload.toString())
            handler.post {
                btnVoiceGenerate.isEnabled = true
                if (bytes == null || bytes.isEmpty()) {
                    voiceStatus.text = "error: no audio (see console)"
                    return@post
                }
                val file = java.io.File(cacheDir, "tts_${System.currentTimeMillis()}.wav")
                file.writeBytes(bytes)
                val meta = OutputStore.store(this, "audio", ".wav", bytes, "voice")
                val preset = VoiceProfiles.emotion(emotion)
                val usingSystem = choice == null || choice.kind == "system"
                voiceStatus.text = "generated ${bytes.size / 1024} KB · " +
                    "${meta?.get("path") ?: file.name}" +
                    (if (choice != null && !usingSystem) " · ${choice.label}" else "") +
                    (if (preset != null && !VoiceProfiles.isApplied(emotion))
                        "\nEmotion '$emotion' is not supported by this voice."
                    else "")
                playTts(file)
            }
        }.start()
    }

    private fun playTts(file: java.io.File) {
        try {
            ttsPlayer?.release()
            ttsPlayer = android.media.MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { release() }
                prepare()
                start()
            }
        } catch (e: Exception) {
            ConsoleLogger.log(ConsoleLogger.Level.ERROR, "voice", "playback failed: ${e.message}")
        }
    }

    private fun httpPostBytes(url: String, body: String): ByteArray? {
        val started = System.currentTimeMillis()
        httpLog("POST", url, started)
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 120_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            if (AppConfig.authToken.isNotBlank()) {
                conn.setRequestProperty("Authorization", "Bearer ${AppConfig.authToken}")
            }
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            if (code in 200..299) {
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                httpLog("POST", url, started, code = code, bytes = bytes.size)
                bytes
            } else {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                conn.disconnect()
                httpLog("POST", url, started, code = code, bytes = err.length)
                ConsoleLogger.log(
                    ConsoleLogger.Level.ERROR, "voice", "HTTP $code: ${err.take(300)}")
                null
            }
        } catch (e: Exception) {
            httpLog("POST", url, started, error = e.message)
            null
        }
    }

    private fun confirmCloneConsent(uri: android.net.Uri) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Clone this voice?")
            .setMessage("Only clone a voice you own or have permission to use. " +
                "The reference audio stays on this phone.")
            .setPositiveButton("I have permission") { _, _ -> uploadVoiceRef(uri) }
            .setNegativeButton("Cancel") { _, _ ->
                voiceRefUri = null
                cloneStatus.text = ""
            }
            .show()
    }

    private fun uploadVoiceRef(uri: android.net.Uri) {
        cloneStatus.text = "uploading reference…"
        val lang = spinnerVoiceLang.selectedItem?.toString() ?: "sk"
        Thread {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes == null) {
                handler.post { cloneStatus.text = "error: cannot read file" }
                return@Thread
            }
            val name = uri.lastPathSegment ?: "reference"
            val resp = httpMultipart(
                "${activeBaseUrl()}/v1/audio/voices/clone",
                mapOf(
                    "name" to "Voice ${System.currentTimeMillis()}",
                    "language" to lang,
                    "consent" to "true",
                ),
                "file", name, "audio/*", bytes,
            )
            handler.post {
                if (resp == null) {
                    cloneStatus.text = "error: no response"
                    return@post
                }
                val j = try { org.json.JSONObject(resp) } catch (_: Exception) { null }
                if (j != null && j.optString("source") == "cloned") {
                    val src = j.optString("reference_text_source", "")
                    cloneStatus.text = "saved: ${j.optString("name")} · transcript: $src\nPick it in the Voice list above."
                    toast("Cloned voice saved — pick it in the Voice list")
                    refreshVoices()
                } else {
                    val msg = j?.optString("reason").orEmpty().ifBlank {
                        j?.optString("error").orEmpty().ifBlank { resp.take(400) }
                    }
                    cloneStatus.text = msg.take(400)
                }
            }
        }.start()
    }

    private fun toggleRecording() {
        if (isRecording) {
            stopRecording()
        } else {
            startRecording()
        }
    }

    private fun startRecording() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 2001)
            return
        }
        try {
            val dir = cacheDir
            recordingFile = java.io.File(dir, "recording_${System.currentTimeMillis()}.m4a")
            mediaRecorder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                android.media.MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                android.media.MediaRecorder()
            }
            val requestedQuality = RecordingQuality.value(
                spinnerQuality.selectedItem?.toString() ?: "standard")
            var (bitRate, sampleRate) = RecordingQuality.preset(requestedQuality)
            fun configure(br: Int, sr: Int) {
                mediaRecorder!!.apply {
                    setAudioSource(android.media.MediaRecorder.AudioSource.MIC)
                    setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC)
                    setAudioEncodingBitRate(br)
                    setAudioSamplingRate(sr)
                    setOutputFile(recordingFile!!.absolutePath)
                }
            }
            try {
                configure(bitRate, sampleRate)
                mediaRecorder!!.prepare()
            } catch (e: Exception) {
                ConsoleLogger.log(
                    ConsoleLogger.Level.WARN,
                    "recording",
                    "quality $requestedQuality failed (${e.message}); falling back to standard",
                )
                bitRate = 128000
                sampleRate = 44100
                configure(bitRate, sampleRate)
                mediaRecorder!!.prepare()
            }
            mediaRecorder!!.start()
            isRecording = true
            btnRecordAudio.text = "Stop"
            audioFileLabel.text = "recording... ($requestedQuality ${bitRate / 1000} kbps / ${sampleRate / 1000} kHz)"
            ConsoleLogger.log(
                ConsoleLogger.Level.SUCCESS,
                "recording",
                "started → ${recordingFile?.name} · $requestedQuality ${bitRate / 1000} kbps / $sampleRate Hz",
            )
            toast("Recording started")
        } catch (e: Exception) {
            ConsoleLogger.log(ConsoleLogger.Level.ERROR, "recording", "start failed: ${e.message}")
            toast("record failed: ${e.message}")
            mediaRecorder?.release()
            mediaRecorder = null
        }
    }

    private fun stopRecording() {
        val recorder = mediaRecorder
        mediaRecorder = null
        if (recorder != null) {
            // stop() and release() are separate calls on purpose: MediaRecorder.stop()
            // throws when no frames were captured (e.g. a tap right after start), and
            // the recorder must still be released in that case.
            try {
                recorder.stop()
            } catch (e: Exception) {
                toast("stop failed: ${e.message}")
            }
            try {
                recorder.release()
            } catch (_: Exception) { /* cleanup */ }
        }
        isRecording = false
        btnRecordAudio.text = "Record"
        val f = recordingFile
        recordingFile = null
        if (f != null && f.exists() && f.length() > 0) {
            audioUri = android.net.Uri.fromFile(f)
            audioFileLabel.text = "recorded: ${f.name} (${f.length() / 1024} KB)"
            ConsoleLogger.log(ConsoleLogger.Level.SUCCESS, "recording", "saved ${f.name} (${f.length() / 1024} KB)")
            toast("Recording saved, ready to transcribe")
        } else {
            ConsoleLogger.log(ConsoleLogger.Level.WARN, "recording", "empty recording discarded")
            toast("recording empty")
            f?.delete()
        }
    }

    private fun runUpscale() {
        val uri = imageUri ?: run { toast("Pick an image first"); return }
        visionOut.text = "upscaling…"
        btnUpscale.isEnabled = false
        Thread {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes == null) {
                handler.post { btnUpscale.isEnabled = true; visionOut.text = "error: cannot read file" }
                return@Thread
            }
            val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            val body = org.json.JSONObject().put("image", b64).put("scale", 2).toString()
            val resp = httpPostJson("http://127.0.0.1:8101/v1/images/upscale", body)
            handler.post {
                btnUpscale.isEnabled = true
                if (resp == null) { captionOut.text = "error: no response"; return@post }
                try {
                    val j = org.json.JSONObject(resp)
                    val out = j.optString("image", "")
                    if (out.isEmpty()) { visionOut.text = "error: " + j.optString("error", resp); return@post }
                    val outBytes = android.util.Base64.decode(out, android.util.Base64.DEFAULT)
                    val bmp = android.graphics.BitmapFactory.decodeByteArray(outBytes, 0, outBytes.size)
                    lastBitmap = bmp
                    genImage.setImageBitmap(bmp)
                    genImage.visibility = View.VISIBLE
                    btnSaveImage.visibility = View.VISIBLE
                    visionOut.text = "upscaled 2x"
                } catch (e: Exception) {
                    visionOut.text = "error: ${e.message}"
                }
            }
        }.start()
    }

    private fun runCaption() {
        val uri = imageUri ?: run { toast("Pick an image first"); return }
        captionOut.text = "captioning…"
        btnCaption.isEnabled = false
        Thread {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes == null) {
                handler.post { btnCaption.isEnabled = true; captionOut.text = "error: cannot read file" }
                return@Thread
            }
            val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            val body = org.json.JSONObject().put("image", b64).toString()
            val resp = httpPostJson("http://127.0.0.1:8101/v1/images/caption", body)
            handler.post {
                btnCaption.isEnabled = true
                if (resp == null) { captionOut.text = "error: no response"; return@post }
                try {
                    val j = org.json.JSONObject(resp)
                    val caption = j.optString("caption", j.optString("text", ""))
                    captionOut.text = if (caption.isNotEmpty()) caption
                    else "error: " + j.optString("error", resp)
                } catch (e: Exception) {
                    captionOut.text = "error: ${e.message}"
                }
            }
        }.start()
    }


    /** OCR on the picked image through our own /v1/images/ocr endpoint.
     * Honest errors: 503 shows the reason (model not downloaded, low RAM,
     * will-not-load); first run pays engine build (~15-20 s, then cached). */
    private var lastOcrModel: String = "xiaomi-ocr-0"

    private fun runOcr() {
        val uri = imageUri ?: run { toast("Pick an image first"); return }
        val ocrAssets = downloader.allAssets().filter { it.kind == "ocr" }
        if (ocrAssets.isEmpty()) {
            toast("No OCR models available. Install one from Models → OCR / Text Recognition.")
            return
        }
        // Show model picker dialog (installed first, then downloadable).
        val installed = ocrAssets.filter { downloader.isReady(it.id) }
        val notInstalled = ocrAssets.filter { !downloader.isReady(it.id) }
        val items = (installed.map { it.id to "${it.title} · installed" } +
            notInstalled.map { it.id to "${it.title} · ${it.sizeMb} MB" }).toTypedArray()
        val selected = ArrayList<String>()
        android.app.AlertDialog.Builder(this)
            .setTitle("Choose OCR model")
            .setSingleChoiceItems(items.map { it.second }.toTypedArray(), 0) { _, which ->
                selected.add(items[which].first)
            }
            .setPositiveButton("OK") { _, _ ->
                val modelId = selected.firstOrNull() ?: items[0].first
                lastOcrModel = modelId
                runOcrWithModel(uri, modelId)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runOcrWithModel(uri: android.net.Uri, modelId: String) {
        ocrOut.text = "ocr: reading page with $modelId… first run can take 15-60 s"
        btnOcr.isEnabled = false
        btnCaption.isEnabled = false
        Thread {
            var resp: String? = null
            var readBytes: ByteArray? = null
            try {
                readBytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (e: Exception) {
                handler.post {
                    btnOcr.isEnabled = true; btnCaption.isEnabled = true
                    ocrOut.text = "error: cannot read file: ${e.message}"
                }
                return@Thread
            }
            if (readBytes == null || readBytes.isEmpty()) {
                handler.post { btnOcr.isEnabled = true; btnCaption.isEnabled = true; ocrOut.text = "error: empty file" }
                return@Thread
            }
            try {
                val b64 = android.util.Base64.encodeToString(readBytes, android.util.Base64.NO_WRAP)
                val body = org.json.JSONObject()
                    .put("image", b64)
                    .put("language", "auto")
                    .put("model", modelId)
                    .toString()
                resp = httpPostJson("http://127.0.0.1:8101/v1/images/ocr", body)
            } catch (e: Exception) {
                resp = null
                log("ocr request failed: ${e.message}")
            }
            handler.post {
                btnOcr.isEnabled = true
                btnCaption.isEnabled = true
                if (resp == null) {
                    ocrOut.text = "error: no response (is the server STARTed?)"
                    return@post
                }
                try {
                    val j = org.json.JSONObject(resp)
                    val text = j.optString("text", "")
                    ocrOut.text = when {
                        text.isNotEmpty() -> {
                            if (text.length > 4000) text.take(4000) + "\n… (full result saved to Outputs → text)"
                            else text
                        }
                        else -> {
                            val reason = j.optString("reason", "")
                            val err = j.optString("error", j.optString("detail", resp))
                            "error: " + (if (reason.isNotEmpty()) "$err — $reason" else err)
                        }
                    }
                } catch (e: Exception) {
                    ocrOut.text = "error: ${e.message}"
                }
            }
        }.start()
    }


    private fun saveBitmapToGallery(bmp: android.graphics.Bitmap): Boolean {
        return try {
            val name = "lenswright_${System.currentTimeMillis()}.png"
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Lenswright")
            }
            val uri = contentResolver.insert(
                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
            ) ?: return false
            contentResolver.openOutputStream(uri)?.use {
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            } ?: return false
            true
        } catch (e: Exception) {
            log("save image failed: ${e.message}")
            false
        }
    }

    private fun saveTextToDownloads(text: String, title: String? = null): Boolean {
        return try {
            val safeTitle = title?.replace(Regex("[^A-Za-z0-9 _-]"), "")?.trim()?.replace(" ", "_")
            val base = if (safeTitle.isNullOrBlank()) "lenswright_${System.currentTimeMillis()}" else safeTitle
            val name = "$base.md"
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
                put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/markdown")
                put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download/Lenswright")
            }
            val uri = contentResolver.insert(
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
            ) ?: return false
            contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } ?: return false
            true
        } catch (e: Exception) {
            log("save transcript failed: ${e.message}")
            false
        }
    }


    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Never free native engines under an in-flight request: that is a UAF.
        if (manager.status().active > 0) return
        // TRIM_MEMORY_UI_HIDDEN (20) is not memory pressure: it means the UI
        // went to the background. The numeric levels are not monotonic, so
        // comparisons like `level >= RUNNING_LOW` misclassify it.
        when (level) {
            android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                releaseEnginesAsync("idle image/upscale engines (app hidden)") {
                    EngineRelease.releaseForKind("image")
                }
            }
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                releaseEnginesAsync("image/upscale engines (memory pressure)") {
                    EngineRelease.releaseForKind("image")
                }
            }
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                releaseEnginesAsync("heavy engines (memory pressure)") {
                    EngineRelease.releaseForKind("image")
                    EngineRelease.releaseVlm()
                    EngineRelease.releaseColorize()
                    EngineRelease.releaseForKind("audio")
                }
            }
        }
    }

    private fun releaseEnginesAsync(label: String, block: () -> Unit) {
        Thread {
            try {
                block()
                runOnUiThread { log("released $label") }
            } catch (e: Exception) {
                runOnUiThread { log("trim release failed: ${e.message}") }
            }
        }.start()
    }

    private fun runInpaint() {
        val img = inpaintUri ?: run { toast("Pick an image first"); return }
        val rawMode = spinnerPaintMode.selectedItem?.toString() ?: "add"
        val outpaint = rawMode.startsWith("outpaint")
        // Outpaint expands the canvas, so it needs no mask and no strength.
        val mask = if (outpaint) null else maskUri ?: run { toast("Pick a mask first"); return }
        val mode = if (outpaint) "add" else rawMode
        val prompt = paintPrompt.text.toString().trim()
        if (mode != "color" && prompt.isEmpty()) { toast("Enter a prompt"); return }
        paintStatus.text = "inpainting…"
        btnInpaint.isEnabled = false
        Thread {
            val imgB64 = contentResolver.openInputStream(img)?.use { it.readBytes() }?.let {
                android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP)
            }
            val maskB64 = mask?.let { uri ->
                contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let {
                    android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP)
                }
            }
            if (imgB64 == null || (!outpaint && maskB64 == null)) {
                handler.post { btnInpaint.isEnabled = true; paintStatus.text = "error: cannot read files" }
                return@Thread
            }
            val body = org.json.JSONObject().put("image", imgB64)
            val endpoint = if (outpaint) {
                body.put("prompt", prompt)
                    .put("negative_prompt", paintNegative.text.toString().trim())
                    .put("guidance", paintGuidance.text.toString().trim().toFloatOrNull() ?: 1.0f)
                    .put("margin", 0.25)
                    .put("steps", 6)
                "http://127.0.0.1:8101/v1/images/outpaint"
            } else {
                body.put("mask", maskB64)
                    .put("prompt", prompt)
                    .put("negative_prompt", paintNegative.text.toString().trim())
                    .put("guidance", paintGuidance.text.toString().trim().toFloatOrNull() ?: 1.0f)
                    .put("strength", paintStrength.progress / 100.0)
                    .put("mode", mode)
                    .put("color", paintColor.text.toString().trim().ifEmpty { "#0066FF" })
                    .put("width", 512).put("height", 512)
                "http://127.0.0.1:8101/v1/images/inpaint"
            }
            val resp = httpPostJson(endpoint, body.toString())
            handler.post {
                btnInpaint.isEnabled = true
                if (resp == null) { paintStatus.text = "error: no response"; return@post }
                try {
                    val j = org.json.JSONObject(resp)
                    val b64 = j.optString("image", "")
                    if (b64.isEmpty()) { paintStatus.text = "error: " + j.optString("error", resp); return@post }
                    val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                    val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    lastInpaintBitmap = bmp
                    paintImage.setImageBitmap(bmp)
                    paintImage.visibility = View.VISIBLE
                    btnSaveInpaint.visibility = View.VISIBLE
                    val outSize = j.optJSONArray("output_size")
                    val sizeTxt = if (outSize != null) {
                        " " + outSize.optInt(0) + "x" + outSize.optInt(1)
                    } else ""
                    paintStatus.text = "done" + sizeTxt + " (" + j.optString("engine", "onnx") +
                        ", " + j.optDouble("elapsed", 0.0) + "s)"
                } catch (e: Exception) {
                    paintStatus.text = "error: ${e.message}"
                }
            }
        }.start()
    }

    private fun httpLog(method: String, url: String, started: Long,
                        code: Int? = null, bytes: Int? = null, error: String? = null) {
        val path = runCatching { android.net.Uri.parse(url).path ?: url }.getOrDefault(url)
        val ms = System.currentTimeMillis() - started
        val message = when {
            error != null -> "$method $path failed after ${ms}ms: $error"
            code != null -> "$method $path → $code in ${ms}ms" + (bytes?.let { " (${it} B)" } ?: "")
            else -> "$method $path …"
        }
        val level = when {
            error != null -> ConsoleLogger.Level.ERROR
            code != null && code in 200..299 -> ConsoleLogger.Level.SUCCESS
            code != null -> ConsoleLogger.Level.ERROR
            else -> ConsoleLogger.Level.INFO
        }
        ConsoleLogger.log(level, "http", message)
    }

    private fun httpPostJson(url: String, body: String): String? {
        val started = System.currentTimeMillis()
        httpLog("POST", url, started)
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 600_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            if (AppConfig.authToken.isNotBlank()) {
                conn.setRequestProperty("Authorization", "Bearer ${AppConfig.authToken}")
            }
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = stream?.bufferedReader()?.use { it.readText() }
            conn.disconnect()
            httpLog("POST", url, started, code = code, bytes = resp?.length)
            resp
        } catch (e: Exception) {
            httpLog("POST", url, started, error = e.message)
            log("HTTP error: ${e.message}")
            null
        }
    }

    private fun runVideoAnalyze() {
        val uri = videoUri
        if (uri == null) { toast("Choose a video first"); return }
        val asr = checkVideoAsr.isChecked
        val ocr = checkVideoOcr.isChecked
        if (!asr && !ocr) { toast("Enable transcript or OCR"); return }
        val mode = if (asr && ocr) "transcript+ocr" else if (asr) "transcript" else "ocr"
        val order = when (videoOrderGroup.checkedRadioButtonId) {
            R.id.radioVideoOcrFirst -> "ocr_first"
            R.id.radioVideoParallel -> "parallel"
            else -> "asr_first"
        }
        val lang = spinnerVideoLang.selectedItem?.toString() ?: "sk"
        btnAnalyzeVideo.isEnabled = false
        btnCancelVideo.isEnabled = false
        videoProgress.progress = 0
        videoOut.text = ""
        videoStatus.text = "Preparing video…"
        val name = displayName(uri) ?: "video.mp4"
        val ext = safeExtension(name.substringAfterLast('.', "mp4"))
        val cacheFile = File(cacheDir, "video-${System.nanoTime()}.$ext")
        Thread {
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    cacheFile.outputStream().use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("cannot open selected video")
                val fields = linkedMapOf(
                    "mode" to mode,
                    "order" to order,
                    "asr_model" to "turbo",
                    "language" to if (lang == "auto") "" else lang,
                    "ocr_model" to "xiaomi-ocr-0",
                    "scene_threshold" to "0.30",
                    "max_fps" to "0.5",
                    "dedupe" to "true",
                    "dedupe_threshold" to "6",
                    "ocr_min_chars" to "3",
                    "ocr_max_side" to "960",
                    "ocr_max_tokens" to "512",
                )
                handler.post { videoStatus.text = "Uploading ${name.take(40)}…" }
                val resp = httpMultipartFile(
                    "${activeBaseUrl()}/v1/video/analyze", fields,
                    "file", name, "video/*", cacheFile,
                )
                if (resp == null) {
                    handler.post {
                        videoStatus.text = "Upload failed (see Console)"
                        btnAnalyzeVideo.isEnabled = true
                    }
                    return@Thread
                }
                val j = org.json.JSONObject(resp)
                val id = j.optString("task_id").ifBlank { j.optString("id") }
                if (id.isBlank()) {
                    handler.post {
                        videoStatus.text = "Server error: ${j.optString("error", resp.take(200))}"
                        btnAnalyzeVideo.isEnabled = true
                    }
                    return@Thread
                }
                videoJobId = id
                handler.post {
                    btnCancelVideo.isEnabled = true
                    videoStatus.text = "Queued $id"
                }
                pollVideoJob(id)
            } catch (e: Exception) {
                handler.post {
                    videoStatus.text = "error: ${e.message}"
                    btnAnalyzeVideo.isEnabled = true
                    btnCancelVideo.isEnabled = false
                }
            } finally {
                cacheFile.delete()
            }
        }.start()
    }

    private fun pollVideoJob(id: String) {
        Thread {
            var last = ""
            while (videoJobId == id) {
                val text = try {
                    val conn = URL("${activeBaseUrl()}/v1/tasks/$id").openConnection() as HttpURLConnection
                    conn.requestMethod = "GET"
                    conn.connectTimeout = 10_000
                    conn.readTimeout = 30_000
                    if (AppConfig.authToken.isNotBlank()) {
                        conn.setRequestProperty("Authorization", "Bearer ${AppConfig.authToken}")
                    }
                    val code = conn.responseCode
                    val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() } ?: ""
                    conn.disconnect()
                    body
                } catch (e: Exception) {
                    ""
                }
                if (text.isNotBlank()) {
                    val j = runCatching { org.json.JSONObject(text) }.getOrNull()
                    if (j != null) {
                        val state = j.optString("state", "running")
                        val stage = j.optString("stage", state)
                        val percent = j.optInt("percent", 0)
                        val framesDone = j.optInt("frames_done", 0)
                        val framesTotal = j.optInt("frames_total", 0)
                        val asrDone = j.optBoolean("asr_done", false)
                        val detail = buildString {
                            append("$stage $percent%")
                            if (framesTotal > 0) append(" · frames $framesDone/$framesTotal")
                            if (asrDone) append(" · ASR done")
                            val msg = j.optString("message")
                            if (msg.isNotBlank() && msg != "done") append(" · ${msg.take(80)}")
                        }
                        if (detail != last) {
                            last = detail
                            handler.post {
                                videoProgress.progress = percent.coerceIn(0, 100)
                                videoStatus.text = detail
                            }
                        }
                        if (state == "done" || state == "error" || state == "cancelled") {
                            val result = j.optJSONObject("result")
                            val outputs = result?.optJSONArray("outputs") ?: j.optJSONArray("outputs")
                            val lines = ArrayList<String>()
                            if (result != null) {
                                val stats = result.optJSONObject("stats")
                                lines.add("Done: OCR frames ${stats?.optInt("ocr_frames", 0) ?: 0}" +
                                    ", kept ${stats?.optInt("frames_kept", 0) ?: 0}" +
                                    ", elapsed ${result.optDouble("elapsed", 0.0).let { "%.1f".format(it) }}s")
                            }
                            if (state != "done") {
                                lines.add("State: $state ${j.optString("error")}".trim())
                            }
                            if (outputs != null) {
                                for (i in 0 until outputs.length()) {
                                    val o = outputs.optJSONObject(i) ?: continue
                                    lines.add("• ${o.optString("path").ifBlank { o.optString("name") }}")
                                }
                            }
                            handler.post {
                                videoProgress.progress = if (state == "done") 100 else percent
                                videoStatus.text = if (state == "done") "Done" else "State: $state"
                                videoOut.text = lines.joinToString("\n")
                                btnAnalyzeVideo.isEnabled = true
                                btnCancelVideo.isEnabled = false
                                refreshOutputsNative()
                                refreshServerState()
                            }
                            if (videoJobId == id) videoJobId = ""
                            return@Thread
                        }
                    }
                }
                try { Thread.sleep(2000) } catch (_: InterruptedException) { return@Thread }
            }
        }.start()
    }

    private fun cancelVideoAnalyze() {
        val id = videoJobId
        if (id.isBlank()) return
        btnCancelVideo.isEnabled = false
        videoStatus.text = "Cancelling…"
        Thread {
            httpPostBytes("${activeBaseUrl()}/v1/tasks/$id/cancel", "{}")
        }.start()
    }

    /** Streaming multipart upload for large files (video analyze). */
    private fun httpMultipartFile(
        url: String,
        fields: Map<String, String>,
        fileField: String,
        fileName: String,
        mime: String,
        file: File,
    ): String? {
        val started = System.currentTimeMillis()
        httpLog("POST", url, started)
        return try {
            val boundary = "----LenswrightBoundary" + System.currentTimeMillis()
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 1_200_000
            conn.doOutput = true
            conn.setChunkedStreamingMode(256 * 1024)
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            if (AppConfig.authToken.isNotBlank()) {
                conn.setRequestProperty("Authorization", "Bearer ${AppConfig.authToken}")
            }
            DataOutputStream(conn.outputStream).use { out ->
                for ((k, v) in fields) {
                    out.writeBytes("--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"$k\"\r\n\r\n")
                    out.writeBytes("$v\r\n")
                }
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"$fileField\"; filename=\"$fileName\"\r\n")
                out.writeBytes("Content-Type: $mime\r\n\r\n")
                file.inputStream().use { input ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
                out.writeBytes("\r\n--$boundary--\r\n")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = stream?.bufferedReader()?.use { it.readText() }
            conn.disconnect()
            httpLog("POST", url, started, code = code, bytes = resp?.length)
            resp
        } catch (e: Exception) {
            httpLog("POST", url, started, error = e.message)
            log("HTTP error: ${e.message}")
            null
        }
    }

    private fun httpMultipart(
        url: String,
        fields: Map<String, String>,
        fileField: String,
        fileName: String,
        mime: String,
        fileBytes: ByteArray,
    ): String? {
        val started = System.currentTimeMillis()
        httpLog("POST", url, started)
        return try {
            val boundary = "----LenswrightBoundary" + System.currentTimeMillis()
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 600_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            if (AppConfig.authToken.isNotBlank()) {
                conn.setRequestProperty("Authorization", "Bearer ${AppConfig.authToken}")
            }
            DataOutputStream(conn.outputStream).use { out ->
                for ((k, v) in fields) {
                    out.writeBytes("--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"$k\"\r\n\r\n")
                    out.writeBytes("$v\r\n")
                }
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"$fileField\"; filename=\"$fileName\"\r\n")
                out.writeBytes("Content-Type: $mime\r\n\r\n")
                out.write(fileBytes)
                out.writeBytes("\r\n--$boundary--\r\n")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = stream?.bufferedReader()?.use { it.readText() }
            conn.disconnect()
            httpLog("POST", url, started, code = code, bytes = resp?.length)
            resp
        } catch (e: Exception) {
            httpLog("POST", url, started, error = e.message)
            log("HTTP error: ${e.message}")
            null
        }
    }


    private fun openOutputsTab() {
        selectTab(screenList.indexOf(screenOutputs))
    }

    private fun selectTab(index: Int, animate: Boolean = true) {
        val safe = index.coerceIn(0, screenList.lastIndex)
        val old = screenList.getOrNull(currentTab)
        val next = screenList[safe]
        // Direction follows the bottom-bar order (Home, OCR, Upscale, ..., More),
        // not the raw screen index — that made the slide come from the wrong side.
        val forward = NavModel.transitionOrder(safe) >= NavModel.transitionOrder(currentTab)

        if (animate && old != null && old !== next) {
            val width = screenHost.width.coerceAtLeast(1).toFloat()
            val dir = if (forward) 1f else -1f
            next.bringToFront()
            next.visibility = View.VISIBLE
            next.translationX = dir * width
            next.alpha = 0.85f
            next.animate()
                .translationX(0f).alpha(1f)
                .setDuration(260)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
            old.animate()
                .translationX(-dir * width * 0.28f).alpha(0f)
                .setDuration(220)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction {
                    old.visibility = View.GONE
                    old.translationX = 0f
                    old.alpha = 1f
                }
                .start()
        } else {
            for ((i, v) in screenList.withIndex()) {
                v.visibility = if (i == safe) View.VISIBLE else View.GONE
                v.translationX = 0f
                v.alpha = 1f
            }
        }

        currentTab = safe
        // Models can be installed from another tab while this screen exists;
        // refresh the picker every time Generate becomes visible.
        if (next === screenGenerate) refreshGenerateModels()
        if (::navView.isInitialized) navView.setCheckedItem(navIds.getOrElse(safe) { navIds.first() })
        findViewById<TextView>(R.id.headerTitle)?.text = tabLabels.getOrElse(safe) { "" }
        findViewById<TextView>(R.id.headerSub)?.text = when (safe) {
            0 -> "System snapshot"
            1 -> "Generate images"
            2 -> "Transcribe audio"
            3 -> "Video analysis"
            4 -> "Upscale images"
            5 -> "Caption images"
            6 -> "Edit and inpaint"
            7 -> "Tools"
            8 -> "Voice and speech"
            9 -> "Generated files"
            10 -> "Installed and available models"
            11 -> "Server role and runtime"
            12 -> "Scheduled folder transcription"
            else -> ""
        }
        if (next === screenTasks) refreshTasks()
        if (next === screenVoice) refreshVoices()
        if (next === screenOutputs) refreshOutputsNative()
        val navItem = NavModel.bottomItemFor(safe)
        if (::bottomNav.isInitialized && !syncingBottomNav && bottomNav.selectedItemId != navItem) {
            syncingBottomNav = true
            bottomNav.selectedItemId = navItem
            syncingBottomNav = false
        }
        for ((i, b) in tabButtons.withIndex()) {
            val selected = i == safe
            val bg = androidx.core.content.ContextCompat.getColor(
                this, if (selected) R.color.lenswright_accent else R.color.lenswright_panel2)
            val fg = androidx.core.content.ContextCompat.getColor(
                this, if (selected) R.color.lenswright_accent_on else R.color.lenswright_text)
            b.backgroundTintList = android.content.res.ColorStateList.valueOf(bg)
            b.setTextColor(fg)
            b.iconTint = android.content.res.ColorStateList.valueOf(fg)
            b.strokeWidth = 0
            b.cornerRadius = 10
            b.animate().scaleX(if (selected) 1.03f else 1f).scaleY(if (selected) 1.03f else 1f)
                .setDuration(150).start()
        }
        tabButtons.getOrNull(safe)?.let { b ->
            tabBar.post {
                val parentWidth = (tabBar.parent as? View)?.width ?: 0
                val target = (b.left + b.width / 2 - parentWidth / 2).coerceAtLeast(0)
                (tabBar.parent as? android.widget.HorizontalScrollView)?.smoothScrollTo(target, 0)
            }
        }
    }

    /** Bottom sheet listing every workspace, grouped by nothing but order. */
    /** Short label for the bottom bar (the page title can stay long). */
    private fun navLabel(index: Int): String = when (index) {
        0 -> "Home"
        5 -> "OCR"
        10 -> "Models"
        else -> tabLabels.getOrElse(index) { "" }
    }

    /** Rebuild the bottom bar from NavModel.slots (customizable order/pins). */
    private fun applyBottomNav() {
        if (!::bottomNav.isInitialized || tabLabels.isEmpty() || tabIcons.isEmpty()) return
        syncingBottomNav = true
        try {
            val menu = bottomNav.menu
            menu.clear()
            NavModel.slots.forEach { screen ->
                if (screen !in tabLabels.indices) return@forEach
                val item = menu.add(0, NavModel.itemIdFor(screen), 0, navLabel(screen))
                item.setIcon(tabIcons.getOrElse(screen) { R.drawable.ic_menu })
            }
            val more = menu.add(0, NavModel.MORE_ID, 1, "More")
            more.setIcon(R.drawable.ic_menu)
            val wanted = NavModel.bottomItemFor(currentTab)
            val fallback = if (menu.size() > 0) menu.getItem(0).itemId else 0
            bottomNav.selectedItemId = if (menu.findItem(wanted) != null) wanted else fallback
        } finally {
            syncingBottomNav = false
        }
    }

    /** Pin/unpin a screen in the bottom bar. Returns true when the bar changed. */
    private fun togglePinAndRefresh(screen: Int): Boolean {
        val label = tabLabels.getOrElse(screen) { "" }
        when (NavModel.togglePin(screen)) {
            NavModel.PinResult.PINNED -> toast("$label pinned to the bottom bar")
            NavModel.PinResult.UNPINNED -> toast("$label removed from the bottom bar")
            NavModel.PinResult.FULL -> {
                toast("Bottom bar is full (${NavModel.MAX_SLOTS}) — unpin one first")
                return false
            }
            NavModel.PinResult.KEEP_ONE -> {
                toast("Keep at least one screen in the bottom bar")
                return false
            }
        }
        getSharedPreferences("settings", MODE_PRIVATE).edit()
            .putString(NavModel.PREF_KEY, NavModel.encode()).apply()
        applyBottomNav()
        return true
    }

    /** Clean 2-column grid of all screens; each tile can be pinned to the bar. */
    private fun showNavSheet() {
        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = androidx.core.content.ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_sheet)
        }

        lateinit var refresh: () -> Unit
        refresh = {
            root.removeAllViews()
            root.setPadding(dp(16), dp(16), dp(16), dp(20))
            root.addView(android.widget.TextView(this).apply {
                text = "All screens"
                setTextColor(getColor(R.color.lenswright_text))
                textSize = 19f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            root.addView(android.widget.TextView(this).apply {
                text = "Tap a tile to open it · tap ☆/★ to pin up to ${NavModel.MAX_SLOTS} screens to the bottom bar"
                setTextColor(getColor(R.color.lenswright_muted))
                textSize = 12f
                setPadding(0, dp(4), 0, dp(12))
            })

            fun buildTile(index: Int): android.view.View {
                val pinned = NavModel.isPinned(index)
                val active = index == currentTab
                val card = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(11), dp(4), dp(11))
                    background = androidx.core.content.ContextCompat.getDrawable(
                        this@MainActivity,
                        if (active) R.drawable.bg_sheet_tile_active else R.drawable.bg_sheet_tile,
                    )
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(4)
                        marginEnd = dp(4)
                        bottomMargin = dp(8)
                    }
                    setOnClickListener {
                        selectTab(index)
                        sheet.dismiss()
                    }
                }
                card.addView(android.widget.ImageView(this).apply {
                    setImageResource(tabIcons.getOrElse(index) { R.drawable.ic_menu })
                    setColorFilter(getColor(if (active) R.color.lenswright_accent else R.color.lenswright_accent2))
                    layoutParams = android.widget.LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) }
                })
                card.addView(android.widget.TextView(this).apply {
                    text = tabLabels.getOrElse(index) { "" }
                    textSize = 12.5f
                    setTextColor(getColor(if (active) R.color.lenswright_accent else R.color.lenswright_text))
                    maxLines = 2
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                card.addView(android.widget.TextView(this).apply {
                    text = if (pinned) "★" else "☆"
                    textSize = 17f
                    setTextColor(getColor(if (pinned) R.color.lenswright_accent else R.color.lenswright_muted))
                    gravity = android.view.Gravity.CENTER
                    setPadding(dp(7), dp(5), dp(7), dp(5))
                    contentDescription = if (pinned) "Unpin from bottom bar" else "Pin to bottom bar"
                    setOnClickListener {
                        if (togglePinAndRefresh(index)) refresh()
                    }
                })
                return card
            }

            val scroll = android.widget.ScrollView(this)
            val grid = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(dp(2), 0, dp(2), 0)
            }
            var i = 0
            while (i < tabLabels.size) {
                val row = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                }
                row.addView(buildTile(i))
                if (i + 1 < tabLabels.size) {
                    row.addView(buildTile(i + 1))
                } else {
                    row.addView(android.view.View(this), android.widget.LinearLayout.LayoutParams(0, 1, 1f).apply {
                        marginStart = dp(4); marginEnd = dp(4)
                    })
                }
                grid.addView(row)
                i += 2
            }
            scroll.addView(grid)
            root.addView(scroll)
            root.addView(android.widget.TextView(this).apply {
                text = "Reset bar to default"
                textSize = 12.5f
                setTextColor(getColor(R.color.lenswright_accent2))
                gravity = android.view.Gravity.CENTER
                setPadding(dp(8), dp(10), dp(8), dp(4))
                setOnClickListener {
                    NavModel.reset()
                    getSharedPreferences("settings", MODE_PRIVATE).edit()
                        .putString(NavModel.PREF_KEY, NavModel.encode()).apply()
                    applyBottomNav()
                    refresh()
                    toast("Bottom bar reset to default")
                }
            })
        }

        refresh()
        sheet.setContentView(root)
        sheet.behavior.peekHeight = (resources.displayMetrics.heightPixels * 0.78f).toInt()
        sheet.behavior.skipCollapsed = true
        sheet.show()
    }

    // ---------- log ----------

    private fun log(msg: String) {
        ConsoleLogger.log(ConsoleLogger.Level.INFO, "activity", msg)
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        logLines.addFirst("$ts  $msg")
        // keep full history since app start (no 40-line cap)
        while (logLines.size > 5000) logLines.removeLast()
        renderLog()
    }

    private fun renderLog() {
        activityLog.text = if (logLines.isEmpty()) "ready" else logLines.joinToString("\n")
    }

    /**
     * Resolve the on-device Gemma4 GGUF through the model downloader, not a
     * hand-built path: the downloader writes to getExternalFilesDir()/models,
     * so `filesDir/models/...` never matched and every call looked "not
     * downloaded".
     */
    private fun findGemmaModelPath(): String? {
        val id = "gemma4-e2b-gguf"
        if (!downloader.isReady(id)) return null
        val gguf = downloader.modelDir(id).listFiles()?.firstOrNull { it.name.endsWith(".gguf") }
        return gguf?.absolutePath
    }

    private fun langName(code: String): String = when (code) {
        "sk" -> "Slovak"; "cs" -> "Czech"; "en" -> "English"; "de" -> "German"
        "fr" -> "French"; "es" -> "Spanish"; "it" -> "Italian"; "pl" -> "Polish"
        "ru" -> "Russian"; "uk" -> "Ukrainian"; "hu" -> "Hungarian"; else -> code
    }

    private fun batteryUnrestricted(): Boolean {
        val pm = getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun updateBatteryStatus() {
        val ok = batteryUnrestricted()
        textBatteryStatus.text = if (ok) {
            "Battery optimization is off for Lenswright: the server can keep running in the background."
        } else {
            "Battery optimization is ON: Android may pause the server when the screen is off. Tap the button to allow background running."
        }
        btnBattery.text = if (ok) getString(R.string.label_battery_unrestricted)
        else getString(R.string.label_battery)
        ConsoleLogger.log(
            ConsoleLogger.Level.INFO, "battery",
            if (ok) "app is exempt from battery optimization" else "app is battery-optimized")
    }

    private fun requestBatteryExemption() {
        if (batteryUnrestricted()) {
            toast("Battery optimization is already off for Lenswright")
            return
        }
        ConsoleLogger.log(ConsoleLogger.Level.BTN, "battery", "requesting exemption")
        try {
            startActivity(android.content.Intent(
                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                android.net.Uri.parse("package:$packageName"),
            ))
        } catch (e: Exception) {
            // Some vendors block the direct dialog; open the settings list instead.
            startActivity(android.content.Intent(
                android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    override fun onResume() {
        super.onResume()
        if (::textBatteryStatus.isInitialized) updateBatteryStatus()
    }

    private fun appendConsole(entry: ConsoleLogger.Entry) {
        consoleOut.append("${entry.ts} ${entry.level.name} ${entry.action}: ${entry.message}\n")
        if (consoleOut.text.length > 60000) {
            consoleOut.text = consoleOut.text.takeLast(60000)
        }
        // Scroll only the console itself, and only when the user is already at
        // its bottom. `fullScroll` also asked the parent NestedScrollView to
        // reveal the child, which yanked Settings down to the console every
        // time a log line arrived.
        if (::screenSettings.isInitialized && screenSettings.visibility == View.VISIBLE) {
            consoleScroll.post {
                val nearBottom = consoleScroll.scrollY + consoleScroll.height >=
                    consoleOut.height - dp(24)
                if (nearBottom) {
                    consoleScroll.scrollTo(
                        0,
                        (consoleOut.height - consoleScroll.height).coerceAtLeast(0),
                    )
                }
            }
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    /** Tools card entry point used by android:onClick in activity_main.xml. */
    fun openLocalLlm(@Suppress("UNUSED_PARAMETER") view: View) {
        startActivity(Intent(this, LocalLlmActivity::class.java))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ---------- scheduled tasks ----------

    private fun refreshTasks() {
        val tasks = TaskStore.list(this)
        tasksContainer.removeAllViews()
        tasksEmpty.visibility = if (tasks.isEmpty()) View.VISIBLE else View.GONE
        tasks.forEach { tasksContainer.addView(taskCard(it)) }
    }

    private fun taskCard(task: ScheduledTask): View {
        val card = com.google.android.material.card.MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
            radius = dp(8).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(getColor(R.color.lenswright_panel))
            strokeColor = getColor(R.color.lenswright_border)
            strokeWidth = dp(1)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val title = TextView(this).apply {
            text = task.name
            textSize = 15f
            setTextColor(getColor(R.color.lenswright_text))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val detail = TextView(this).apply {
            text = buildString {
                append(TaskSchedule.describe(task))
                if (task.kind == TaskKind.IMAGE || task.kind == TaskKind.SPEAK) {
                    if (task.prompt.isNotBlank()) {
                        append(" · \"")
                        append(task.prompt.take(60))
                        append("\"")
                    }
                } else {
                    append(" · ")
                    append(task.folderLabel.ifBlank { "folder" })
                }
                append(" · ")
                append(task.modelId)
                if (task.kind == TaskKind.TRANSCRIBE || task.kind == TaskKind.OCR) {
                    append(" · ")
                    append(langName(task.language))
                }
                if (task.deleteSource) append(" · deletes source")
                if (task.runCount > 0) {
                    append("\nlast run: ")
                    append(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(task.lastRun)))
                    if (task.lastResult.isNotBlank()) append(" — ${task.lastResult}")
                }
            }
            textSize = 12f
            setTextColor(getColor(R.color.lenswright_muted))
        }
        val enabled = androidx.appcompat.widget.SwitchCompat(this).apply {
            text = "Enabled"
            isChecked = task.enabled
            setOnCheckedChangeListener { _, checked ->
                val updated = task.copy(enabled = checked)
                TaskStore.save(this@MainActivity, updated)
                if (checked) {
                    TaskScheduler.schedule(this@MainActivity, updated)
                } else {
                    TaskScheduler.cancel(this@MainActivity, updated.id)
                }
            }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        val run = MaterialButton(this).apply {
            text = "Run now"
            isAllCaps = false
            setOnClickListener {
                TaskScheduler.runNow(this@MainActivity, task)
                toast("Queued: ${task.name}")
            }
        }
        val delete = MaterialButton(this).apply {
            text = "Delete"
            isAllCaps = false
            setOnClickListener {
                androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Delete task?")
                    .setMessage(task.name)
                    .setPositiveButton("Delete") { _, _ ->
                        TaskScheduler.cancel(this@MainActivity, task.id)
                        TaskStore.delete(this@MainActivity, task.id)
                        refreshTasks()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        row.addView(run)
        row.addView(delete)
        box.addView(title)
        box.addView(detail)
        box.addView(enabled)
        box.addView(row)
        card.addView(box)
        return card
    }

    private fun showEndpointDialog(onSaved: () -> Unit, onRendered: () -> Unit) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
        }
        val name = EditText(this).apply { hint = "Profile name"; textSize = 12f }
        val url = EditText(this).apply {
            hint = "http://your-pc:8101"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            textSize = 12f
        }
        box.addView(name)
        box.addView(url)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Add endpoint profile")
            .setView(box)
            .setPositiveButton("Add") { _, _ ->
                val profile = EndpointProfile(
                    name = name.text.toString().trim(),
                    baseUrl = url.text.toString().trim(),
                    isDefault = endpointProfiles.isEmpty(),
                )
                if (!profile.isValid()) {
                    toast("Enter a name and an http(s) URL")
                    return@setPositiveButton
                }
                endpointProfiles = EndpointProfiles.upsert(endpointProfiles, profile)
                AppConfig.activeEndpointId = profile.id
                onSaved()
                onRendered()
                ConsoleLogger.log(
                    ConsoleLogger.Level.SUCCESS, "endpoint", "added ${profile.name}")
                toast("Saved ${profile.name}")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAddTaskDialog() {
        val pad = dp(16)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, dp(8))
        }
        fun label(text: String) = TextView(this).apply {
            this.text = text
            textSize = 11f
            setTextColor(getColor(R.color.lenswright_muted))
            setPadding(0, dp(8), 0, dp(2))
        }

        val name = EditText(this).apply {
            hint = "Task name"
            setText("Scheduled task")
        }
        val kind = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                TaskKind.all.map { TaskKind.label(it) },
            )
        }
        var folderUri: String? = null
        val folderLabel = TextView(this).apply {
            text = "No folder selected"
            setTextColor(getColor(R.color.lenswright_muted))
            textSize = 12f
        }
        val pickFolder = MaterialButton(this).apply {
            text = "Choose input folder"
            isAllCaps = false
            setOnClickListener {
                onFolderPicked = { uri ->
                    folderUri = uri.toString()
                    val label = androidx.documentfile.provider.DocumentFile
                        .fromTreeUri(this@MainActivity, uri)?.name
                    folderLabel.text = label ?: uri.lastPathSegment ?: uri.toString()
                }
                pickTaskFolder.launch(null)
            }
        }
        val scheduleTypes = arrayOf("Every N minutes", "Daily at time")
        val schedule = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                scheduleTypes,
            )
        }
        val interval = EditText(this).apply {
            hint = "Minutes (min 15)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("60")
        }
        var hour = 2
        var minute = 0
        val timeLabel = TextView(this).apply {
            text = "02:00"
            setTextColor(getColor(R.color.lenswright_muted))
        }
        val pickTime = MaterialButton(this).apply {
            text = "Pick time"
            isAllCaps = false
            setOnClickListener {
                android.app.TimePickerDialog(this@MainActivity, { _, h, m ->
                    hour = h
                    minute = m
                    timeLabel.text = "%02d:%02d".format(h, m)
                }, hour, minute, true).show()
            }
        }
        fun showScheduleFields(daily: Boolean) {
            interval.visibility = if (daily) View.GONE else View.VISIBLE
            pickTime.visibility = if (daily) View.VISIBLE else View.GONE
            timeLabel.visibility = if (daily) View.VISIBLE else View.GONE
        }
        schedule.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) = showScheduleFields(position == 1)

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        showScheduleFields(daily = false)

        val prompt = EditText(this).apply {
            hint = "Prompt: what should the image show?"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
        }
        val negative = EditText(this).apply {
            hint = "Negative prompt"
            setText("blurry, low quality, distorted, watermark")
        }
        var styleTags = ""
        val styleButton = MaterialButton(this).apply {
            text = "Style tags: none"
            isAllCaps = false
            setOnClickListener {
                val items = resources.getStringArray(R.array.style_colors) +
                    resources.getStringArray(R.array.style_styles) +
                    resources.getStringArray(R.array.style_adjectives)
                val checked = BooleanArray(items.size) { index ->
                    styleTags.split(',').map { it.trim() }.contains(items[index])
                }
                androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Style tags")
                    .setMultiChoiceItems(items, checked) { _, which, isChecked ->
                        checked[which] = isChecked
                    }
                    .setPositiveButton("Apply") { _, _ ->
                        styleTags = items.filterIndexed { index, _ -> checked[index] }
                            .joinToString(", ")
                        text = if (styleTags.isBlank()) "Style tags: none"
                        else "Style tags: ${styleTags.take(48)}"
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        val sizes = listOf(
            "Square 512 x 512" to (512 to 512),
            "Portrait 512 x 768" to (512 to 768),
            "Landscape 768 x 512" to (768 to 512),
            "Landscape 640 x 480" to (640 to 480),
            "Portrait 480 x 640" to (480 to 640),
        )
        val size = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                sizes.map { it.first },
            )
        }
        val steps = EditText(this).apply {
            hint = "Steps"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("6")
        }
        val guidance = EditText(this).apply {
            hint = "CFG: 1.0 for LCM, 7 for SD 1.5"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText("1.0")
        }
        val seed = EditText(this).apply {
            hint = "Seed"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("42")
        }
        val model = android.widget.Spinner(this)
        val modelLabel = label("Model")
        var modelIds = emptyList<String>()
        val modelHint = TextView(this).apply {
            setTextColor(getColor(R.color.lenswright_red))
            textSize = 11f
            visibility = View.GONE
        }
        val instruction = EditText(this).apply {
            hint = "Instruction (OCR/caption prompt)"
        }
        val languages = arrayOf("sk", "cs", "en", "auto", "de", "pl", "uk", "hu")
        val language = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                languages,
            )
        }
        val deleteSource = android.widget.CheckBox(this).apply {
            text = "Delete source after a successful run"
            isChecked = false
        }
        val labels = mutableMapOf<String, TextView>()

        fun refreshForKind() {
            val selectedKind = TaskKind.all[kind.selectedItemPosition]
            val modelKind = TaskKind.modelKind(selectedKind)
            val needsModel = TaskKind.needsModel(selectedKind)
            val assets = downloader.allAssets()
                .filter { it.kind == modelKind && downloader.isReady(it.id) }
            modelIds = assets.map { it.id }
            model.adapter = android.widget.ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                assets.map { "${it.label} (${it.sizeMb} MB)" },
            )
            model.visibility = if (needsModel) View.VISIBLE else View.GONE
            modelLabel.visibility = if (needsModel) View.VISIBLE else View.GONE
            modelHint.visibility =
                if (needsModel && assets.isEmpty()) View.VISIBLE else View.GONE
            modelHint.text = "No ${ModelCatalog.kindLabel(modelKind).lowercase()} model installed. " +
                "Install one in Models first."
            val needsFolder = TaskKind.needsFolder(selectedKind)
            pickFolder.visibility = if (needsFolder) View.VISIBLE else View.GONE
            folderLabel.visibility = if (needsFolder) View.VISIBLE else View.GONE
            val usesPrompt = selectedKind in setOf(
                TaskKind.IMAGE, TaskKind.EDIT, TaskKind.SPEAK)
            val usesDiffusion = selectedKind in setOf(TaskKind.IMAGE, TaskKind.EDIT)
            prompt.visibility = if (usesPrompt) View.VISIBLE else View.GONE
            labels["prompt"]?.visibility = prompt.visibility
            labels["prompt"]?.text =
                if (selectedKind == TaskKind.SPEAK) "Text to speak" else "Prompt"
            listOf(negative, styleButton, size, steps, guidance, seed).forEach {
                it.visibility = if (usesDiffusion) View.VISIBLE else View.GONE
            }
            labels["negative"]?.visibility =
                if (usesDiffusion) View.VISIBLE else View.GONE
            instruction.visibility =
                if (selectedKind == TaskKind.OCR || selectedKind == TaskKind.CAPTION) View.VISIBLE
                else View.GONE
            language.visibility =
                if (selectedKind == TaskKind.TRANSCRIBE || selectedKind == TaskKind.OCR ||
                    selectedKind == TaskKind.SPEAK
                ) View.VISIBLE else View.GONE
            deleteSource.visibility = if (needsFolder) View.VISIBLE else View.GONE
        }
        kind.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) = refreshForKind()

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }

        box.addView(name)
        box.addView(label("Task type"))
        box.addView(kind)
        box.addView(pickFolder)
        box.addView(folderLabel)
        box.addView(label("Schedule"))
        box.addView(schedule)
        box.addView(interval)
        box.addView(pickTime)
        box.addView(timeLabel)
        labels["prompt"] = label("Prompt")
        box.addView(labels["prompt"])
        box.addView(prompt)
        labels["negative"] = label("Negative prompt")
        box.addView(labels["negative"])
        box.addView(negative)
        box.addView(styleButton)
        box.addView(label("Size"))
        box.addView(size)
        box.addView(label("Steps / CFG / seed"))
        box.addView(steps)
        box.addView(guidance)
        box.addView(seed)
        box.addView(modelLabel)
        box.addView(model)
        box.addView(modelHint)
        box.addView(instruction)
        box.addView(label("Language"))
        box.addView(language)
        box.addView(deleteSource)
        refreshForKind()

        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Add scheduled task")
            .setView(androidx.core.widget.NestedScrollView(this).apply { addView(box) })
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnDismissListener { onFolderPicked = null }
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val taskName = name.text.toString().trim().ifBlank { "Task" }
                val selectedKind = TaskKind.all[kind.selectedItemPosition]
                val uri = folderUri
                if (TaskKind.needsFolder(selectedKind) && uri.isNullOrBlank()) {
                    toast("Choose an input folder first")
                    return@setOnClickListener
                }
                val needsModel = TaskKind.needsModel(selectedKind)
                val modelId = if (needsModel) {
                    modelIds.getOrNull(model.selectedItemPosition)
                } else {
                    "system-tts"
                }
                if (needsModel && modelId == null) {
                    toast("Install a model for ${TaskKind.label(selectedKind)} first")
                    return@setOnClickListener
                }
                if (selectedKind in setOf(TaskKind.IMAGE, TaskKind.EDIT, TaskKind.SPEAK) &&
                    prompt.text.toString().trim().isEmpty()
                ) {
                    toast(
                        if (selectedKind == TaskKind.SPEAK) "Enter the text to speak"
                        else "Enter an image prompt")
                    return@setOnClickListener
                }
                val daily = schedule.selectedItemPosition == 1
                val (width, height) = sizes.getOrElse(size.selectedItemPosition) { sizes[0] }.second
                val resolvedModelId = modelId ?: "system-tts"
                val isOnnxImage = downloader.findAsset(resolvedModelId)
                    ?.engine?.contains("onnxruntime", ignoreCase = true) == true
                val task = ScheduledTask(
                    id = TaskStore.newId(),
                    name = taskName,
                    folderUri = uri.orEmpty(),
                    folderLabel = folderLabel.text.toString(),
                    scheduleType = if (daily) "daily" else "interval",
                    intervalMinutes = TaskSchedule.clampInterval(
                        interval.text.toString().toIntOrNull() ?: 60
                    ),
                    dailyHour = hour,
                    dailyMinute = minute,
                    modelId = resolvedModelId,
                    language = languages.getOrElse(language.selectedItemPosition) { "sk" },
                    deleteSource = deleteSource.isChecked,
                    enabled = true,
                    kind = selectedKind,
                    prompt = prompt.text.toString().trim(),
                    negativePrompt = negative.text.toString().trim(),
                    styleTags = styleTags,
                    width = width,
                    height = height,
                    steps = (steps.text.toString().toIntOrNull() ?: 6)
                        .coerceIn(1, 50),
                    guidance = if (isOnnxImage) 1.0f else
                        (guidance.text.toString().toFloatOrNull() ?: 1.0f).coerceIn(1.0f, 20.0f),
                    seed = (seed.text.toString().toLongOrNull() ?: 42L).coerceAtLeast(0L),
                    instruction = instruction.text.toString().trim(),
                )
                TaskStore.save(this, task)
                TaskScheduler.schedule(this, task)
                requestNotificationPermission()
                dialog.dismiss()
                refreshTasks()
                toast("Task saved")
            }
        }
        dialog.show()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2002)
        }
    }

    private fun fmtBytes(b: Long): String = when {
        b <= 0 -> "?"
        b >= 1_000_000_000 -> "%.2f GB".format(b / 1e9)
        b >= 1_000_000 -> "%.1f MB".format(b / 1e6)
        else -> "%.0f KB".format(b / 1e3)
    }

    private fun httpGet(url: String): String? {
        val started = System.currentTimeMillis()
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 1500
            conn.readTimeout = 1500
            conn.requestMethod = "GET"
            if (AppConfig.authToken.isNotBlank()) {
                conn.setRequestProperty("Authorization", "Bearer ${AppConfig.authToken}")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }
            conn.disconnect()
            httpLog("GET", url, started, code = code, bytes = body?.length)
            if (code in 200..299) body else null
        } catch (e: Exception) {
            httpLog("GET", url, started, error = e.message)
            null
        }
    }
}

