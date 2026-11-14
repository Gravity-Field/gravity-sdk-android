package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.outbox.EventDeliveryResponse
import ai.gravityfield.gravity_sdk.outbox.EventOutbox
import ai.gravityfield.gravity_sdk.outbox.FileEventQueueStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineEventQueueStorageTest {
    @Test fun androidPrivateStoreRetainsExactBodyAcrossRestartAndClear() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.noBackupFilesDir, "event-queue-test-${UUID.randomUUID()}.json")
        val body = """{"user":{"uid":"original"},"data":[{"eventTime":"original-time"}]}"""
        try {
            val offline = EventOutbox(FileEventQueueStore(file), { OfflineQueueSettings() }, {
                assertEquals(body, FileEventQueueStore(file).read().single().body)
                throw IOException("local fake offline transport")
            })
            assertNull(offline.submit(body, "http://127.0.0.1/event", System.currentTimeMillis()))
            assertEquals(1, FileEventQueueStore(file).read().size)
            var delivered: String? = null
            val restarted = EventOutbox(FileEventQueueStore(file), { OfflineQueueSettings() }, {
                delivered = it.body; EventDeliveryResponse(204, "")
            })
            restarted.flush()
            assertEquals(body, delivered)
            assertTrue(FileEventQueueStore(file).read().isEmpty())
            val clearing = EventOutbox(FileEventQueueStore(file), { OfflineQueueSettings() }, { throw IOException("local fake offline") })
            clearing.submit(body, "http://127.0.0.1/event", System.currentTimeMillis())
            clearing.clear()
            assertTrue(FileEventQueueStore(file).read().isEmpty())
        } finally {
            file.delete()
            File(file.path + ".tmp").delete()
        }
    }
}
