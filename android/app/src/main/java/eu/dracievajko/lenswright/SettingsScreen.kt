package eu.dracievajko.lenswright

import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.core.view.ViewCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import java.net.URL
import java.security.SecureRandom

/**
 * The settings page. Every row shows its current value and is saved the moment
 * the user confirms it, so there is no page-wide "unsaved" state to lose.
 */
class SettingsScreen(
    private val activity: AppCompatActivity,
    private val host: LinearLayout,
    private val listener: Listener,
) {
    interface Listener {
        fun onConnectionChanged()
        fun onAccelerationChanged()
        fun onBatteryClicked()
        fun batteryUnrestricted(): Boolean
        fun ensureNotificationPermission()
        fun confirmDeleteOutputs()
        fun confirmDeleteModels()
        fun storageSummary(): Pair<String, String>
    }

    private val prefs = AppConfig.prefs(activity)
    private val main = Handler(Looper.getMainLooper())
    private var section: LinearLayout = host
    @Volatile private var pcState: String? = null
    private val updates = UpdateFlow(activity) { render() }

    private fun s(@StringRes id: Int, vararg args: Any): String = activity.getString(id, *args)

    fun render() {
        if (activity.isDestroyed) return
        host.removeAllViews()

        section(R.string.set_appearance)
        choice(R.string.set_theme, Appearance.themes,
            listOf(s(R.string.theme_system), s(R.string.theme_light), s(R.string.theme_dark)),
            prefs.getString(Appearance.KEY_THEME, "system") ?: "system") { value ->
            save(Appearance.KEY_THEME, value)
            AppCompatDelegate.setDefaultNightMode(Appearance.nightMode(value))
        }
        val locale = AppCompatDelegate.getApplicationLocales().get(0)?.language.orEmpty()
        choice(R.string.label_language, Appearance.languages,
            // Languages are named in their own language, so anybody can find the way back.
            Appearance.languageNames.values.map { it.ifEmpty { s(R.string.language_system) } },
            locale.takeIf { it in Appearance.languages } ?: "") { value ->
            AppCompatDelegate.setApplicationLocales(
                if (value.isEmpty()) LocaleListCompat.getEmptyLocaleList()
                else LocaleListCompat.forLanguageTags(value))
        }

        section(R.string.set_phone_server)
        val modes = ServerMode.entries
        choice(R.string.label_server_lifecycle, modes.map { it.key }, modes.map { s(it.labelRes) },
            ServerMode.fromKey(prefs.getString(ServerMode.KEY, null)).key) { value ->
            save(ServerMode.KEY, value)
            render()
        }
        row(R.string.set_access_token, accessSummary()) { editAccessToken() }
        row(R.string.set_allowed_sites,
            AppConfig.corsOrigins.ifBlank { s(R.string.set_allowed_sites_none) }) { editAllowedSites() }
        toggle(R.string.label_wifi_lock, s(R.string.set_wifi_lock_hint), prefs.getBoolean("wifi_lock", false)) { on ->
            prefs.edit().putBoolean("wifi_lock", on).apply()
            DiffusionService.applyWifiLock(activity)
        }
        row(R.string.set_battery, s(
            if (listener.batteryUnrestricted()) R.string.set_battery_ok else R.string.set_battery_limited,
        ) + vendorHint()) { listener.onBatteryClicked() }

        section(R.string.set_pc)
        choice(R.string.set_connection_mode, listOf("local", "auto", "remote"),
            listOf(s(R.string.mode_local), s(R.string.mode_auto), s(R.string.mode_remote)),
            AppConfig.connectionMode) { value ->
            save(AppConfig.KEY_CONNECTION_MODE, value)
            AppConfig.connectionMode = value
            connectionChanged()
            if (value != "local" && AppConfig.activeBaseUrl().isBlank()) editPc(null)
        }
        val profiles = EndpointProfiles.decode(AppConfig.endpointProfilesJson)
        val active = EndpointProfiles.active(profiles, AppConfig.activeEndpointId)
        row(R.string.set_pc_address,
            active?.let { "${it.name} · ${it.normalizedUrl()}" } ?: s(R.string.set_pc_none)) {
            if (profiles.isEmpty()) editPc(null) else choosePc(profiles, active)
        }
        if (active != null) {
            row(R.string.set_pc_token, s(
                if (AppConfig.pcToken.isBlank()) R.string.set_pc_token_none else R.string.set_saved_secret,
            )) {
                editText(R.string.set_pc_token, AppConfig.pcToken, s(R.string.set_pc_token_help), secret = true) {
                    AppConfig.savePcToken(prefs, it); connectionChanged(); null
                }
            }
            row(R.string.set_pc_test, pcState ?: s(R.string.set_pc_test_hint)) { testPc() }
        }

        section(R.string.set_cleanup_text)
        val providers = LlmProvider.entries
        choice(R.string.set_provider, providers.map { it.key },
            listOf(s(R.string.provider_none), "OpenAI", "Mistral", s(R.string.provider_custom)),
            AppConfig.llmProvider, s(R.string.set_provider_hint)) { value ->
            save(AppConfig.KEY_LLM_PROVIDER, value)
            AppConfig.llmProvider = value
            render()
        }
        val provider = LlmProvider.fromKey(AppConfig.llmProvider)
        if (provider != LlmProvider.NONE) {
            row(R.string.set_provider_url,
                AppConfig.llmBaseUrl.ifBlank { provider.defaultBaseUrl }.ifBlank { s(R.string.set_required) }) {
                editText(R.string.set_provider_url, AppConfig.llmBaseUrl, s(R.string.set_provider_url_help),
                    type = InputType.TYPE_TEXT_VARIATION_URI) { value ->
                    if (value.isNotBlank() && !isHttpUrl(value)) s(R.string.error_url)
                    else { save(AppConfig.KEY_LLM_BASE_URL, value); AppConfig.llmBaseUrl = value; null }
                }
            }
            row(R.string.set_provider_key, s(
                if (AppConfig.llmApiKey.isBlank()) R.string.set_provider_key_none else R.string.set_saved_secret)) {
                editText(R.string.set_provider_key, AppConfig.llmApiKey, s(R.string.set_provider_key_help), secret = true) {
                    save(AppConfig.KEY_LLM_API_KEY, it); AppConfig.llmApiKey = it; null
                }
            }
            row(R.string.set_provider_model, AppConfig.llmModel.ifBlank { s(R.string.set_required) }) {
                editText(R.string.set_provider_model, AppConfig.llmModel, s(R.string.set_provider_model_help)) {
                    save(AppConfig.KEY_LLM_MODEL, it); AppConfig.llmModel = it; null
                }
            }
            row(R.string.set_context, s(R.string.tokens_count, AppConfig.llmMaxContextTokens)) {
                editNumber(R.string.set_context, AppConfig.llmMaxContextTokens, 1024..1_000_000) {
                    prefs.edit().putInt(AppConfig.KEY_LLM_CONTEXT, it).apply()
                    AppConfig.llmMaxContextTokens = it
                }
            }
            row(R.string.set_reserve, s(R.string.tokens_count, AppConfig.llmOutputReserve)) {
                editNumber(R.string.set_reserve, AppConfig.llmOutputReserve, 64..32_000) {
                    prefs.edit().putInt(AppConfig.KEY_LLM_RESERVE, it).apply()
                    AppConfig.llmOutputReserve = it
                }
            }
        }

        section(R.string.set_models)
        choice(R.string.set_acceleration, listOf("auto", "cpu", "gpu"),
            listOf(s(R.string.accel_auto), s(R.string.accel_cpu), s(R.string.accel_gpu)),
            AppConfig.acceleration) { value ->
            save(AppConfig.KEY_ACCELERATION, value)
            AppConfig.acceleration = value
            listener.onAccelerationChanged()
            render()
        }
        row(R.string.set_hf_token, s(
            if (AppConfig.hfToken.isBlank()) R.string.set_hf_token_none else R.string.set_saved_secret)) {
            editText(R.string.set_hf_token, AppConfig.hfToken, s(R.string.set_hf_token_help), secret = true) {
                save(AppConfig.KEY_HF_TOKEN, it); AppConfig.hfToken = it; null
            }
        }

        section(R.string.set_updates)
        row(R.string.update_check, updates.summary()) { updates.onRowClicked() }
        toggle(R.string.update_auto, s(R.string.update_auto_hint),
            prefs.getBoolean(AppUpdate.KEY_AUTO_CHECK, false)) { on ->
            prefs.edit().putBoolean(AppUpdate.KEY_AUTO_CHECK, on).apply()
            UpdateWorker.apply(activity, on)
            if (on) listener.ensureNotificationPermission()
        }

        section(R.string.set_storage)
        val (outputs, models) = listener.storageSummary()
        row(R.string.set_delete_outputs, outputs, danger = true) { listener.confirmDeleteOutputs() }
        row(R.string.set_delete_models, models, danger = true) { listener.confirmDeleteModels() }
    }

    /** Leave the page: stop a running download. */
    fun dispose() = updates.dispose()

    // ---------------------------------------------------------------- rows

    private fun section(@StringRes title: Int) {
        val inflater = LayoutInflater.from(activity)
        val label = inflater.inflate(R.layout.item_setting_header, host, false) as TextView
        label.setText(title)
        ViewCompat.setAccessibilityHeading(label, true)
        host.addView(label)
        val card = inflater.inflate(R.layout.item_setting_card, host, false) as ViewGroup
        host.addView(card)
        section = card.findViewById(R.id.settingRows)
    }

    private fun newRow(@StringRes title: Int, summary: String): View {
        if (section.childCount > 0) {
            LayoutInflater.from(activity).inflate(R.layout.item_setting_divider, section)
        }
        val row = LayoutInflater.from(activity).inflate(R.layout.item_setting, section, false)
        row.findViewById<TextView>(R.id.settingTitle).setText(title)
        row.findViewById<TextView>(R.id.settingSummary).text = summary
        section.addView(row)
        return row
    }

    private fun row(@StringRes title: Int, summary: String, danger: Boolean = false, onClick: () -> Unit) {
        val row = newRow(title, summary)
        if (danger) {
            row.findViewById<TextView>(R.id.settingTitle).setTextColor(activity.getColor(R.color.lenswright_red_ink))
        }
        row.setOnClickListener { onClick() }
    }

    private fun choice(
        @StringRes title: Int,
        values: List<String>,
        labels: List<String>,
        current: String,
        hint: String? = null,
        onPick: (String) -> Unit,
    ) {
        val index = values.indexOf(current).coerceAtLeast(0)
        row(title, labels[index] + (hint?.let { "\n$it" } ?: "")) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setSingleChoiceItems(labels.toTypedArray(), index) { dialog, which ->
                    dialog.dismiss()
                    if (which != index) {
                        ConsoleLogger.log(ConsoleLogger.Level.BTN, "setting", "${values[which].ifEmpty { "system" }}")
                        onPick(values[which])
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    /** The whole row toggles, and TalkBack reads it as one switch. */
    private fun toggle(@StringRes title: Int, summary: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        val row = newRow(title, summary)
        val switch = row.findViewById<MaterialSwitch>(R.id.settingSwitch)
        switch.visibility = View.VISIBLE
        switch.isChecked = checked
        ViewCompat.setAccessibilityDelegate(row, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat,
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Switch::class.java.name
                info.isCheckable = true
                info.isChecked = switch.isChecked
            }
        })
        row.setOnClickListener {
            switch.isChecked = !switch.isChecked
            onChange(switch.isChecked)
        }
    }

    // ------------------------------------------------------------- dialogs

    /** [onSave] returns an error to show, or null when the value was stored. */
    private fun editText(
        @StringRes title: Int,
        value: String,
        help: String,
        secret: Boolean = false,
        type: Int = 0,
        neutral: Pair<Int, () -> String>? = null,
        onSave: (String) -> String?,
    ) {
        val layout = TextInputLayout(activity).apply {
            hint = s(title)
            helperText = help
            if (secret) endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val edit = TextInputEditText(layout.context).apply {
            inputType = if (type == InputType.TYPE_CLASS_NUMBER) type
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                    (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else type)
            // Secrets must not end up in a keyboard's learned words or an autofill store.
            if (secret) {
                imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
            setText(value)
            setSelection(text?.length ?: 0)
        }
        layout.addView(edit)
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setView(padded(layout))
            .setPositiveButton(R.string.action_save, null)
            .setNegativeButton(R.string.action_cancel, null)
            .apply { neutral?.let { setNeutralButton(it.first, null) } }
            .create()
        dialog.setOnShowListener {
            neutral?.let { (_, produce) ->
                dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    edit.setText(produce())
                    edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                        InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                }
            }
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val error = onSave(edit.text.toString().trim())
                if (error == null) { dialog.dismiss(); render() } else layout.error = error
            }
        }
        dialog.show()
    }

    private fun editNumber(@StringRes title: Int, value: Int, range: IntRange, onSave: (Int) -> Unit) =
        editText(title, value.toString(), s(R.string.number_range, range.first, range.last),
            type = InputType.TYPE_CLASS_NUMBER) { text ->
            val number = text.toIntOrNull()
            if (number == null || number !in range) s(R.string.number_range, range.first, range.last)
            else { onSave(number); null }
        }

    private fun padded(view: View): View = FrameLayout(activity).apply {
        val d = resources.displayMetrics.density
        setPadding((24 * d).toInt(), (12 * d).toInt(), (24 * d).toInt(), 0)
        addView(view)
    }

    // -------------------------------------------------------- phone server

    private fun accessSummary(): String {
        if (AppConfig.authToken.isBlank()) return s(R.string.access_private)
        val address = lanAddress() ?: return s(R.string.access_lan_no_wifi)
        return s(R.string.access_lan, "http://$address:8101")
    }

    private fun editAccessToken() = editText(
        R.string.set_access_token, AppConfig.authToken, s(R.string.set_access_token_help),
        secret = true, neutral = R.string.action_generate to { AccessToken.generate() },
    ) { value ->
        if (value.isNotEmpty() && !AccessToken.isAcceptable(value)) {
            s(R.string.error_token_short, AppConfig.MIN_TOKEN_LENGTH)
        } else {
            save(AppConfig.KEY_AUTH_TOKEN, value)
            AppConfig.authToken = value
            // The address the server listens on depends on the token.
            DiffusionService.restartIfRunning(activity)
            null
        }
    }

    private fun editAllowedSites() = editText(
        R.string.set_allowed_sites, AppConfig.corsOrigins, s(R.string.set_allowed_sites_help),
        type = InputType.TYPE_TEXT_VARIATION_URI,
    ) { value ->
        val origins = CorsPolicy.parse(value)
        if (origins.any { it != "*" && !isOrigin(it) }) s(R.string.error_origin)
        else {
            val clean = origins.joinToString(", ")
            save(AppConfig.KEY_CORS, clean)
            AppConfig.corsOrigins = clean
            null
        }
    }

    /** Some vendors stop background apps in spite of Android's own exemption. */
    private fun vendorHint(): String {
        val maker = Build.MANUFACTURER.lowercase()
        return if (listOf("xiaomi", "redmi", "poco", "huawei", "honor", "oppo", "vivo", "realme", "oneplus")
                .any { maker.contains(it) }) "\n" + s(R.string.set_battery_vendor) else ""
    }

    // ------------------------------------------------------------------ PC

    private fun choosePc(profiles: List<EndpointProfile>, active: EndpointProfile?) {
        val labels = profiles.map { "${it.name}\n${it.normalizedUrl()}" }.toTypedArray()
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.set_pc_address)
            .setSingleChoiceItems(labels, profiles.indexOf(active)) { dialog, which ->
                dialog.dismiss()
                AppConfig.selectProfile(prefs, profiles[which].id)
                connectionChanged()
            }
            .setPositiveButton(R.string.btn_add) { _, _ -> editPc(null) }
            .setNeutralButton(R.string.btn_delete) { _, _ -> active?.let { confirmDeletePc(it) } }
            .setNegativeButton(R.string.action_edit) { _, _ -> active?.let { editPc(it) } }
            .show()
    }

    private fun confirmDeletePc(profile: EndpointProfile) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(s(R.string.pc_delete_title, profile.name))
            .setMessage(R.string.pc_delete_message)
            .setPositiveButton(R.string.btn_delete) { _, _ ->
                AppConfig.removeProfile(prefs, profile.id)
                connectionChanged()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun editPc(existing: EndpointProfile?) {
        val name = field(R.string.pc_name, existing?.name ?: s(R.string.pc_default_name), InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val url = field(R.string.set_pc_address, existing?.normalizedUrl() ?: "http://", InputType.TYPE_TEXT_VARIATION_URI)
        url.helperText = s(R.string.pc_address_help)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(name)
            addView(url)
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(if (existing == null) R.string.pc_add else R.string.pc_edit)
            .setView(padded(box))
            .setPositiveButton(R.string.action_save, null)
            .setNegativeButton(R.string.action_cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val profile = (existing ?: EndpointProfile(name = "", baseUrl = "")).copy(
                    name = name.editText?.text.toString().trim(),
                    baseUrl = normalizePcUrl(url.editText?.text.toString()),
                )
                name.error = if (profile.name.isBlank()) s(R.string.set_required) else null
                url.error = if (!isHttpUrl(profile.baseUrl)) s(R.string.error_url) else null
                if (profile.isValid() && isHttpUrl(profile.baseUrl)) {
                    AppConfig.saveProfile(prefs, profile)
                    dialog.dismiss()
                    connectionChanged()
                }
            }
        }
        dialog.show()
    }

    private fun field(@StringRes label: Int, value: String, type: Int) = TextInputLayout(activity).apply {
        hint = s(label)
        addView(TextInputEditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or type
            setText(value)
        })
    }

    private fun connectionChanged() {
        pcState = null
        listener.onConnectionChanged()
        render()
    }

    private fun testPc() {
        val base = AppConfig.activeBaseUrl()
        pcState = s(R.string.pc_testing)
        render()
        Thread {
            val result = PcProbe.check(base)
            main.post {
                if (AppConfig.activeBaseUrl() != base) return@post
                pcState = when (result) {
                    PcProbe.Result.OK -> s(R.string.pc_ok)
                    PcProbe.Result.UNAUTHORIZED -> s(R.string.pc_unauthorized)
                    PcProbe.Result.NOT_LENSWRIGHT -> s(R.string.pc_not_lenswright)
                    PcProbe.Result.UNREACHABLE -> s(R.string.pc_unreachable)
                }
                render()
            }
        }.start()
    }

    private fun save(key: String, value: String) = prefs.edit().putString(key, value).apply()

    companion object {
        fun isHttpUrl(value: String): Boolean {
            val uri = runCatching { URI(value.trim()) }.getOrNull() ?: return false
            return uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null
        }

        /** Scheme, host and port only. */
        fun isOrigin(value: String): Boolean =
            isHttpUrl(value) && URI(value).let { it.rawPath.isNullOrEmpty() && it.rawQuery == null && it.rawFragment == null }

        /** People type "192.168.1.10": add what they left out. */
        fun normalizePcUrl(raw: String): String {
            var url = raw.trim().trimEnd('/')
            if (url.isEmpty() || url == "http:" || url == "https:") return ""
            if (!url.contains("://")) url = "http://$url"
            val uri = runCatching { URI(url) }.getOrNull() ?: return url
            val bare = uri.port == -1 && uri.scheme == "http" && uri.rawPath.isNullOrEmpty()
            return if (bare) "$url:8101" else url
        }

        fun lanAddress(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .sortedByDescending { it.name.startsWith("wlan") }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }?.hostAddress
        }.getOrNull()
    }
}

