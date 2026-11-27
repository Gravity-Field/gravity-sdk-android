package ai.gravityfield.gravity_sdk.outbox

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class EventQueuePauseTest {
    @Test fun aNewConfigurationPauseDoesNotInheritOverloadProtection() {
        var tick = 0L
        val p = EventQueuePause({ tick }, { 0.5 })
        p.server(overload = true)
        assertTrue(p.isServerOverload)
        assertEquals(5_000L, p.remainingMillis())
        tick = 1_000L
        p.configuration()
        assertEquals(PauseKind.CONFIGURATION, p.kind)
        assertEquals(60_000L, p.remainingMillis())
        assertFalse(p.isServerOverload)
    }

    @Test fun overloadProtectionEndsWithTheConfigurationPause() {
        for ((end, expected) in listOf("timer" to 120_000L, "flush" to 120_000L,
                "configuration" to 120_000L, "clear" to 60_000L)) {
            var tick = 0L
            val p = EventQueuePause({ tick }, { 0.5 })
            p.configuration()
            tick = 1_000L
            p.server(overload = true)
            assertEquals(PauseKind.CONFIGURATION, p.kind)
            assertTrue(p.isServerOverload)
            assertEquals(59_000L, p.remainingMillis())
            when (end) {
                "timer" -> tick = 60_000L
                "flush" -> assertTrue(p.liftForFlush())
                "configuration" -> p.configurationChanged()
                "clear" -> p.liftClientPauses()
            }
            assertNull(p.kind)
            assertFalse(p.isServerOverload)
            p.configuration()
            assertEquals(end, expected, p.remainingMillis())
            assertFalse("A new pause must not inherit overload protection: $end", p.isServerOverload)
        }
    }

    private var t = 0L
    private fun pause(random: () -> Double = { 0.5 }) = EventQueuePause({ t }, random)

    @Test fun laddersAndCaps() {
        val p = pause()
        listOf(5_000L, 15_000, 45_000, 120_000, 300_000, 900_000, 900_000).forEach {
            p.network(); assertEquals(it, p.remainingMillis()); assertEquals(PauseKind.NETWORK, p.kind); t += it
        }
        assertNull(p.kind)
        val s = pause()
        listOf(5_000L, 15_000, 45_000, 120_000, 300_000, 900_000, 1_800_000, 1_800_000).forEach {
            s.server(); assertEquals(it, s.remainingMillis()); assertEquals(PauseKind.SERVER, s.kind); t += it
        }
        val top = pause(random = { 0.999 })
        repeat(7) { top.server(); t += top.remainingMillis() }
        top.server()
        assertEquals("The server cap holds with jitter", 1_800_000L, top.remainingMillis())
    }

    @Test fun jitterBoundsAreFlutters() {
        for ((random, expected) in listOf(0.0 to 4_000L, 0.5 to 5_000L, 0.999999 to 6_000L)) {
            val network = pause { random }
            network.network()
            assertEquals(expected, network.remainingMillis())
            val server = pause { random }
            server.server()
            assertEquals(expected, server.remainingMillis())
        }
        // The network ladder has no cap: 15 min + 20 % (P21).
        val network = pause { 0.999999 }
        repeat(5) { network.network(); t += network.remainingMillis() }
        network.network()
        assertEquals(1_080_000L, network.remainingMillis())
    }

    @Test fun recoveryEndsOnlyNetworkPause() {
        val p = pause(); p.server(); p.networkRecovered()
        assertEquals(5_000L, p.remainingMillis())
        assertEquals(PauseKind.SERVER, p.kind)
        val n = pause(); n.network(); n.networkRecovered()
        assertEquals(0L, n.remainingMillis())
        assertNull(n.kind)
    }

    @Test fun recoveryRestartsTheNetworkLadderButNotTheServerLadder() {
        val n = pause()
        n.network(); t += 5_000
        n.network(); assertEquals(15_000L, n.remainingMillis())
        n.networkRecovered()
        n.network(); assertEquals("Recovery restarts the network ladder", 5_000L, n.remainingMillis())

        val s = pause()
        s.server(); t += 5_000
        s.networkRecovered()
        s.server(); assertEquals("Recovery does not touch the server ladder", 15_000L, s.remainingMillis())
    }

    @Test fun deliveredRestartsNetworkAndServerLadders() {
        val p = pause()
        p.server(); t += 5_000
        p.server(); t += 15_000
        p.delivered()
        p.server(); assertEquals(5_000L, p.remainingMillis()); t += 5_000
        p.network(); t += 5_000
        p.network(); t += 15_000
        p.delivered()
        p.network(); assertEquals(5_000L, p.remainingMillis())
    }

    @Test fun serverAnswerReplacesALongerNetworkPause() {
        val p = pause()
        repeat(5) { p.network(); t += p.remainingMillis() }
        p.network()
        assertEquals(900_000L, p.remainingMillis())
        p.server()
        assertEquals("A server answer always replaces a network pause (P11)", PauseKind.SERVER, p.kind)
        assertEquals(5_000L, p.remainingMillis())
        p.networkRecovered()
        assertEquals("The network signal no longer ends it", 5_000L, p.remainingMillis())
    }

    @Test fun aNewPauseNeverShortensALongerOneOfAnotherKind() {
        val p = pause()
        repeat(6) { p.server(); t += p.remainingMillis() }
        p.server()
        assertEquals(1_800_000L, p.remainingMillis())
        p.network()
        assertEquals(PauseKind.SERVER, p.kind)
        assertEquals(1_800_000L, p.remainingMillis())
        // A network pause that ends later wins, with its kind.
        val q = pause()
        q.server(); t += 5_000
        repeat(5) { q.network(); t += q.remainingMillis() }
        q.server()
        assertEquals(15_000L, q.remainingMillis())
        q.network()
        assertEquals(PauseKind.NETWORK, q.kind)
        assertEquals(900_000L, q.remainingMillis())
    }

    @Test fun aRunningPauseOfTheSameKindKeepsItsStepAndEnd() {
        val p = pause()
        p.server(); t += 1_000
        p.server()
        assertEquals(4_000L, p.remainingMillis())
        t += 4_000
        p.server()
        assertEquals("The step moved once", 15_000L, p.remainingMillis())
    }

    @Test fun liftForFlushEndsNetworkAndServerPausesAndKeepsTheirSteps() {
        val p = pause()
        p.server(); t += 5_000
        p.server()
        assertTrue(p.liftForFlush())
        assertNull(p.kind)
        assertEquals(0L, p.remainingMillis())
        p.server()
        assertEquals(45_000L, p.remainingMillis())
        val n = pause()
        n.network()
        assertTrue(n.liftForFlush())
        assertNull(n.kind)
        n.network()
        assertEquals(15_000L, n.remainingMillis())
    }

    @Test fun clockMovedBackLeavesAtMostTheCap() {
        val p = pause(random = { 0.999 })
        repeat(7) { p.server(); t += p.remainingMillis() }
        p.server()
        assertEquals(1_800_000L, p.remainingMillis())
        t -= 86_400_000L
        assertEquals("What is left after the clock moved back is capped", 1_800_000L, p.remainingMillis())
        assertEquals(PauseKind.SERVER, p.kind)
        t += 1_800_000L
        assertNull(p.kind)

        val n = pause()
        n.network()
        t -= 86_400_000L
        assertEquals(3_600_000L, n.remainingMillis())
    }

    @Test fun simultaneousSignalsAreNotLost() {
        // Ported from EventRetryPauseConcurrencyTest: recovery signals raised on other threads
        // while the owner holds a pause are all applied, and a signal seen before a new failure
        // cannot end that failure's pause.
        val p = EventQueuePause({ 0L }, { 0.5 })
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(250) {
                p.network()
                val start = CyclicBarrier(3)
                val first = pool.submit { start.await(); p.networkRecovered() }
                val second = pool.submit { start.await(); p.networkRecovered() }
                start.await()
                first.get(5, TimeUnit.SECONDS); second.get(5, TimeUnit.SECONDS)
                assertEquals("A concurrent recovery must end the network pause", 0L, p.remainingMillis())
                assertNull(p.kind)
                p.networkRecovered()
                p.network()
                assertEquals("An earlier signal must not end a later pause", 5_000L, p.remainingMillis())
                p.networkRecovered()
            }
            // A configuration change raised on another thread at the same time as a recovery:
            // both are applied, and neither ends a pause that starts after them.
            repeat(250) { round ->
                if (round % 2 == 0) p.network() else p.configuration()
                val start = CyclicBarrier(3)
                val first = pool.submit { start.await(); p.configurationChanged() }
                val second = pool.submit { start.await(); p.networkRecovered() }
                start.await()
                first.get(5, TimeUnit.SECONDS); second.get(5, TimeUnit.SECONDS)
                assertNull("Concurrent signals must end a network or configuration pause", p.kind)
                p.configurationChanged()
                p.configuration()
                assertEquals("An earlier signal must not end a later pause", PauseKind.CONFIGURATION, p.kind)
                p.configurationChanged()
                assertNull(p.kind)
            }
        } finally { pool.shutdownNow() }
    }

    @Test fun configurationLadderAndCap() {
        val p = pause()
        listOf(60_000L, 120_000, 300_000, 900_000, 1_800_000, 3_600_000, 3_600_000).forEach {
            p.configuration(); assertEquals(it, p.remainingMillis()); assertEquals(PauseKind.CONFIGURATION, p.kind); t += it
        }
        val top = pause(random = { 0.999 })
        repeat(6) { top.configuration(); t += top.remainingMillis() }
        top.configuration()
        assertEquals("The configuration cap holds with jitter", 3_600_000L, top.remainingMillis())
        val low = pause(random = { 0.0 })
        low.configuration()
        assertEquals(48_000L, low.remainingMillis())
    }

    @Test fun retryAfterWaitsExactlyAndNeverShortens() {
        val p = pause(random = { 0.999 })
        p.retryAfter(120_000)
        assertEquals("Retry-After has no jitter", 120_000L, p.remainingMillis())
        assertEquals(PauseKind.RETRY_AFTER, p.kind)
        p.retryAfter(10_000)
        assertEquals("A shorter Retry-After does not shorten the running one", 120_000L, p.remainingMillis())
        t += 10_000
        p.retryAfter(200_000)
        assertEquals("A later Retry-After extends it", 200_000L, p.remainingMillis())
        p.server(); p.configuration()
        assertEquals(PauseKind.RETRY_AFTER, p.kind)
        assertEquals(200_000L, p.remainingMillis())
        p.networkRecovered(); p.configurationChanged()
        assertEquals("Recovery and a new configuration keep a Retry-After pause", PauseKind.RETRY_AFTER, p.kind)
        t += 200_000
        assertNull(p.kind)

        val n = pause()
        n.network(); repeat(5) { t += n.remainingMillis(); n.network() }
        n.retryAfter(1_000)
        assertEquals("A Retry-After answer replaces a network pause", PauseKind.RETRY_AFTER, n.kind)
        assertEquals(1_000L, n.remainingMillis())
    }

    @Test fun liftForFlushRespectsRetryAfterAndEndsConfiguration() {
        val p = pause()
        p.retryAfter(60_000)
        assertFalse(p.liftForFlush())
        assertEquals(PauseKind.RETRY_AFTER, p.kind)
        assertEquals(60_000L, p.remainingMillis())
        t += 60_000

        p.configuration(); t += p.remainingMillis()
        p.configuration()
        assertEquals(120_000L, p.remainingMillis())
        assertTrue(p.liftForFlush())
        assertNull(p.kind)
        p.configuration()
        assertEquals("The configuration ladder keeps its step", 300_000L, p.remainingMillis())
    }

    @Test fun configurationChangeEndsNetworkAndConfigurationPausesOnly() {
        val p = pause()
        p.configuration(); t += p.remainingMillis()
        p.configuration()
        p.configurationChanged()
        assertNull(p.kind)
        p.configuration()
        assertEquals("Only a delivery restarts the configuration ladder", 300_000L, p.remainingMillis())
        t += 300_000

        p.network(); t += p.remainingMillis(); p.network()
        assertEquals(15_000L, p.remainingMillis())
        p.configurationChanged()
        assertNull(p.kind)
        p.network()
        assertEquals("A new route restarts the network ladder", 5_000L, p.remainingMillis())
        t += 5_000

        p.server()
        p.configurationChanged()
        assertEquals("A server pause stays", PauseKind.SERVER, p.kind)
        t += 5_000
        p.delivered()
        p.configuration()
        assertEquals("A delivery restarts the configuration ladder", 60_000L, p.remainingMillis())
    }
}
