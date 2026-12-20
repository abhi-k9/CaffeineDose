package io.github.abhik9.caffeinedose

import android.content.Intent
import io.github.abhik9.caffeinedose.automation.timerCommand
import io.github.abhik9.caffeinedose.core.Automation
import io.github.abhik9.caffeinedose.core.Automation.EXTRA_DURATION
import io.github.abhik9.caffeinedose.core.TimerCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/** Exercise Android's actual Bundle types alongside the pure command parser tests. */
class AutomationIntentTest {
    @Test
    fun missingAndZeroUseTheDefaultButInvalidDurationsAreIgnored() {
        val start = Intent(Automation.ACTION_START)
        assertEquals(TimerCommand.Start(null), start.timerCommand())
        assertEquals(TimerCommand.Start(null), start.putExtra(EXTRA_DURATION, 0L).timerCommand())
        assertNull(start.putExtra(EXTRA_DURATION, "30").timerCommand())
        assertNull(start.putExtra(EXTRA_DURATION, null as String?).timerCommand())
    }

    @Test
    fun supportsBothIntegerSizesAndIgnoresUnusedExtras() {
        val intent = Intent(Automation.ACTION_START).putExtra(EXTRA_DURATION, 30)
        assertEquals(TimerCommand.Start(30.seconds), intent.timerCommand())
        intent.action = Automation.ACTION_UPDATE
        assertEquals(TimerCommand.Adjust((-10).seconds), intent.putExtra(EXTRA_DURATION, -10L).timerCommand())
        assertNull(intent.putExtra(EXTRA_DURATION, true).timerCommand())
        intent.action = Automation.ACTION_STOP
        assertEquals(TimerCommand.Stop, intent.timerCommand())
        intent.action = null
        assertNull(intent.timerCommand())
    }
}
