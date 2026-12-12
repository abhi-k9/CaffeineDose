package io.github.abhik9.caffeinedose.awake

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
import android.os.Build.VERSION.SDK_INT
import android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.core.content.ContextCompat
import io.github.abhik9.caffeinedose.EXTRA_DEADLINE
import io.github.abhik9.caffeinedose.SystemDeviceClock
import io.github.abhik9.caffeinedose.awakeTimer
import io.github.abhik9.caffeinedose.core.AwakeTimer
import io.github.abhik9.caffeinedose.core.Timer
import io.github.abhik9.caffeinedose.diagnostics.diagnostics
import io.github.abhik9.caffeinedose.settings.SettingsStore
import io.github.abhik9.caffeinedose.shortcut.refreshShortcuts
import io.github.abhik9.caffeinedose.system.message
import io.github.abhik9.caffeinedose.system.toast

/**
 * Keeps the screen on until the deadline of the [AwakeState.timer], with a screen wake lock, and a [ScreenOverlay] when
 * allowed.
 *
 * `FLAG_KEEP_SCREEN_ON`, the recommended replacement of screen wake locks, only works while one of the app's windows is
 * visible: without the "Display over other apps" permission, the deprecated screen wake lock is the only way to keep the
 * screen on over other apps. Some devices ignore it, hence the optional overlay. A foreground service holds both, as they
 * only live as long as its process.
 *
 * Started and stopped by the [ServiceScreenKeeper]. It ends the timer itself when:
 * - the deadline is reached,
 * - the screen is turned off (e.g. with the power button), unless disabled in the settings,
 * - the battery gets low or Battery Saver turns on, when enabled in the settings,
 * - the charger is unplugged, for a timer that lasts until then.
 *
 * `startForeground()` is only called when required: when started with `startForegroundService()`, or not in the
 * foreground yet. Since Android 12, calling it again from the background (e.g. to update the timer from an automation
 * intent) can throw. Updates only re-post the notification.
 */
class AwakeService : Service() {

