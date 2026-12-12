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
import io.github.abhik9.caffeinedose.widget.AwakeWidget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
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

    /** Android exposes these permissions through binder calls. Read them on subscription and explicit refresh. */
    private val refreshes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val permissions = refreshes.onStart { emit(Unit) }
        .map { timer.missingRequirement() to Settings.canDrawOverlays(application) }
        .distinctUntilChanged()
        .onEach { (missing, overlay) ->
            diagnostics.record { "permissions: missing requirement=$missing, display over other apps=$overlay" }
        }
        .flowOn(Dispatchers.IO)

    val state: StateFlow<MainUiState> =
        combine(settings.changes, AwakeState.timers, permissions, diagnostics.sizeBytes) { current, running, grants, bytes ->
            MainUiState(
                timer = running,
                settings = current,
                missingRequirement = grants.first,
                overlayAllowed = grants.second,
                overlayNeeded = ScreenOverlay.isNeeded(),
                diagnosticsLogBytes = bytes,
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5.seconds.inWholeMilliseconds),
            MainUiState(timer = timer.current(), settings = settings.snapshot()),
        )

    private val blockedRequirements = Channel<Requirement>(Channel.CONFLATED)

    /** One-shot permission prompts for the activity. The persistent warning card reads [MainUiState.missingRequirement]. */
    val blocked: Flow<Requirement> = blockedRequirements.receiveAsFlow()

    /** Re-read system permissions after returning from Android settings or encountering a blocked action. */
    fun refresh() {
        refreshes.tryEmit(Unit)
    }

    /** Runs a timer [operation] from the app screen: the timer records what it does, this records where from. */
    private inline fun perform(name: String, operation: () -> StartResult?) {
        diagnostics.record { "app: $name" }
        when (val result = operation()) {
            is StartResult.Blocked -> {
                blockedRequirements.trySend(result.requirement)
                refresh()
            }
            else -> getApplication<Application>().reportBlocked(result)
        }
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
        // The tap hint changes immediately for a timed widget, even though its deadline stays the same.
        if (timer.current()?.untilUnplugged == false) AwakeWidget.updateAll(getApplication<Application>())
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
    }

    override fun setDiagnosticsEnabled(enabled: Boolean) {
        // Recorded while enabled, so that both ends of a recording session are in the log.
        if (enabled) settings.diagnosticsEnabled = true
        diagnostics.record { "diagnostics: enabled=$enabled" }
        if (!enabled) settings.diagnosticsEnabled = false
    }

    override fun clearDiagnostics() {
        viewModelScope.launch {
            try {
                diagnostics.clear()
            } catch (e: IOException) {
                diagnostics.warn("diagnostics: clear failed", e)
                getApplication<Application>().toast(R.string.diagnostics_clear_failed)
            }
        }
    }

    /** Writes the device details and the diagnostics log to [destination], a document picked by the user. */
    fun exportDiagnostics(destination: Uri) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val exported = withContext(Dispatchers.IO) {
                try {
                    val output = checkNotNull(app.contentResolver.openOutputStream(destination, "wt")) { "No output stream" }
                    output.use { diagnostics.export(it, DiagnosticsReport.header(app)) }
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    diagnostics.warn("diagnostics: export failed", e)
                    false
                }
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
