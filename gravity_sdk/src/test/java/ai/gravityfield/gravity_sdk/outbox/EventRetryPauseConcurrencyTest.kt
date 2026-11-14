package ai.gravityfield.gravity_sdk.outbox

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class EventRetryPauseConcurrencyTest {
    @Test fun simultaneousSignalsNeverLoseTheForegroundWakeup() {
        val pause = EventRetryPause({ 0L }, { 0.5 })
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(250) {
                pause.failed(server = true)
                val start = CyclicBarrier(3)
                val network = pool.submit { start.await(); pause.networkRecovered() }
                val foreground = pool.submit { start.await(); pause.foregroundOrSettingsChanged() }
                start.await()
                network.get(5, TimeUnit.SECONDS); foreground.get(5, TimeUnit.SECONDS)
                assertEquals("Foreground signal must survive a concurrent network recovery", 0L, pause.remainingMillis())
            }
        } finally { pool.shutdownNow() }
    }
    @Test fun networkRecoveryRetainsServerBackoffButForegroundCanReleaseIt() {
        val pause = EventRetryPause({ 0L }, { 0.5 })
        pause.failed(server = true)
        pause.networkRecovered()
        assertEquals(5_000L, pause.remainingMillis())
        pause.foregroundOrSettingsChanged()
        assertEquals(0L, pause.remainingMillis())
    }
}
