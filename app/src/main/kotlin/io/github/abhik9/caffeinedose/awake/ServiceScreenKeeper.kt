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
        return try {
            // Set first: the service reads it once started, and it may be started right away.
            AwakeState.timer = timer
            if (previous != null) {
                // A running foreground service keeps the app in the foreground: it can be updated from anywhere.
                context.startService(AwakeService.intent(context, timer, foreground = false))
            } else {
                context.startForegroundService(AwakeService.intent(context, timer, foreground = true))
                AwakeState.pendingForegroundStarts++
            }
            true
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException since Android 12, or background start restrictions: e.g. an
            // automation intent received while the app is in the background.
            context.diagnostics.warn("keeper: not allowed to hold the screen", e)
            AwakeState.timer = previous
            false
        }
    }

    override fun release() {
        context.diagnostics.record { "keeper: release ${AwakeState.timer}" }
        AwakeState.timer = null
        // Clear the visible timer immediately. A pending foreground start must post its notification before the service stops.
        if (AwakeState.pendingForegroundStarts == 0) context.stopService(AwakeService.intent(context))
    }
}
