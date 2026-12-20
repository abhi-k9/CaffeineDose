package io.github.abhik9.caffeinedose.core

/** One battery broadcast. [level] is a percentage, or null when the device can't report it. */
data class BatteryStatus(val pluggedIn: Boolean, val level: Int?)

/** Read a fresh snapshot for each decision. Battery Saver is a separate system query. */
interface PowerSource {
    fun battery(): BatteryStatus

    fun isBatterySaverOn(): Boolean

    companion object {
        /** Always plugged in: nothing ever limits a timer. */
        val MAINS = object : PowerSource {
            override fun battery() = BatteryStatus(pluggedIn = true, level = null)
            override fun isBatterySaverOn() = false
        }
    }
}

/** Why the power supply doesn't let the screen be kept on, or no longer. */
enum class PowerLimit {
    /** No charger is plugged in, for a timer that lasts until it is unplugged. */
    UNPLUGGED,

    /** The battery is at or below the level chosen in the settings. */
    LOW_BATTERY,

    /** Battery Saver is on, and the settings stop the timer then. */
    BATTERY_SAVER,
}

/** When the battery stops the timer: never, by default. */
data class BatteryLimits(
    /** Battery level at or below which the screen isn't kept on, in percent; `null` when disabled. */
    val stopAtPercent: Int? = null,
    val stopOnBatterySaver: Boolean = false,
) {
    companion object {
        /** The levels that can be chosen, in percent. */
        val PERCENT_RANGE = 5..50
        const val DEFAULT_PERCENT = 15
    }

    /** What prevents keeping the screen on now, `null` when nothing does. Never while plugged in: the battery isn't drained. */
    fun limit(power: PowerSource, untilUnplugged: Boolean = false): PowerLimit? {
        // These reads cross into Android system services. The default timed session needs none of them.
        if (!untilUnplugged && stopAtPercent == null && !stopOnBatterySaver) return null
        val battery = power.battery()
        if (battery.pluggedIn) return null
        if (untilUnplugged) return PowerLimit.UNPLUGGED
        val level = battery.level
        return when {
            stopAtPercent != null && level != null && level <= stopAtPercent -> PowerLimit.LOW_BATTERY
            stopOnBatterySaver && power.isBatterySaverOn() -> PowerLimit.BATTERY_SAVER
            else -> null
        }
    }
}
