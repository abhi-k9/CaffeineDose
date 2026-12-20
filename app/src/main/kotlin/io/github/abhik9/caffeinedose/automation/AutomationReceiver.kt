package io.github.abhik9.caffeinedose.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.abhik9.caffeinedose.awakeTimer
import io.github.abhik9.caffeinedose.core.Automation
import io.github.abhik9.caffeinedose.core.TimerCommand
import io.github.abhik9.caffeinedose.diagnostics.diagnostics
import io.github.abhik9.caffeinedose.settings.SettingsStore
import io.github.abhik9.caffeinedose.system.reportBlocked

/**
 * Receives the [Automation] broadcasts. Any app can send them, so:
 * - they can be disabled from the app settings,
 * - they only expose timer operations (no settings, no data),
 * - every input is validated and clamped.
 */
class AutomationReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val log = context.diagnostics
        if (!SettingsStore.from(context).automationEnabled) {
            log.record { "automation: disabled" }
            return
        }
        val command = intent.timerCommand()
        log.record { "automation: ${command ?: "ignored"}" }
        if (command != null) context.reportBlocked(context.awakeTimer().execute(command))
    }
}

/**
 * Both launcher shortcuts and automation use the same duration contract. A missing value selects the
 * default. A malformed value must never turn into a default start. Other commands need no extras.
 */
internal fun Intent.timerCommand(): TimerCommand? {
    if (action != Automation.ACTION_START && action != Automation.ACTION_UPDATE) return Automation.parse(action, null)
    val seconds = try {
        val values = extras
        if (values == null || !values.containsKey(Automation.EXTRA_DURATION)) return Automation.parse(action, null)
        // Typed getters silently substitute their default on a type mismatch. Accept only the two documented types.
        @Suppress("DEPRECATION")
        when (val raw = values.get(Automation.EXTRA_DURATION)) {
            is Int -> raw.toLong()
            is Long -> raw
            else -> return null
        }
    } catch (_: RuntimeException) {
        // Android may fail to unparcel a bundle received from another process.
        return null
    }
    return Automation.parse(action, seconds)
}
