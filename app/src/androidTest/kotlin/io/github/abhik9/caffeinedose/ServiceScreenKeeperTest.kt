package io.github.abhik9.caffeinedose

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import io.github.abhik9.caffeinedose.awake.AwakeState
import io.github.abhik9.caffeinedose.awake.ServiceScreenKeeper
import io.github.abhik9.caffeinedose.core.Timer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Control service delivery so a second command can arrive before Android delivers the first start. */
class ServiceScreenKeeperTest {
    private class TestContext(context: Context) : ContextWrapper(context) {
        var accept = false
        var stopped = false

        override fun startForegroundService(service: Intent): ComponentName? = if (accept) service.component else null
        override fun startService(service: Intent): ComponentName = throw SecurityException()
        override fun stopService(name: Intent): Boolean {
            stopped = true
            return true
        }
    }

    @Test
    fun failedRequestsPreserveStateAndAnEarlyStopDefersShutdown() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = TestContext(instrumentation.targetContext)
        val keeper = ServiceScreenKeeper(context)
        val timer = Timer(deadline = 1000L, endsAt = 2000L)
        instrumentation.runOnMainSync {
            val original = AwakeState.timer
            val pending = AwakeState.pendingForegroundStarts
            try {
                AwakeState.timer = null
                AwakeState.pendingForegroundStarts = 0
                assertFalse(keeper.hold(timer))
                assertNull(keeper.current())
                assertEquals(0, AwakeState.pendingForegroundStarts)

                context.accept = true
                assertTrue(keeper.hold(timer))
                assertFalse(keeper.hold(timer.copy(deadline = 3000L)))
                assertEquals(timer, keeper.current())
                assertEquals(1, AwakeState.pendingForegroundStarts)

                keeper.release()
                assertNull(keeper.current())
                assertFalse(context.stopped)
            } finally {
                AwakeState.timer = original
                AwakeState.pendingForegroundStarts = pending
            }
        }
    }
}
