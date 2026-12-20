package io.github.abhik9.caffeinedose

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import io.github.abhik9.caffeinedose.awake.DoseActionReceiver
import io.github.abhik9.caffeinedose.awake.DoseNotification
import io.github.abhik9.caffeinedose.core.DurationSetting
import io.github.abhik9.caffeinedose.core.Timer
import io.github.abhik9.caffeinedose.settings.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Notification scheduling and PendingIntent identity need Android services but no Compose activity. */
class DoseNotificationTest {
    @Test
    fun notificationSchedulesOneActionChangeBeforeExpiry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val minutes = SettingsStore.from(context).minutes(DurationSetting.DECREMENT)
        val decrement = minutes * 60_000L
        val duration = decrement + 60_000L
        val timer = Timer(SystemClock.elapsedRealtime() + duration, System.currentTimeMillis() + duration)
        val early = DoseNotification.build(context, timer)
        assertEquals(timer.deadline - decrement, early.nextCheckAt)
        assertEquals(3, early.notification.actions.size)
        assertEquals(context.getString(R.string.action_reduce, minutes), early.notification.actions[1].title.toString())

        val short = Timer(SystemClock.elapsedRealtime() + decrement, System.currentTimeMillis() + decrement)
        val late = DoseNotification.build(context, short)
        assertEquals(short.deadline, late.nextCheckAt)
        assertEquals(2, late.notification.actions.size)
        val charging = DoseNotification.build(context, timer.copy(untilUnplugged = true))
        assertEquals(timer.deadline, charging.nextCheckAt)
        assertEquals(1, charging.notification.actions.size)
    }

    @Test
    fun differentNotificationDeadlinesHaveDifferentDismissalTokens() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = DoseActionReceiver.dismissIntent(context, 1000)
        val replacement = DoseActionReceiver.dismissIntent(context, 2000)
        assertNotEquals(first, replacement)
        assertEquals(first, DoseActionReceiver.dismissIntent(context, 1000))
    }
}
