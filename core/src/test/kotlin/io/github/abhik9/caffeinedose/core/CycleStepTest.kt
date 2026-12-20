package io.github.abhik9.caffeinedose.core

import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class CycleStepTest {

    private val steps = listOf(CycleStep.Minutes(15), CycleStep.Minutes(60), CycleStep.WhileCharging)
    private val timer = Timer(deadline = 1L, endsAt = 1L)

    @Nested
    inner class Storage {
        @Test
        fun `steps are stored as text`() {
            assertEquals("15,60,charging", CycleStep.encode(steps))
            assertEquals(steps, CycleStep.decode("15,60,charging"))
        }

        @Test
        fun `decoded steps are ordered, without duplicates`() {
            assertEquals(steps, CycleStep.decode("charging,60,15,60"))
        }

        @Test
        fun `invalid steps are dropped, and none at all gives the default ones`() {
            assertEquals(listOf(CycleStep.Minutes(15)), CycleStep.decode("15,7,abc,,-5"))
            assertEquals(CycleStep.DEFAULT, CycleStep.decode(null))
            assertEquals(CycleStep.DEFAULT, CycleStep.decode("1,2,3"))
        }
    }

    @Nested
    inner class NextStep {
        @Test
        fun `without timer, the first step`() {
            assertEquals(CycleStep.Minutes(15), nextCycleStep(steps.reversed(), null, Duration.ZERO))
        }

        @Test
        fun `then the first step longer than what is left`() {
            assertEquals(CycleStep.Minutes(60), nextCycleStep(steps, timer, 15.minutes - 1.seconds))
            // Rounded up to the minute: a timer that has run for a while restarts the step it shortened under.
            assertEquals(CycleStep.Minutes(15), nextCycleStep(steps, timer, 9.minutes + 30.seconds))
        }

        @Test
        fun `while charging follows the longest timed step`() {
            assertEquals(CycleStep.WhileCharging, nextCycleStep(steps, timer, 60.minutes))
        }

        @Test
        fun `past the longest step, the timer stops`() {
            assertNull(nextCycleStep(steps, timer.copy(untilUnplugged = true), 24.minutes))
            assertNull(nextCycleStep(listOf(CycleStep.Minutes(15)), timer, 2.minutes * 60))
        }

        @Test
        fun `while charging alone is started, to tell why it is declined`() {
            assertEquals(CycleStep.WhileCharging, nextCycleStep(listOf(CycleStep.WhileCharging), null, Duration.ZERO))
        }
    }

    @Nested
    inner class Tap {
        private val keeper = FakeKeeper()
        private val clock = FakeClock()
        private val power = FakePower(pluggedIn = true)
        private var settings = TimerSettings.DEFAULT
        private val awake = AwakeTimer(keeper, clock, { settings }, power = power)

        @Test
        fun `toggles the default timer by default`() {
            assertIs<StartResult.Started>(awake.tap())
            assertEquals(TimerSettings.DEFAULT.initial, awake.remaining())
            assertEquals(StartResult.Stopped, awake.tap())
        }

        @Test
        fun `timed steps skip system power queries when charging is irrelevant`() {
            settings = settings.copy(cycle = steps)
            awake.tap()
            assertEquals(15.minutes, awake.remaining())
            awake.tap()
            assertEquals(60.minutes, awake.remaining())
            assertEquals(0, power.reads)
        }

        @Test
        fun `one snapshot per tap and only one charger check at the final step`() {
            var snapshots = 0
            val shortcuts = AwakeTimer(keeper, clock, {
                snapshots++
                settings.copy(cycle = steps)
            }, power)
            repeat(3) { shortcuts.tap() }
            assertEquals(3, snapshots)
            assertEquals(1, power.reads)
            assertTrue(keeper.held!!.untilUnplugged)
        }

        @Test
        fun `unplugged final step stops an active timer but explains an idle refusal`() {
            power.pluggedIn = false
            settings = settings.copy(cycle = listOf(CycleStep.WhileCharging))
            awake.start()
            assertEquals(StartResult.Stopped, awake.tap())
            assertEquals(StartResult.Declined(PowerLimit.UNPLUGGED), awake.tap())
        }

        @Test
        fun `a delayed expiry does not consume the next tap or toggle`() {
            awake.startUntilUnplugged()
            clock.advance(MAX_TIMER_DURATION)
            settings = settings.copy(cycle = steps)
            awake.tap()
            assertEquals(15.minutes, awake.remaining())
            clock.advance(15.minutes)
            awake.toggle()
            assertEquals(settings.initial, awake.remaining())
        }

        @Test
        fun `steps through longer timers, then stops`() {
            settings = TimerSettings.DEFAULT.copy(cycle = steps)
            awake.tap()
            assertEquals(15.minutes, awake.remaining())
            clock.advance(1.seconds)
            awake.tap()
            assertEquals(60.minutes, awake.remaining())
            awake.tap()
            assertTrue(keeper.held!!.untilUnplugged)
            assertEquals(StartResult.Stopped, awake.tap())
            assertNull(keeper.held)
        }
    }
}
