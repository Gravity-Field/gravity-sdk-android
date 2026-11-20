package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import android.app.ActivityManager
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** A6 (decision В1): only the app's main process owns the offline event queue. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EventQueueProcessTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private val defaultCommandLine = EventQueueProcess.readCommandLine

    @After fun cleanup() {
        EventQueueProcess.readCommandLine = defaultCommandLine
        EventQueueProcess.resetForTests()
    }

    /** API < 28 with no entry of this pid in ActivityManager: the name comes from [cmdline]. */
    private fun commandLineOnly(cmdline: String) {
        val manager = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        Shadows.shadowOf(manager).setProcesses(emptyList())
        EventQueueProcess.readCommandLine = { cmdline.toByteArray() }
        EventQueueProcess.resetForTests()
    }

    @Test fun mainProcessIsTheApplicationProcess() {
        assertTrue(EventQueueProcess.isMain(ctx) { ctx.applicationInfo.processName })
    }

    @Test fun colonProcessIsNotMain() {
        assertFalse(EventQueueProcess.isMain(ctx) { ctx.applicationInfo.processName + ":push" })
    }

    @Test fun unknownNameCountsAsMain() {
        assertTrue(EventQueueProcess.isMain(ctx) { null })
    }

    @Test fun currentProcessIsTheMainOne() {
        EventQueueProcess.resetForTests()
        assertEquals(ctx.applicationInfo.processName, EventQueueProcess.currentProcessName(ctx))
        assertTrue(EventQueueProcess.isMain(ctx))
    }

    @Config(sdk = [21])
    @Test fun currentProcessNameBeforeApi28FindsItsOwnPid() {
        EventQueueProcess.resetForTests()
        assertEquals(ctx.applicationInfo.processName, EventQueueProcess.currentProcessName(ctx))
    }

    @Config(sdk = [21])
    @Test fun withoutActivityManagerEntryTheNameComesFromCommandLine() {
        commandLineOnly(ctx.applicationInfo.processName + ":push\u0000")
        assertEquals(ctx.applicationInfo.processName + ":push", EventQueueProcess.currentProcessName(ctx))
        assertFalse(EventQueueProcess.isMain(ctx))
        commandLineOnly(ctx.applicationInfo.processName + "\u0000")
        assertTrue(EventQueueProcess.isMain(ctx))
    }

    /** argv may cut the name short: a prefix of the main process name from cmdline counts as main. */
    @Config(sdk = [21])
    @Test fun truncatedCommandLineNameCountsAsMain() {
        val main = ctx.applicationInfo.processName
        commandLineOnly(main.dropLast(2) + "\u0000")
        assertEquals(main.dropLast(2), EventQueueProcess.currentProcessName(ctx))
        assertTrue(EventQueueProcess.isMain(ctx))
        commandLineOnly("$main:pu\u0000")
        assertFalse("A cut secondary name is not a prefix of the main one", EventQueueProcess.isMain(ctx))
        // A prefix that did not come from cmdline is not taken for a cut name.
        assertFalse(EventQueueProcess.isMain(ctx) { main.dropLast(2) })
    }

    @Test fun mainNameFallsBackToPackageName() {
        val info = ctx.applicationInfo
        val previous = info.processName
        info.processName = null
        try {
            assertTrue(EventQueueProcess.isMain(ctx) { ctx.packageName })
            assertFalse(EventQueueProcess.isMain(ctx) { ctx.packageName + ":push" })
        } finally { info.processName = previous }
    }

    @Test fun commandLineGivesTheNameUpToTheFirstNul() {
        assertEquals("com.app:push", EventQueueProcess.nameFromCommandLine("com.app:push\u0000\u0000".toByteArray()))
        assertEquals("com.app", EventQueueProcess.nameFromCommandLine("com.app\u0000--flag\u0000".toByteArray()))
        assertNull(EventQueueProcess.nameFromCommandLine(ByteArray(0)))
        assertNull(EventQueueProcess.nameFromCommandLine("\u0000\u0000".toByteArray()))
    }

    /** P9: a queue that is not this process's never reads or writes its store. */
    @Test fun queueOfAnotherProcessNeverTouchesItsStore() = runBlocking {
        val store = object : EventQueueStore {
            var touched = 0
            override fun read(): List<QueuedEvent> { touched++; return listOf(queued("""{"stored":1}""")) }
            override fun write(entries: List<QueuedEvent>) { touched++ }
            override fun clear() { touched++ }
            override fun files(): Set<String> { touched++; return emptySet() }
        }
        val sent = mutableListOf<String>()
        val reports = mutableListOf<QueueReport>()
        val outbox = EventOutbox(store, { OfflineQueueSettings() }, { sent += it.body; status(503) },
            onReport = { reports += it }, ownsQueue = false)
        val scope = CoroutineScope(Dispatchers.IO)
        try {
            outbox.start(scope)
            assertNull(outbox.reserve("""{"r":1}""", 1_000L, outbox.epoch))
            assertNull(outbox.submit("""{"online":1}""", 1_000L))
            assertEquals(0, outbox.pendingCount())
            outbox.flush()
            outbox.clear()
            outbox.wake()
            Thread.sleep(200)
        } finally { scope.cancel() }
        assertEquals("One online attempt, nothing from the store", listOf("""{"online":1}"""), sent)
        assertEquals(0, store.touched)
        assertNull("No pause without a queue", outbox.pauseKind())
        assertEquals("The failure is reported as one outside the queue", listOf(QueueReport.ServerIncident(503, null)), reports)
    }
}
