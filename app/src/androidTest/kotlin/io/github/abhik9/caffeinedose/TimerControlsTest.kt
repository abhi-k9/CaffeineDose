package io.github.abhik9.caffeinedose

import android.os.SystemClock
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import io.github.abhik9.caffeinedose.awake.DoseActionReceiver
import io.github.abhik9.caffeinedose.awake.DoseNotification
import io.github.abhik9.caffeinedose.core.DurationSetting
import io.github.abhik9.caffeinedose.core.Timer
import io.github.abhik9.caffeinedose.settings.SettingsStore
import io.github.abhik9.caffeinedose.system.durationText
import io.github.abhik9.caffeinedose.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test

class TimerControlsTest {
    @get:Rule
    val screen = createAndroidComposeRule<MainActivity>()

    @Test
    fun fullDayDraftSurvivesRecreationAndRejectsAnExtraMinute() {
        val activity = screen.activity
        val hourLabel = activity.getString(R.string.hours_label)
        val minuteLabel = activity.getString(R.string.minutes_label)
        val fullDay = durationText(activity.resources.configuration.locales[0], 24 * 60)
        val start = activity.getString(R.string.action_start, fullDay)

        screen.onNodeWithText(minuteLabel).performTextReplacement("0")
        screen.onNodeWithText(hourLabel).performTextReplacement("24")
        screen.onNodeWithText(start).assertIsEnabled()
        screen.activityRule.scenario.recreate()
        screen.onNodeWithText(start).assertIsEnabled()

        screen.onNodeWithText(minuteLabel).performTextReplacement("1")
        screen.onNodeWithText(activity.getString(R.string.duration_range)).assertExists()
        screen.onNode(hasClickAction() and hasText(activity.getString(R.string.start_timer_title))).assertIsNotEnabled()
    }

    @Test
    fun malformedTimerDraftCannotStartThePreviousDurationAndAPresetRecovers() {
        val activity = screen.activity
        val minutes = screen.onNodeWithText(activity.getString(R.string.minutes_label))
        val hours = screen.onNodeWithText(activity.getString(R.string.hours_label))
        val start = hasClickAction() and hasText(activity.getString(R.string.start_timer_title))
        val preset = durationText(activity.resources.configuration.locales[0], 15)

        hours.performTextReplacement("1")
        for (invalid in listOf("120", "1.5", "-1", "9999999999999")) {
            minutes.performTextReplacement(invalid)
            minutes.assertTextContains(invalid)
            screen.onNode(start).assertIsNotEnabled()
        }
        minutes.performTextReplacement("")
        screen.onNodeWithText(activity.getString(R.string.action_start, durationText(activity.resources.configuration.locales[0], 60)))
            .assertIsEnabled()
        hours.performTextReplacement("1.5")
        screen.onNode(start).assertIsNotEnabled()
        screen.onNodeWithText(preset).performScrollTo().performClick().assertIsSelected()
        // Older Android versions may return focus to the first editor after a preset is selected.
        hours.assertTextContains("0").assertIsNotFocused()
        minutes.assertTextContains("15").assertIsNotFocused()
        screen.onNodeWithText(activity.getString(R.string.action_start, preset)).assertIsEnabled()
    }

    @Test
    fun settingsValidateTheEntirePastedNumber() {
        val title = screen.activity.getString(R.string.settings_initial)
        screen.onNodeWithText(title).performScrollTo().performClick()
        val field = screen.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        val ok = screen.onNodeWithText(screen.activity.getString(android.R.string.ok))
        for (invalid in listOf("1.5", "-10", "10000")) {
            field.performTextReplacement(invalid)
            screen.onNodeWithText(invalid).assertExists()
            ok.assertIsNotEnabled()
        }
        field.performTextReplacement("15")
        ok.assertIsEnabled()
    }

    @Test
    fun clearingDiagnosticsCanBeCancelledAfterRotation() {
        val title = screen.activity.getString(R.string.diagnostics_clear_title)
        val clear = screen.activity.getString(R.string.diagnostics_clear)
        val cancel = screen.activity.getString(android.R.string.cancel)
        // Debug builds record startup events. Wait for the writer to publish the first file size.
        screen.waitUntil(5000) { screen.onAllNodes(hasText(clear)).fetchSemanticsNodes().isNotEmpty() }
        screen.onNodeWithText(clear).performScrollTo().performClick()
        screen.onNodeWithText(title).assertExists()
        screen.activityRule.scenario.recreate()
        screen.onNodeWithText(title).assertExists()
        screen.onNode(hasText(cancel) and hasAnyAncestor(isDialog())).performClick()
        screen.onNodeWithText(title).assertDoesNotExist()
        screen.onNodeWithText(clear).assertExists()
    }

    @Test
    fun notificationSchedulesOneActionChangeBeforeExpiry() {
        val activity = screen.activity
        val minutes = SettingsStore.from(activity).minutes(DurationSetting.DECREMENT)
        val decrement = minutes * 60_000L
        val duration = decrement + 60_000L
        val timer = Timer(SystemClock.elapsedRealtime() + duration, System.currentTimeMillis() + duration)
        val early = DoseNotification.build(activity, timer)
        assertEquals(timer.deadline - decrement, early.nextCheckAt)
        assertEquals(3, early.notification.actions.size)
        assertEquals(activity.getString(R.string.action_reduce, minutes), early.notification.actions[1].title.toString())

        val short = Timer(SystemClock.elapsedRealtime() + decrement, System.currentTimeMillis() + decrement)
        val late = DoseNotification.build(activity, short)
        assertEquals(short.deadline, late.nextCheckAt)
        assertEquals(2, late.notification.actions.size)
        val charging = DoseNotification.build(activity, timer.copy(untilUnplugged = true))
        assertEquals(timer.deadline, charging.nextCheckAt)
        assertEquals(1, charging.notification.actions.size)
    }

    @Test
    fun differentNotificationDeadlinesHaveDifferentDismissalTokens() {
        val activity = screen.activity
        val first = DoseActionReceiver.dismissIntent(activity, 1000)
        val replacement = DoseActionReceiver.dismissIntent(activity, 2000)
        assertNotEquals(first, replacement)
        assertEquals(first, DoseActionReceiver.dismissIntent(activity, 1000))
    }
}