object AccessToken {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"

    /** 24 characters without look-alikes, about 139 bits. */
    fun generate(): String {
        val random = SecureRandom()
        return String(CharArray(24) { ALPHABET[random.nextInt(ALPHABET.length)] })
    }

    /** Printable ASCII only: the value travels in an HTTP header. */
    fun isAcceptable(token: String): Boolean =
        token.length >= AppConfig.MIN_TOKEN_LENGTH && token.all { it in '!'..'~' }
}

/** Asks a PC whether it is a Lenswright server and accepts the saved token. Blocking. */
object PcProbe {
    enum class Result { OK, UNAUTHORIZED, NOT_LENSWRIGHT, UNREACHABLE }

    fun check(base: String): Result {
        val health = get("$base/healthz", "") ?: return Result.UNREACHABLE
        if (health != 200) return Result.NOT_LENSWRIGHT
        return when (get("$base/v1/models", AppConfig.tokenFor(base))) {
            200 -> Result.OK
            401, 403 -> Result.UNAUTHORIZED
            null -> Result.UNREACHABLE
            else -> Result.NOT_LENSWRIGHT
        }
    }

    private fun get(url: String, token: String): Int? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 4000
        conn.readTimeout = 8000
        conn.instanceFollowRedirects = false
        if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
        try { conn.responseCode } finally { conn.disconnect() }
    } catch (_: Exception) {
        null
    }
}

