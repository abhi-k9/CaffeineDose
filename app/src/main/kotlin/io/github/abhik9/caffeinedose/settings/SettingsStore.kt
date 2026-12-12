package io.github.abhik9.caffeinedose.settings

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.core.content.edit
import io.github.abhik9.caffeinedose.core.BatteryLimits
import io.github.abhik9.caffeinedose.core.CycleStep
import io.github.abhik9.caffeinedose.core.DurationSetting
import io.github.abhik9.caffeinedose.core.TimerSettings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Night mode of the app, independent of the system one. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Snapshot of all the user settings. */
data class UserSettings(
    val durations: Map<DurationSetting, Int> = DurationSetting.entries.associateWith { it.defaultMinutes },
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val automationEnabled: Boolean = true,
    val stopOnScreenOff: Boolean = true,
    val diagnosticsEnabled: Boolean = false,
    val lowBatteryStop: Boolean = false,
    val lowBatteryPercent: Int = BatteryLimits.DEFAULT_PERCENT,
    val stopOnBatterySaver: Boolean = false,
    val cycleEnabled: Boolean = false,
    val cycleSteps: List<CycleStep> = CycleStep.DEFAULT,
) {
    fun minutes(setting: DurationSetting): Int = durations[setting] ?: setting.defaultMinutes
}

/**
 * User settings, stored in [SharedPreferences]: they are read synchronously by broadcast receivers and the tile.
 * Typed getters supply defaults for missing or mistyped values. Numeric settings are clamped to their supported ranges.
 */
