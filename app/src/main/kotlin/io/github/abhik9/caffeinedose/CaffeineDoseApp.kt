package io.github.abhik9.caffeinedose

import android.app.Application
import io.github.abhik9.caffeinedose.awake.DoseNotification
import io.github.abhik9.caffeinedose.diagnostics.diagnostics
import io.github.abhik9.caffeinedose.widget.AwakeWidget

/** Runs on process startup, including a cold start from a widget or broadcast before any activity opens. */
class CaffeineDoseApp : Application() {

    override fun onCreate() {
        super.onCreate()
        recordCrashes()
        DoseNotification.createChannel(this)
        // A new process has no timer: the widgets may still show the one of a process the system ended.
        AwakeWidget.updateAll(this)
    }

    /** Crashes are recorded in the diagnostics log (when enabled), then handled as usual. */
    private fun recordCrashes() {
        val log = diagnostics
        val default = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                log.recordNow { "crash: ${error.javaClass.simpleName}" }
            } catch (_: Throwable) {
                // Even a failure to allocate memory here must not replace the original crash.
            }
            default?.uncaughtException(thread, error)
        }
    }
}