/** State of the update row: check, notes, download, checks, Android's installer. */
class UpdateFlow(private val activity: AppCompatActivity, private val changed: () -> Unit) {
    private sealed interface State {
        object Idle : State
        object Checking : State
        object UpToDate : State
        class Available(val release: AppRelease) : State
        class Downloading(val release: AppRelease, val percent: Int) : State
        class Ready(val release: AppRelease, val apk: java.io.File) : State
        class Failed(val message: String) : State
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var stopped = false
    private var state: State = State.Idle
        set(value) { field = value; if (!activity.isDestroyed) changed() }

    private fun s(@StringRes id: Int, vararg args: Any) = activity.getString(id, *args)

    fun summary(): String {
        val installed = s(R.string.update_installed, BuildConfig.VERSION_NAME)
        return when (val now = state) {
            State.Idle -> installed
            State.Checking -> s(R.string.update_checking)
            State.UpToDate -> installed + "\n" + s(R.string.update_none)
            is State.Available -> installed + "\n" + s(R.string.update_available_title, now.release.version)
            is State.Downloading -> s(R.string.update_downloading, now.percent)
            is State.Ready -> s(R.string.update_ready, now.release.version)
            is State.Failed -> now.message
        }
    }

    fun onRowClicked() {
        when (val now = state) {
            State.Idle, State.UpToDate, is State.Failed -> check()
            is State.Available -> showNotes(now.release)
            is State.Ready -> install(now)
            is State.Downloading -> MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.update_stop_title)
                .setPositiveButton(R.string.update_stop) { _, _ -> stopped = true }
                .setNegativeButton(R.string.update_continue, null)
                .show()
            State.Checking -> Unit
        }
    }