    companion object {
        private const val WAKE_LOCK_TAG = "CaffeineDose:screen"

        /** While a timer runs: when the service stops unexpectedly, the diagnostics tell until when it was fine. */
        private const val HEARTBEAT_MS = 15_000L

        /** Whether the intent has been sent with `startForegroundService()`, which requires calling `startForeground()`. */
        private const val EXTRA_FOREGROUND = "io.github.abhik9.caffeinedose.extra.FOREGROUND"

        /** Extra holding the [Timer.endsAt] of the requested timer, next to its [EXTRA_DEADLINE]. */
        private const val EXTRA_ENDS_AT = "io.github.abhik9.caffeinedose.extra.ENDS_AT"

        /** Extra holding the [Timer.untilUnplugged] of the requested timer. */
        private const val EXTRA_UNTIL_UNPLUGGED = "io.github.abhik9.caffeinedose.extra.UNTIL_UNPLUGGED"

        fun intent(context: Context) = Intent(context, AwakeService::class.java)

        fun intent(context: Context, timer: Timer, foreground: Boolean): Intent = intent(context)
            .putExtra(EXTRA_DEADLINE, timer.deadline)
            .putExtra(EXTRA_ENDS_AT, timer.endsAt)
            .putExtra(EXTRA_UNTIL_UNPLUGGED, timer.untilUnplugged)
            .putExtra(EXTRA_FOREGROUND, foreground)

        private fun Intent.timer(): Timer? {
            val deadline = getLongExtra(EXTRA_DEADLINE, 0L)
            if (deadline <= 0L) return null
            return Timer(deadline, endsAt = getLongExtra(EXTRA_ENDS_AT, 0L), untilUnplugged = getBooleanExtra(EXTRA_UNTIL_UNPLUGGED, false))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val check = Runnable { update() }
    private val heartbeat: Runnable = object : Runnable {
        override fun run() {
            val timer = held ?: return
            // Also picks up a permission granted or revoked in the meantime.
            syncOverlay()
            record {
                val remaining = (timer.deadline - SystemClock.elapsedRealtime()) / 1000
                val interactive = getSystemService(PowerManager::class.java).isInteractive
                "heartbeat, lock held=${wakeLock.isHeld}, overlay=${overlay.isShown}, interactive=$interactive, ${remaining}s left"
            }
            handler.postDelayed(this, HEARTBEAT_MS)
        }
    }

    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var overlay: ScreenOverlay

    /** Timer last applied to the notification. It can lag behind [AwakeState.timer] while starts are queued. Main thread only. */
    private var held: Timer? = null

    /** Elapsed time at which the posted notification loses its reduce action or the session expires. */
    private var nextCheckAt = 0L
    private var inForeground = false
    private var lastStartId = 0

    /** The screen turning on and off, and the power supply changes. */
    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                // Ends whichever timer is running, even one this service has not applied yet.
                Intent.ACTION_SCREEN_OFF -> {
                    val stop = AwakeState.timer != null && SettingsStore.from(context).stopOnScreenOff
                    record { "screen off, stopping=$stop" }
                    if (stop) awakeTimer().stop()
                }

                // The handler may have been delayed by deep sleep while the screen was off: catch up.
                Intent.ACTION_SCREEN_ON -> {
                    record { "screen on" }
                    update()
                }

                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> refreshEndTime()

                // Delivered right away once registered, as the battery state is a sticky broadcast.
                Intent.ACTION_BATTERY_CHANGED, Intent.ACTION_POWER_DISCONNECTED, PowerManager.ACTION_POWER_SAVE_MODE_CHANGED ->
                    checkPower()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun record(message: () -> String) = diagnostics.record { "service: ${message()}" }

    @Suppress("DEPRECATION")
    override fun onCreate() {
        super.onCreate()
        record { "created in process ${Process.myPid()}" }
        // ON_AFTER_RELEASE: once released, the screen stays on for the usual timeout instead of turning off at once.
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, WAKE_LOCK_TAG)
            .apply { setReferenceCounted(false) }
        overlay = ScreenOverlay(this)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        // System broadcasts are delivered to non exported receivers.
        ContextCompat.registerReceiver(this, systemReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val foregroundRequired = intent?.getBooleanExtra(EXTRA_FOREGROUND, false) == true
        record { "start #$startId, foreground required=$foregroundRequired, in foreground=$inForeground" }
        if (foregroundRequired) AwakeState.pendingForegroundStarts = (AwakeState.pendingForegroundStarts - 1).coerceAtLeast(0)
        // Required right away after `startForegroundService()`, even if the timer has been released since: stopping
        // before would crash the app. The notification shows the requested timer until update() applies the current one.
        val entersForeground = foregroundRequired || !inForeground
        if (entersForeground) {
            val requested = intent?.timer() ?: AwakeState.timer
            enterForeground(requested ?: Timer(deadline = SystemClock.elapsedRealtime(), endsAt = System.currentTimeMillis()))
        }
        // Every start displays the timer, even an unchanged one: e.g. to refresh the "+" and "−" actions after their
        // steps changed, or once "−" no longer applies. startForeground() has just done it.
        update(repost = !entersForeground)
        // Not restarted by the system: the timer is gone with the process.
        return START_NOT_STICKY
    }

    /**
     * Applies the current timer: the notification, the wake lock and the next check. Every signal ends up here, and the
     * remaining time is always computed on the `elapsedRealtime` clock, so a delayed check can't extend the timer.
     * @param repost whether to post the notification again even when the timer didn't change.
     */
    private fun update(repost: Boolean = false) {
        handler.removeCallbacks(check)
        val timer = AwakeState.timer
        if (timer == null) {
            // Released in the meantime. A later start (a new timer) keeps the service running.
            record { "no timer, stop #$lastStartId" }
            stopSelf(lastStartId)
            return
        }
        // Stops this service through the keeper.
        if (awakeTimer().expireIfDue()) {
            record { "expired" }
            return
        }
        if (repost || timer != held || SystemClock.elapsedRealtime() >= nextCheckAt) {
            getSystemService(NotificationManager::class.java).notify(DoseNotification.ID, notification(timer))
        }
        val now = SystemClock.elapsedRealtime()
        val remaining = timer.deadline - now
        // Posting can outlast a very short timer. Never request a wake lock with an expired timeout.
        if (remaining <= 0) {
            awakeTimer().end(timer.deadline)
            return
        }
        // The lock has its own timeout in case the service misses a callback. Handler delays use uptime, which
        // pauses during deep sleep. ACTION_SCREEN_ON rechecks the deadline against elapsedRealtime after waking.
        wakeLock.acquire(remaining)
        // The earlier action refresh only affects the UI. Always give the lock the full timeout above.
        handler.postDelayed(check, (nextCheckAt - now).coerceAtLeast(0L))
        handler.removeCallbacks(heartbeat)
        handler.postDelayed(heartbeat, HEARTBEAT_MS)
        syncOverlay()
        record { "holding the screen for ${remaining}ms, overlay=${overlay.isShown}" }
    }

    /** Ends the timer when the power supply no longer lets the screen be kept on, see [AwakeTimer.checkPower]. */
    private fun checkPower() {
        val limit = awakeTimer().checkPower() ?: return
        record { "stopped by the power supply: $limit" }
        toast(limit.message)
    }

    private fun syncOverlay() {
        val shown = overlay.isShown
        if (overlay.sync() != shown) record { if (shown) "overlay hidden" else "overlay shown" }
    }

    /** Reformat a live timer on every surface. A time zone change can leave the end timestamp itself unchanged. */
    private fun refreshEndTime() {
        val timer = AwakeState.timer ?: return
        if (timer.untilUnplugged) return
        AwakeState.timer = timer.withUpdatedWallTime(SystemDeviceClock)
        update(repost = true)
        if (AwakeState.timer != null) refreshShortcuts()
    }

    private fun notification(timer: Timer): Notification {
        val content = DoseNotification.build(this, timer)
        held = timer
        nextCheckAt = content.nextCheckAt
        return content.notification
    }

    private fun enterForeground(timer: Timer) {
        val notification = notification(timer)
        try {
            if (SDK_INT >= UPSIDE_DOWN_CAKE) {
                startForeground(DoseNotification.ID, notification, FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(DoseNotification.ID, notification)
            }
            inForeground = true
            record { "in the foreground" }
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException: the keeper normally reports it when starting the service. Nothing
            // can hold the screen reliably without a foreground service.
            diagnostics.warn("service: foreground not allowed", e)
            awakeTimer().stop()
        }
    }

    override fun onDestroy() {
        record { "destroyed, lock held=${wakeLock.isHeld}, timer=${AwakeState.timer}, held=$held" }
        handler.removeCallbacks(check)
        handler.removeCallbacks(heartbeat)
        overlay.hide()
        if (wakeLock.isHeld) wakeLock.release()
        unregisterReceiver(systemReceiver)
        // Stopped by the system rather than by the keeper: don't report a timer that nothing holds anymore. A newer timer
        // is kept, it restarts this service.
        if (held != null && AwakeState.timer == held) {
            AwakeState.timer = null
            refreshShortcuts()
        }
        super.onDestroy()
    }
}
