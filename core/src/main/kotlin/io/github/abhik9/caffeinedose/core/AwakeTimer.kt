package io.github.abhik9.caffeinedose.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** Outcome of an operation that (re)starts the timer. */
sealed interface StartResult {
    data class Started(val timer: Timer) : StartResult

    /** The timer has been stopped, e.g. a non positive duration was requested. */
    data object Stopped : StartResult

    /** Nothing changed: the timer can't run until [requirement] is resolved. */
    data class Blocked(val requirement: Requirement) : StartResult

    /** Nothing changed: the power supply doesn't let the screen be kept on, see [BatteryLimits]. */
    data class Declined(val limit: PowerLimit) : StartResult

    /**
     * Nothing changed: the system refused to keep the screen awake, typically because the request came from the
     * background. It can be retried from the foreground (e.g. from the app).
     */
    data object Refused : StartResult
}

/**
 * All the timer operations, shared by the notification actions, the shortcuts (Quick Settings tile, home screen widget,
 * launcher shortcuts), automation intents, the app screen and the service holding the screen.
 *
 * Stateless and cheap to create: the state lives in the [keeper]. Operations are expected to run on a single thread
 * (the Android main thread), which serializes them.
 */
class AwakeTimer(
    private val keeper: ScreenKeeper,
    private val clock: DeviceClock,
    private val settings: () -> TimerSettings,
    private val power: PowerSource = PowerSource.MAINS,
    /** Called after every change of the timer, including when it ends: e.g. to refresh the tile and the widgets. */
    private val onChange: () -> Unit = {},
    private val log: EventLog = EventLog.NONE,
) {

    fun current(): Timer? = keeper.current()

    fun remaining(): Duration? = current()?.remaining(clock)

    fun missingRequirement(): Requirement? = if (!keeper.isAvailable()) Requirement.NOTIFICATIONS else null

    /**
     * Starts a timer of [duration] or the configured initial duration when omitted. Replaces any active
     * timer and caps the new duration at [MAX_TIMER_DURATION].
     * A [duration] under a millisecond (e.g. zero or negative) stops the timer.
     */
    fun start(duration: Duration? = null): StartResult = startTimed(duration, settings())

    private fun startTimed(duration: Duration?, options: TimerSettings): StartResult {
        val requested = duration ?: options.initial
        return doStart(requested, options.battery).also { result ->
            log.record { "start($requested): $result" }
        }
    }

    /**
     * Keeps the screen on until the charger is unplugged, replacing the running timer. Declined when no charger is
     * plugged in. Like any timer, it never lasts more than [MAX_TIMER_DURATION].
     */
    fun startUntilUnplugged(): StartResult = startCharging(settings().battery)

    private fun startCharging(limits: BatteryLimits): StartResult =
        doStart(MAX_TIMER_DURATION, limits, untilUnplugged = true).also { result ->
            log.record { "startUntilUnplugged: $result" }
        }

    private fun doStart(duration: Duration, limits: BatteryLimits, untilUnplugged: Boolean = false): StartResult {
        // In whole milliseconds, the resolution of the clocks: a shorter timer would have ended already.
        val millis = duration.coerceAtMost(MAX_TIMER_DURATION).inWholeMilliseconds
        if (millis <= 0) return stopped()
        return holdIfAllowed(Timer(deadline = clock.elapsedMillis() + millis, endsAt = clock.wallMillis() + millis, untilUnplugged), limits)
    }

    private fun holdIfAllowed(timer: Timer, limits: BatteryLimits): StartResult {
        missingRequirement()?.let { return StartResult.Blocked(it) }
        limits.limit(power, timer.untilUnplugged)?.let { return StartResult.Declined(it) }
        return hold(timer)
    }

    private fun hold(timer: Timer): StartResult {
        if (!keeper.hold(timer)) return StartResult.Refused
        onChange()
        return StartResult.Started(timer)
    }

    /**
     * Ends the running timer when the power supply no longer lets the screen be kept on, e.g. the battery got low.
     * @return why it has been ended, `null` when it goes on.
     */
    fun checkPower(): PowerLimit? {
        val timer = current() ?: return null
        val limit = settings().battery.limit(power, timer.untilUnplugged) ?: return null
        log.record { "power: $limit" }
        stop()
        return limit
    }

    fun stop() {
        log.record { "stop" }
        keeper.release()
        onChange()
    }

    private fun stopped(): StartResult {
        stop()
        return StartResult.Stopped
    }

    /** Automation toggles the default timer. Tile and widget taps use [tap] to honor the configured cycle. */
    fun toggle(): StartResult = if (remaining()?.isPositive() == true) stopped() else start()

    /**
     * What a tap on a shortcut (Quick Settings tile, home screen widget) does: toggles the default timer, or steps
     * through [TimerSettings.cycle] when set, see [nextCycleStep].
     */
    fun tap(): StartResult {
        val options = settings()
        val current = current()
        val remaining = current?.remaining(clock) ?: Duration.ZERO
        // Expiry callbacks can lag behind elapsed time after sleep. A tap should start a fresh session.
        val running = current?.takeIf { remaining.isPositive() }
        if (options.cycle.isEmpty()) return if (running == null) startTimed(null, options) else stopped()
        val next = nextCycleStep(options.cycle, running, remaining)
        log.record { "tap: next step $next" }
        return when (next) {
            null -> stopped()
            is CycleStep.Minutes -> startTimed(next.minutes.minutes, options)
            CycleStep.WhileCharging -> {
                val result = startCharging(options.battery)
                // Skip an unavailable final step. When it is the only step, explain why it can't start.
                if (running != null && result == StartResult.Declined(PowerLimit.UNPLUGGED)) stopped() else result
            }
        }
    }

    /**
     * Adds [delta] to the remaining time of the running timer.
     *
     * A timer past its deadline that has not been released yet (its check is late, e.g. after deep sleep) counts as
     * having no time left: it can still be extended, from now.
     * @param mayEnd whether [delta] is allowed to end the timer. Otherwise such a [delta] is ignored, and the timer is
     * only re-displayed (to refresh its available actions).
     * A timer that lasts until the charger is unplugged has no time to adjust: it is only re-displayed.
     * @return `null` when there is no running timer.
     */
    fun adjust(delta: Duration, mayEnd: Boolean = true): StartResult? = adjust(delta, mayEnd, settings().battery)

    private fun adjust(delta: Duration, mayEnd: Boolean, limits: BatteryLimits): StartResult? {
        val current = current() ?: return null
        // The deadline also identifies notification callbacks. Base the entire adjustment on one elapsed-clock
        // sample so permission checks or logging cannot shift that identity during a refresh.
        val now = clock.elapsedMillis()
        val remaining = (current.deadline - now).coerceAtLeast(0).milliseconds
        if (current.untilUnplugged) return if (remaining.isPositive()) hold(current) else stopped()
        log.record { "adjust($delta, mayEnd=$mayEnd): remaining=$remaining" }
        val requested = (remaining + delta).coerceAtMost(MAX_TIMER_DURATION).inWholeMilliseconds
        val millis = if (requested > 0 || mayEnd) requested else remaining.inWholeMilliseconds
        if (millis <= 0) return stopped()
        return holdIfAllowed(Timer(deadline = now + millis, endsAt = clock.wallMillis() + millis), limits)
    }

    fun extend(): StartResult? = settings().let { adjust(it.increment, mayEnd = true, it.battery) }

    /**
     * Displayed actions can become stale as time goes by: a tap on "−" never ends a timer before its deadline, only
     * "Stop" does.
     */
    fun reduce(): StartResult? = settings().let { adjust(-it.decrement, mayEnd = false, it.battery) }

    /** Re-displays the running timer, e.g. after a settings change. */
    fun refresh(): StartResult? = adjust(Duration.ZERO)

    /**
     * Ends the timer matching [deadline] on expiry or notification dismissal. An event carrying an older deadline
     * can arrive after an extension. Screen-off and explicit stop commands use [stop] to end the current timer.
     * @return whether the timer has been ended.
     */
    fun end(deadline: Long): Boolean {
        val current = current()
        log.record { "end($deadline) at ${clock.elapsedMillis()}: current=$current" }
        if (current?.deadline != deadline) return false
        stop()
        return true
    }

    /** Ends the running timer once its deadline is reached. @return whether it has been ended. */
    fun expireIfDue(): Boolean {
        val timer = current() ?: return false
        return !timer.remaining(clock).isPositive() && end(timer.deadline)
    }

    fun execute(command: TimerCommand): StartResult? = when (command) {
        is TimerCommand.Start -> start(command.duration)
        TimerCommand.StartUntilUnplugged -> startUntilUnplugged()
        is TimerCommand.Adjust -> adjust(command.delta)
        TimerCommand.Extend -> extend()
        TimerCommand.Reduce -> reduce()
        TimerCommand.Toggle -> toggle()
        TimerCommand.Stop -> stopped()
    }
}

/** Operations available to automation tools. */
sealed interface TimerCommand {
    /** Starts a timer of [duration], or of the default duration when `null`. */
    data class Start(val duration: Duration?) : TimerCommand

    /** Keeps the screen on until the charger is unplugged. */
    data object StartUntilUnplugged : TimerCommand

    data class Adjust(val delta: Duration) : TimerCommand

    data object Extend : TimerCommand

    data object Reduce : TimerCommand

    data object Toggle : TimerCommand

    data object Stop : TimerCommand
}