class SettingsStore private constructor(
    private val prefs: SharedPreferences,
    /** Debug builds record diagnostics unless turned off, e.g. for the device test. */
    private val diagnosticsByDefault: Boolean,
) {

    companion object {
        private const val TAG = "SettingsStore"
        private const val FILE = "settings"
        private const val KEY_THEME = "theme"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color"
        private const val KEY_AUTOMATION = "automation"
        private const val KEY_STOP_ON_SCREEN_OFF = "stop_on_screen_off"
        private const val KEY_DIAGNOSTICS = "diagnostics"
        private const val KEY_LOW_BATTERY = "low_battery_stop"
        private const val KEY_LOW_BATTERY_PERCENT = "low_battery_percent"
        private const val KEY_BATTERY_SAVER = "battery_saver_stop"
        private const val KEY_CYCLE = "cycle"
        private const val KEY_CYCLE_STEPS = "cycle_steps"

        private val DurationSetting.key: String
            get() = when (this) {
                DurationSetting.INITIAL -> "timeout_initial_minutes"
                DurationSetting.INCREMENT -> "timeout_increment_minutes"
                DurationSetting.DECREMENT -> "timeout_decrement_minutes"
            }

        fun from(context: Context): SettingsStore {
            val app = context.applicationContext
            val debuggable = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            return SettingsStore(app.getSharedPreferences(FILE, Context.MODE_PRIVATE), diagnosticsByDefault = debuggable)
        }
    }

    fun minutes(setting: DurationSetting): Int = setting.sanitize(read(setting.key, setting.defaultMinutes, prefs::getInt))

    fun setMinutes(setting: DurationSetting, minutes: Int) = prefs.edit { putInt(setting.key, setting.sanitize(minutes)) }

    /** Translate the stored preferences into core policy. Disabled options keep their saved values for the settings screen. */
    fun timerSettings(): TimerSettings = TimerSettings.ofMinutes(::minutes).copy(
        battery = BatteryLimits(stopAtPercent = if (lowBatteryStop) lowBatteryPercent else null, stopOnBatterySaver = stopOnBatterySaver),
        cycle = if (cycleEnabled) cycleSteps else emptyList(),
    )

    var themeMode: ThemeMode
        get() = read(KEY_THEME, null, prefs::getString)?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } }
            ?: ThemeMode.SYSTEM
        set(value) = prefs.edit { putString(KEY_THEME, value.name) }

    var dynamicColor: Boolean
        get() = read(KEY_DYNAMIC_COLOR, true, prefs::getBoolean)
        set(value) = prefs.edit { putBoolean(KEY_DYNAMIC_COLOR, value) }

    /** Whether other apps may control the timer, see [io.github.abhik9.caffeinedose.automation.AutomationReceiver]. */
    var automationEnabled: Boolean
        get() = read(KEY_AUTOMATION, true, prefs::getBoolean)
        set(value) = prefs.edit { putBoolean(KEY_AUTOMATION, value) }

    /** Whether turning the screen off (e.g. with the power button) ends the timer. */
    var stopOnScreenOff: Boolean
        get() = read(KEY_STOP_ON_SCREEN_OFF, true, prefs::getBoolean)
        set(value) = prefs.edit { putBoolean(KEY_STOP_ON_SCREEN_OFF, value) }

    /** Whether the [io.github.abhik9.caffeinedose.diagnostics.DiagnosticsLog] is recording. */
    var diagnosticsEnabled: Boolean
        get() = read(KEY_DIAGNOSTICS, diagnosticsByDefault, prefs::getBoolean)
        set(value) = prefs.edit { putBoolean(KEY_DIAGNOSTICS, value) }

    /** Whether a low battery ends the timer, see [BatteryLimits]. */
    var lowBatteryStop: Boolean
        get() = read(KEY_LOW_BATTERY, false, prefs::getBoolean)
        set(value) = prefs.edit { putBoolean(KEY_LOW_BATTERY, value) }

    /** The battery level, in percent, at or below which a low battery ends the timer. */
    var lowBatteryPercent: Int
        get() = read(KEY_LOW_BATTERY_PERCENT, BatteryLimits.DEFAULT_PERCENT, prefs::getInt).coerceIn(BatteryLimits.PERCENT_RANGE)
        set(value) = prefs.edit { putInt(KEY_LOW_BATTERY_PERCENT, value.coerceIn(BatteryLimits.PERCENT_RANGE)) }

    /** Whether Battery Saver ends the timer. */
    var stopOnBatterySaver: Boolean
        get() = read(KEY_BATTERY_SAVER, false, prefs::getBoolean)
        set(value) = prefs.edit { putBoolean(KEY_BATTERY_SAVER, value) }

    /** Whether the tile and the widget step through [cycleSteps] ("Tap again for longer"). */
    var cycleEnabled: Boolean
        get() = read(KEY_CYCLE, false, prefs::getBoolean)
        set(value) = prefs.edit { putBoolean(KEY_CYCLE, value) }

    /** Kept while [cycleEnabled] is off, to find them again. */
    var cycleSteps: List<CycleStep>
        get() = CycleStep.decode(read(KEY_CYCLE_STEPS, null, prefs::getString))
        set(value) = prefs.edit { putString(KEY_CYCLE_STEPS, CycleStep.encode(value)) }

    fun snapshot() = UserSettings(
        durations = DurationSetting.entries.associateWith(::minutes),
        themeMode = themeMode,
        dynamicColor = dynamicColor,
        automationEnabled = automationEnabled,
        stopOnScreenOff = stopOnScreenOff,
        diagnosticsEnabled = diagnosticsEnabled,
        lowBatteryStop = lowBatteryStop,
        lowBatteryPercent = lowBatteryPercent,
        stopOnBatterySaver = stopOnBatterySaver,
        cycleEnabled = cycleEnabled,
        cycleSteps = cycleSteps,
    )

    /** Subscribers receive complete snapshots. A slow collector can skip intermediate edits and still render the latest settings. */
    val changes: Flow<UserSettings> = callbackFlow {
        // The listener is referenced until the flow completes: SharedPreferences only keeps weak references.
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(snapshot()) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(snapshot())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate()

    /** A value stored with another type throws [ClassCastException]: fall back to the default. */
    private inline fun <T> read(key: String, default: T, getter: (String, T) -> T): T = try {
        getter(key, default)
    } catch (e: ClassCastException) {
        Log.w(TAG, "Invalid value for $key", e)
        default
    }
}
