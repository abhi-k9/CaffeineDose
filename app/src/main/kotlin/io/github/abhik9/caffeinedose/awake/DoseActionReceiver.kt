package io.github.abhik9.caffeinedose.awake

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.abhik9.caffeinedose.awakeTimer
import io.github.abhik9.caffeinedose.diagnostics.diagnostics
import io.github.abhik9.caffeinedose.system.reportBlocked

/**
 * Handles the notification actions. Not exported: only reachable through the app's own [PendingIntent]s.
 */
class DoseActionReceiver : BroadcastReceiver() {

    companion object {
        private const val EXTRA_DEADLINE = "io.github.abhik9.caffeinedose.extra.DEADLINE"
        const val ACTION_EXTEND = "io.github.abhik9.caffeinedose.dose.EXTEND"
        const val ACTION_REDUCE = "io.github.abhik9.caffeinedose.dose.REDUCE"
        const val ACTION_STOP = "io.github.abhik9.caffeinedose.dose.STOP"

        /** The notification has been dismissed by the user, see [dismissIntent]. */
        private const val ACTION_DISMISSED = "io.github.abhik9.caffeinedose.dose.DISMISSED"

        private fun intent(context: Context, action: String) = Intent(context, DoseActionReceiver::class.java).setAction(action)

        fun pendingIntent(context: Context, action: String): PendingIntent =
            PendingIntent.getBroadcast(context, 0, intent(context, action), PendingIntent.FLAG_IMMUTABLE)

        /**
         * Android excludes extras when matching pending intents. Include the deadline in the identity so a dismissal
         * already in flight still carries the deadline of the notification the user actually dismissed.
         */
        fun dismissIntent(context: Context, deadline: Long): PendingIntent = PendingIntent.getBroadcast(
            context,
            0,
            intent(context, ACTION_DISMISSED)
                .setData(Uri.fromParts("caffeinedose", deadline.toString(), null))
                .putExtra(EXTRA_DEADLINE, deadline),
            PendingIntent.FLAG_IMMUTABLE,
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        context.diagnostics.record { "notification: ${intent.action}" }
        val timer = context.awakeTimer()
        when (intent.action) {
            ACTION_EXTEND -> context.reportBlocked(timer.extend())
            ACTION_REDUCE -> context.reportBlocked(timer.reduce())
            ACTION_STOP -> timer.stop()
            // Only ends the timer the dismissed notification was showing, never a newer one.
            ACTION_DISMISSED -> timer.end(intent.getLongExtra(EXTRA_DEADLINE, 0L))
        }
    }
}
