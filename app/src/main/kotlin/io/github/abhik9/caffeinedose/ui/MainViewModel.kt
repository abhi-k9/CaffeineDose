package io.github.abhik9.caffeinedose.ui

import android.app.Application
import android.app.UiModeManager
import android.net.Uri
import android.os.Build.VERSION.SDK_INT
import android.os.Build.VERSION_CODES.S
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.abhik9.caffeinedose.R
import io.github.abhik9.caffeinedose.awake.AwakeState
import io.github.abhik9.caffeinedose.awake.ScreenOverlay
import io.github.abhik9.caffeinedose.awakeTimer
import io.github.abhik9.caffeinedose.core.CycleStep
import io.github.abhik9.caffeinedose.core.DurationSetting
import io.github.abhik9.caffeinedose.core.Requirement
import io.github.abhik9.caffeinedose.core.StartResult
import io.github.abhik9.caffeinedose.core.Timer
import io.github.abhik9.caffeinedose.diagnostics.DiagnosticsReport
import io.github.abhik9.caffeinedose.diagnostics.diagnostics
import io.github.abhik9.caffeinedose.settings.SettingsStore
import io.github.abhik9.caffeinedose.settings.ThemeMode
import io.github.abhik9.caffeinedose.settings.UserSettings
import io.github.abhik9.caffeinedose.system.message
import io.github.abhik9.caffeinedose.system.reportBlocked
import io.github.abhik9.caffeinedose.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Immutable
data class MainUiState(
    /** The running timer, `null` when there is none. */
    val timer: Timer? = null,
    val settings: UserSettings = UserSettings(),
    /** What prevents a timer from running, `null` when nothing does. */
    val missingRequirement: Requirement? = null,
    /** Whether the app may display over other apps, see [io.github.abhik9.caffeinedose.awake.ScreenOverlay]. */
    val overlayAllowed: Boolean = false,
    /** Whether this device is known to ignore the wake lock, see [ScreenOverlay.isNeeded]. */
    val overlayNeeded: Boolean = false,
    /** Size of the recorded diagnostics log, in bytes. */
    val diagnosticsLogBytes: Long = 0,
    /** Material You colors extracted from the wallpaper, since Android 12. */
    val dynamicColorAvailable: Boolean = SDK_INT >= S,
)

/**
 * Combines preference snapshots and the process-wide timer for [MainScreen]. Timer commands from other entry points
 * arrive through [AwakeState.timers]. The activity calls [refresh] on resume to pick up system permission changes.
 */
class MainViewModel(application: Application) : AndroidViewModel(application), MainActions {

    private val settings = SettingsStore.from(application)
    private val timer = application.awakeTimer()
    private val diagnostics = application.diagnostics

    /** Permissions in the last snapshot, used to record transitions across the initial read and subsequent flow emissions. */
    @Volatile
    private var permissions: String? = null

