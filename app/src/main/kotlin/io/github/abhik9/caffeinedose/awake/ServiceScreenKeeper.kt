package io.github.abhik9.caffeinedose.awake

import android.content.Context
import io.github.abhik9.caffeinedose.core.ScreenKeeper
import io.github.abhik9.caffeinedose.core.Timer
import io.github.abhik9.caffeinedose.diagnostics.diagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The latest requested timer, shared by entry points in this process. The service reconciles it with its wake lock
 * in onStartCommand. A second command can replace or clear this value before the first intent is delivered.
 */
internal object AwakeState {
    private val timerFlow = MutableStateFlow<Timer?>(null)

    var timer: Timer?
        get() = timerFlow.value
        set(value) {
            timerFlow.value = value
        }

    /** The [timer] as it changes, wherever from (notification, tile, widget, automation, end of the timer). */
    val timers: StateFlow<Timer?> = timerFlow.asStateFlow()

    /**
     * `startForegroundService()` calls whose service has not called `startForeground()` yet. Stopping the service in the
     * meantime crashes the app ("did not then call Service.startForeground()"). Main thread only.
     */
    var pendingForegroundStarts = 0
}

/**
 * Holds the screen with [AwakeService], a foreground service.
 */
internal class ServiceScreenKeeper(private val context: Context) : ScreenKeeper {

    override fun isAvailable() = DoseNotification.isAvailable(context)

    override fun current(): Timer? = AwakeState.timer

    override fun hold(timer: Timer): Boolean {
        val previous = AwakeState.timer
        context.diagnostics.record { "keeper: hold $timer, previous=$previous, pending starts=${AwakeState.pendingForegroundStarts}" }
        // Both operations and service callbacks run on the main looper. Only publish a timer after
        // Android accepts the request, before it can deliver onStartCommand on a later turn.
        val foreground = previous == null
        val intent = AwakeService.intent(context, foreground)
        val accepted = context.tryServiceStart {
            val component = if (foreground) context.startForegroundService(intent) else context.startService(intent)
            component != null
        }
        if (!accepted) return false
        if (foreground) AwakeState.pendingForegroundStarts++
        AwakeState.timer = timer
        return true
    }

    override fun release() {
        context.diagnostics.record { "keeper: release ${AwakeState.timer}" }
        AwakeState.timer = null
        // Clear the visible timer immediately. A pending foreground start must post its notification before the service stops.
        if (AwakeState.pendingForegroundStarts == 0) context.stopService(AwakeService.intent(context))
    }
}

/** Android may refuse either the initial request or the service's subsequent promotion to the foreground. */
internal inline fun Context.tryServiceStart(start: () -> Boolean): Boolean = try {
    start()
} catch (e: IllegalStateException) {
    // Includes ForegroundServiceStartNotAllowedException on Android 12 and later.
    diagnostics.warn("service: start restricted", e)
    false
} catch (e: SecurityException) {
    diagnostics.warn("service: permission denied", e)
    false
}
