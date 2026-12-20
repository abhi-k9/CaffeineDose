package io.github.abhik9.caffeinedose.core

import kotlin.time.Duration

/** Advance both timelines for normal passage of time. Change [wall] alone to simulate a system clock correction. */
class FakeClock(var wall: Long = 1_000_000L, var elapsed: Long = 50_000L) : DeviceClock {
    override fun wallMillis() = wall
    override fun elapsedMillis() = elapsed

    fun advance(duration: Duration) {
        wall += duration.inWholeMilliseconds
        elapsed += duration.inWholeMilliseconds
    }
}

/** [available] controls the notification requirement. [permitted] controls whether the subsequent hold request succeeds. */
class FakeKeeper(var available: Boolean = true, var permitted: Boolean = true) : ScreenKeeper {
    var held: Timer? = null
    var releases = 0

    override fun isAvailable() = available
    override fun current() = held

    override fun hold(timer: Timer): Boolean {
        if (permitted) held = timer
        return permitted
    }

    override fun release() {
        held = null
        releases++
    }
}

class FakePower(var pluggedIn: Boolean = true, var level: Int? = 100, var batterySaver: Boolean = false) : PowerSource {
    var reads = 0
        private set

    override fun battery(): BatteryStatus {
        reads++
        return BatteryStatus(pluggedIn, level)
    }

    override fun isBatterySaverOn() = batterySaver
}