    /** What isn't observed (permissions, log size), to re-read: see [refresh]. */
    private val refreshes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    val state: StateFlow<MainUiState> =
        combine(settings.changes, AwakeState.timers, refreshes.onStart { emit(Unit) }) { current, running, _ -> uiState(current, running) }
            // Reading the permissions is a binder call: keep it off the main thread.
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds.inWholeMilliseconds), uiState(settings.snapshot()))

    private val blockedRequirements = Channel<Requirement>(Channel.CONFLATED)

    /** One-shot permission prompts for the activity. The persistent warning card reads [MainUiState.missingRequirement]. */
    val blocked: Flow<Requirement> = blockedRequirements.receiveAsFlow()

    private fun uiState(userSettings: UserSettings, running: Timer? = timer.current()): MainUiState {
        val state = MainUiState(
            timer = running,
            settings = userSettings,
            missingRequirement = timer.missingRequirement(),
            overlayAllowed = Settings.canDrawOverlays(getApplication<Application>()),
            overlayNeeded = ScreenOverlay.isNeeded(),
            diagnosticsLogBytes = diagnostics.size(),
        )
        val current = "missing requirement=${state.missingRequirement}, display over other apps=${state.overlayAllowed}"
        if (current != permissions) {
            permissions = current
            diagnostics.record { "permissions: $current" }
        }
        return state
    }

    /** Re-reads the permissions and the log size, e.g. when coming back from the system settings. */
    fun refresh() {
        refreshes.tryEmit(Unit)
    }

    /** Runs a timer [operation] from the app screen: the timer records what it does, this records where from. */
    private inline fun perform(name: String, operation: () -> StartResult?) {
        diagnostics.record { "app: $name" }
        when (val result = operation()) {
            is StartResult.Blocked -> blockedRequirements.trySend(result.requirement)
            else -> getApplication<Application>().reportBlocked(result)
        }
        refresh()
    }

    override fun start(minutes: Int) = perform("start $minutes min") { timer.start(minutes.minutes) }

    override fun startWhileCharging() = perform("start while charging") { timer.startUntilUnplugged() }

    override fun stop() = perform("stop") {
        timer.stop()
        null
    }

    override fun extend() = perform("extend", timer::extend)

    override fun reduce() = perform("reduce", timer::reduce)

    override fun setMinutes(setting: DurationSetting, minutes: Int) = perform("set $setting to $minutes min") {
        settings.setMinutes(setting, minutes)
        // Refresh the notification actions ("+N", "−N") of a running timer.
        if (setting != DurationSetting.INITIAL) timer.refresh() else null
    }

    override fun setThemeMode(mode: ThemeMode) {
        settings.themeMode = mode
        // Since Android 12 the system persists a per-app night mode, applied to every window (which are recreated).
        if (SDK_INT >= S) {
            getApplication<Application>().getSystemService(UiModeManager::class.java).setApplicationNightMode(mode.nightMode)
        }
    }

    override fun setDynamicColor(enabled: Boolean) {
        settings.dynamicColor = enabled
    }

    override fun setAutomationEnabled(enabled: Boolean) {
        settings.automationEnabled = enabled
    }

    override fun setStopOnScreenOff(enabled: Boolean) {
        settings.stopOnScreenOff = enabled
    }

    override fun setCycleEnabled(enabled: Boolean) {
        settings.cycleEnabled = enabled
    }

    override fun setCycleSteps(steps: List<CycleStep>) {
        settings.cycleSteps = steps
    }

    override fun setLowBatteryStop(enabled: Boolean) {
        settings.lowBatteryStop = enabled
        checkPower()
    }

    override fun setLowBatteryPercent(percent: Int) {
        settings.lowBatteryPercent = percent
        checkPower()
    }

    override fun setStopOnBatterySaver(enabled: Boolean) {
        settings.stopOnBatterySaver = enabled
        checkPower()
    }

    /** A running timer follows new battery settings right away, instead of at the next battery change. */
    private fun checkPower() {
        timer.checkPower()?.let { getApplication<Application>().toast(it.message) }
        refresh()
    }

    override fun setDiagnosticsEnabled(enabled: Boolean) {
        // Recorded while enabled, so that both ends of a recording session are in the log.
        if (enabled) settings.diagnosticsEnabled = true
        diagnostics.record { "diagnostics: enabled=$enabled" }
        if (!enabled) settings.diagnosticsEnabled = false
    }

    override fun clearDiagnostics() {
        viewModelScope.launch(Dispatchers.IO) {
            diagnostics.clear()
            refresh()
        }
    }

    /** Writes the device details and the diagnostics log to [destination], a document picked by the user. */
    fun exportDiagnostics(destination: Uri) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            // No suspension point inside: catching everything can't swallow a cancellation.
            val exported = withContext(Dispatchers.IO) {
                runCatching {
                    val output = checkNotNull(app.contentResolver.openOutputStream(destination, "wt")) { "No output stream" }
                    output.use { diagnostics.export(it, DiagnosticsReport.header(app)) }
                }.onFailure { diagnostics.warn("diagnostics: export failed", it) }.isSuccess
            }
            app.toast(if (exported) R.string.diagnostics_exported else R.string.diagnostics_export_failed)
        }
    }
}

private val ThemeMode.nightMode: Int
    get() = when (this) {
        ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
        ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
        ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
    }
