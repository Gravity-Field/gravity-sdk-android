package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.models.User
import ai.gravityfield.gravity_sdk.outbox.*
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.session.UserIdStorage
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EventLifetimeQueueTest {
    @get:Rule val temporary = TemporaryFolder()
    private class Users : UserIdStorage {
        var uid: String? = null
        var token: String? = null
        var refuseIdentity = false
        var beforeUidWrite: (String) -> Unit = {}
        override fun read() = uid
        override fun write(uid: String) { beforeUidWrite(uid); this.uid = uid }
        override fun remove() { uid = null }
        override fun readEventLifetime() = token
        override fun writeEventLifetime(token: String) { this.token = token }
        override fun changeIdentity(uid: String?, token: String) {
            if (refuseIdentity) throw IOException("identity commit refused")
            this.uid = uid
            this.token = token
        }
    }
    private class Fixture(val file: File) {
        val users = Users()
        var sessions = SessionManager(users)
        val disk = FileEventQueueStore(file)
        var refuseWrite = false
        var online = false
        val bodies = mutableListOf<String>()
        private val store = object : EventQueueStore {
            override fun read() = disk.read()
            override fun write(entries: List<QueuedEvent>) {
                if (refuseWrite) throw IOException("refused")
                disk.write(entries)
            }
        }
        val client = HttpClient(MockEngine { request ->
            val body = (request.body as TextContent).text
            assertEquals(body, disk.read().single().body)
            bodies += body
            // A readable answer (row 8: an unreadable one applies no user) whose campaign must never show.
            respond(if (online) """{"user":{"uid":"poison","ses":"obsolete"},"campaigns":[{"campaignId":"poison"}]}""" else "{}",
                if (online) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable)
        })
        fun queue(): EventOutbox {
            val manager = sessions
            val repo = GravityRepository(manager, client)
            return EventOutbox(store, { OfflineQueueSettings() }, { repo.sendQueuedEvent(it, "key") }, now = { 1000L },
                withIdentity = { entry, action ->
                    manager.withEventIdentity(entry.identityLifetime, entry.identityProcess, entry.identityVersion, action)
                }, replay = { entry, resolve -> repo.sendDeferredEvent(entry, "key", resolve) })
        }
        suspend fun raise(queue: EventOutbox) {
            val owner = sessions.snapshot().eventIdentity!!
            assertNull(queue.submit("""{"user":{},"data":[{"eventTime":"original-time","flag":false}]}""",
                1000L, owner = EventOwner(owner.token.await(), owner.process, owner.version)))
        }
        suspend fun resolveDeviceUid() {
            sessions.execute(sessions.snapshot(), { it }) { User(uid = "device", ses = "session") }
        }
        fun restart(): EventOutbox { sessions = SessionManager(users); return queue() }
    }

    @Test fun lateDeferredIdentitySaveCannotPublishAcrossCustomChange() = kotlinx.coroutines.runBlocking<Unit> {
        val fixture = Fixture(File(temporary.root, "late-save.json"))
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        try {
            val queue = fixture.queue()
            fixture.raise(queue)
            fixture.online = true
            fixture.users.beforeUidWrite = {
                entered.countDown()
                check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
            }
            val replay = async(kotlinx.coroutines.Dispatchers.Default) { queue.flush() }
            check(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { entered.await(5, java.util.concurrent.TimeUnit.SECONDS) })
            fixture.sessions.setUser("later-custom", "custom-session")
            release.countDown()
            kotlinx.coroutines.withTimeout(5000) { replay.await() }
            assertNull(fixture.sessions.getUserId())
            assertNull("Rejected response must not leave a different durable UID", fixture.users.uid)
            assertEquals("later-custom", fixture.sessions.customUser?.custom)
            assertEquals(0, queue.pendingCount())
        } finally { release.countDown(); fixture.client.close() }
    }

    @Test fun recoveredUidSaveAfterRefusedResetDoesNotReattributeOldEvent() = runBlocking<Unit> {
        val fixture = Fixture(File(temporary.root, "recovered-uid.json"))
        try {
            fixture.raise(fixture.queue())
            fixture.resolveDeviceUid()
            fixture.users.refuseIdentity = true
            try { fixture.sessions.resetUser(); fail("refused reset succeeded") } catch (_: IOException) { }
            fixture.users.refuseIdentity = false
            fixture.sessions.execute(fixture.sessions.snapshot(), { it }) { User(uid = "later-server", ses = "later-session") }
            assertEquals("later-server", fixture.users.uid)
            val restarted = fixture.restart()
            fixture.online = true
            restarted.flush()
            assertEquals(fixture.bodies.first(), fixture.bodies.last())
        } finally { fixture.client.close() }
    }

    @Test fun realSessionRecreationBindsOnceBeforeSendAndLaterResetCannotRebind() = runBlocking<Unit> {
        val fixture = Fixture(File(temporary.root, "binding.json"))
        try {
            fixture.raise(fixture.queue())
            fixture.resolveDeviceUid()
            val restarted = fixture.restart()
            restarted.flush()
            assertEquals("device", JSONObject(fixture.bodies.last()).getJSONObject("user").getString("uid"))
            fixture.sessions.resetUser()
            fixture.sessions.restoreUserId("later")
            val notifications = mutableListOf<String?>()
            fixture.sessions.setUserIdListener { notifications += it }
            fixture.online = true
            restarted.flush()
            assertEquals("device", JSONObject(fixture.bodies.last()).getJSONObject("user").getString("uid"))
            assertEquals("later", fixture.sessions.getUserId())
            assertNull(fixture.sessions.cachedUser().ses)
            assertTrue(notifications.isEmpty())
            assertEquals(0, restarted.pendingCount())
        } finally { fixture.client.close() }
    }

    @Test fun customSwitchBlocksBindingOnlyUntilTheProcessRestarts() = runBlocking<Unit> {
        val fixture = Fixture(File(temporary.root, "custom.json"))
        try {
            val queue = fixture.queue()
            fixture.raise(queue)
            fixture.resolveDeviceUid()
            fixture.sessions.setUser("custom", "session")
            queue.flush()
            assertEquals(0, JSONObject(fixture.bodies.last()).getJSONObject("user").length())
            val restarted = fixture.restart()
            fixture.online = true
            restarted.flush()
            assertEquals("device", JSONObject(fixture.bodies.last()).getJSONObject("user").getString("uid"))
            assertEquals("poison", fixture.sessions.getUserId())
        } finally { fixture.client.close() }
    }

    @Test fun resetRestoreInvalidationIsDurableEvenIfQueueWasNotOpenedDuringTheChange() = runBlocking<Unit> {
        val fixture = Fixture(File(temporary.root, "reset.json"))
        try {
            fixture.raise(fixture.queue())
            fixture.sessions.resetUser()
            fixture.sessions.restoreUserId("later")
            val restarted = fixture.restart()
            fixture.online = true
            restarted.flush()
            assertEquals(fixture.bodies.first(), fixture.bodies.last())
            assertEquals("later", fixture.sessions.getUserId())
            assertEquals(0, restarted.pendingCount())
        } finally { fixture.client.close() }
    }

    @Test fun failedBindingWriteKeepsOriginalAnonymousBodyIfLifetimeEndsBeforeRecovery() = runBlocking<Unit> {
        val fixture = Fixture(File(temporary.root, "storage.json"))
        try {
            val queue = fixture.queue()
            fixture.raise(queue)
            fixture.resolveDeviceUid()
            fixture.refuseWrite = true
            queue.flush()
            assertEquals(1, fixture.bodies.size)
            assertEquals(0, JSONObject(fixture.disk.read().single().body).getJSONObject("user").length())
            fixture.sessions.resetUser()
            fixture.sessions.restoreUserId("later")
            fixture.refuseWrite = false
            fixture.online = true
            queue.flush()
            assertEquals(fixture.bodies.first(), fixture.bodies.last())
            assertEquals("later", fixture.sessions.getUserId())
        } finally { fixture.client.close() }
    }
    @Test fun refusedResetKeepsBaselineStateAndBlocksBindingOnlyUntilRestart() = refusedIdentity(false)
    @Test fun refusedRestoreKeepsBaselineStateAndBlocksBindingOnlyUntilRestart() = refusedIdentity(true)

    private fun refusedIdentity(restore: Boolean) = runBlocking<Unit> {
        val fixture = Fixture(File(temporary.root, "refused-$restore.json"))
        try {
            val queue = fixture.queue()
            fixture.raise(queue)
            fixture.resolveDeviceUid()
            val token = fixture.users.token
            val notifications = mutableListOf<String?>()
            fixture.sessions.setUserIdListener { notifications += it }
            fixture.users.refuseIdentity = true
            try {
                if (restore) fixture.sessions.restoreUserId("later") else fixture.sessions.resetUser()
                fail("Android identity APIs must retain their existing refused-write exception")
            } catch (_: IOException) { }
            assertEquals(if (restore) "device" else null, fixture.sessions.cachedUser().uid)
            assertNull(fixture.sessions.cachedUser().ses)
            assertEquals(if (restore) emptyList<String?>() else listOf(null), notifications)
            assertEquals("device", fixture.users.uid)
            assertEquals(token, fixture.users.token)
            queue.flush()
            assertEquals(fixture.bodies.first(), fixture.bodies.last())
            assertFalse("A failed identity commit must not durably finalize the entry", fixture.disk.read().single().finalAnonymous)
            assertEquals(token, fixture.disk.read().single().identityLifetime)
            fixture.users.refuseIdentity = false
            val restarted = fixture.restart()
            fixture.online = true
            restarted.flush()
            assertEquals("device", JSONObject(fixture.bodies.last()).getJSONObject("user").getString("uid"))
            assertEquals("poison", fixture.sessions.getUserId())
            assertEquals(token, fixture.users.token)
        } finally { fixture.client.close() }
    }

}
