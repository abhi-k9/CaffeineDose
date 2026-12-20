package io.github.abhik9.caffeinedose.awake

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import io.github.abhik9.caffeinedose.core.BatteryStatus
import io.github.abhik9.caffeinedose.core.PowerSource

/** The device's [PowerSource]: the latest battery state, a sticky broadcast read without registering a receiver. */
internal class SystemPower(private val context: Context) : PowerSource {

    override fun battery(): BatteryStatus {
        val state = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return BatteryStatus(pluggedIn = false, level = null)
        val level = state.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = state.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = if (scale > 0 && level in 0..scale) (level * 100L / scale).toInt() else null
        return BatteryStatus(pluggedIn = state.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0, level = percent)
    }

    override fun isBatterySaverOn() = context.getSystemService(PowerManager::class.java).isPowerSaveMode
}