    fun dispose() { stopped = true }

    private fun check() {
        state = State.Checking
        Thread {
            val next = try {
                val release = AppUpdate.fetchLatest()
                if (release != null && AppUpdate.isNewer(release.version, BuildConfig.VERSION_NAME)) State.Available(release)
                else State.UpToDate
            } catch (e: Exception) {
                ConsoleLogger.log(ConsoleLogger.Level.WARN, "update", "check failed: ${e.message}")
                State.Failed(s(R.string.update_failed_network))
            }
            main.post {
                state = next
                if (next is State.Available && !activity.isDestroyed) showNotes(next.release)
            }
        }.start()
    }

    private fun showNotes(release: AppRelease) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(s(R.string.update_available_title, release.version))
            .setMessage(s(R.string.update_size, (release.sizeBytes / 1_000_000).toInt()) + "\n\n" +
                release.notes.ifBlank { s(R.string.update_no_notes) })
            .setPositiveButton(R.string.update_download) { _, _ -> download(release) }
            .setNegativeButton(R.string.action_later, null)
            .show()
    }

    private fun download(release: AppRelease) {
        stopped = false
        state = State.Downloading(release, 0)
        Thread {
            val next = try {
                val apk = AppUpdate.download(activity.applicationContext, release, { stopped }) { percent ->
                    main.post { if (state is State.Downloading) state = State.Downloading(release, percent) }
                }
                when (AppUpdate.checkApk(activity.applicationContext, apk)) {
                    null -> State.Ready(release, apk)
                    AppUpdate.ApkProblem.OTHER_SIGNER -> refuse(apk, R.string.update_failed_signer)
                    AppUpdate.ApkProblem.NOT_NEWER -> refuse(apk, R.string.update_failed_not_newer)
                    else -> refuse(apk, R.string.update_failed_file)
                }
            } catch (e: SecurityException) {
                State.Failed(s(R.string.update_failed_file))
            } catch (e: Exception) {
                if (stopped) State.Available(release) else {
                    ConsoleLogger.log(ConsoleLogger.Level.WARN, "update", "download failed: ${e.message}")
                    State.Failed(s(R.string.update_failed_download, e.message ?: ""))
                }
            }
            main.post {
                state = next
                if (next is State.Ready && !activity.isDestroyed) install(next)
            }
        }.start()
    }

    private fun refuse(apk: java.io.File, @StringRes message: Int): State {
        apk.delete()
        ConsoleLogger.log(ConsoleLogger.Level.ERROR, "update", "refused: ${s(message)}")
        return State.Failed(s(message))
    }

    private fun install(ready: State.Ready) {
        if (!ready.apk.isFile) { state = State.Available(ready.release); return }
        if (!AppUpdate.canInstall(activity)) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.update_permission_title)
                .setMessage(R.string.update_permission_message)
                .setPositiveButton(R.string.action_open_settings) { _, _ ->
                    start(AppUpdate.permissionIntent(activity))
                }
                .setNegativeButton(R.string.action_later, null)
                .show()
            return
        }
        start(AppUpdate.installIntent(activity, ready.apk))
    }

    private fun start(intent: Intent) {
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            state = State.Failed(s(R.string.update_failed_installer))
        }
    }
}
