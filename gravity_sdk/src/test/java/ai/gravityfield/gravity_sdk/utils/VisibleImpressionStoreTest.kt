package ai.gravityfield.gravity_sdk.utils

import java.io.File
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VisibleImpressionStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val namespaceNow = 1_767_225_600_000L + 30L * 86_400_000L

    @Test fun unsetClockLeavesEveryOtherNamespaceUntouched() {
        for (clock in listOf(10L * 86_400_000L, 1_767_225_600_000L - 1)) {
            val directory = temporary.newFolder()
            val modified = listOf(42_000L, namespaceNow - VisibleImpressionStore.DELIVERY_TTL_MILLIS, namespaceNow + 86_400_000L)
            val files = modified.mapIndexed { index, stamp ->
                File(directory, ('b' + index).toString().repeat(64) + ".json").apply {
                    writeText("[]"); assertTrue(setLastModified(stamp))
                }
            }

            VisibleImpressionStore(File(directory, "${"a".repeat(64)}.json"), now = { clock })

            files.zip(modified).forEach { (file, stamp) ->
                assertTrue(file.name, file.exists())
                assertEquals("No usable clock to restamp ${file.name}", stamp, file.lastModified())
            }
        }
    }

    @Test fun namespaceWrittenBeforeClockSyncGetsAFullTtlFromTheRestamp() {
        val other = namespaceFile('b', 42_000L)
        val current = File(temporary.root, "${"a".repeat(64)}.json")

        VisibleImpressionStore(current, now = { namespaceNow })

        assertTrue(other.exists())
        assertEquals(namespaceNow, other.lastModified())
        VisibleImpressionStore(current, now = { namespaceNow + VisibleImpressionStore.DELIVERY_TTL_MILLIS - 1 })
        assertTrue(other.exists())
        assertEquals("The TTL is not extended on every load", namespaceNow, other.lastModified())
        VisibleImpressionStore(current, now = { namespaceNow + VisibleImpressionStore.DELIVERY_TTL_MILLIS })
        assertFalse(other.exists())
    }

    @Test fun namespaceWithFutureModificationTimeIsRestamped() {
        val other = namespaceFile('b', namespaceNow + 86_400_000L)

        VisibleImpressionStore(File(temporary.root, "${"a".repeat(64)}.json"), now = { namespaceNow })

        assertTrue(other.exists())
        assertEquals(namespaceNow, other.lastModified())
    }

    @Test fun namespaceCleanupStartsAtTheFirstPlausibleClockReading() {
        val clock = 1_767_225_600_000L
        val past = namespaceFile('b', clock - 1)
        val future = namespaceFile('c', clock + 1)

        VisibleImpressionStore(File(temporary.root, "${"a".repeat(64)}.json"), now = { clock })

        for (file in listOf(past, future)) {
            assertTrue(file.name, file.exists())
            assertEquals(file.name, clock, file.lastModified())
        }
    }

    @Test fun namespaceCleanupKeepsUnrelatedFileNamesAndDirectories() {
        val old = namespaceNow - VisibleImpressionStore.DELIVERY_TTL_MILLIS
        val unrelated = listOf("notes.txt", "foo.json", "foo.json.tmp", "foo.json.corrupt", "${"b".repeat(63)}.json",
            "${"B".repeat(64)}.json", "${"b".repeat(64)}.json.bak").map { name ->
            temporary.newFile(name).apply { writeText("keep"); assertTrue(setLastModified(old)) }
        }
        val directory = temporary.newFolder("${"c".repeat(64)}.json").apply { assertTrue(setLastModified(old)) }
        val expired = namespaceFile('d', old)

        VisibleImpressionStore(File(temporary.root, "${"a".repeat(64)}.json"), now = { namespaceNow })

        (unrelated + directory).forEach { file ->
            assertTrue(file.name, file.exists())
            assertEquals(file.name, old, file.lastModified())
        }
        assertFalse(expired.exists())
    }

    @Test fun namespaceCleanupDoesNotRestampUnrelatedFiles() {
        val unrelated = listOf("notes.txt", "foo.json", "foo.json.tmp", "foo.json.corrupt").map { name ->
            temporary.newFile(name).apply { writeText("keep"); assertTrue(setLastModified(namespaceNow + 86_400_000L)) }
        }

        VisibleImpressionStore(File(temporary.root, "${"a".repeat(64)}.json"), now = { namespaceNow })

        unrelated.forEach { file ->
            assertTrue(file.exists())
            assertEquals(namespaceNow + 86_400_000L, file.lastModified())
        }
    }

    @Test fun otherNamespaceTemporaryAndQuarantinedFilesFollowTheSameTtl() {
        val old = namespaceNow - VisibleImpressionStore.DELIVERY_TTL_MILLIS
        val expired = listOf(".json.tmp", ".json.corrupt").map { namespaceFile('b', old, it) }
        val unsynced = listOf(".json.tmp", ".json.corrupt").map { namespaceFile('c', 42_000L, it) }

        VisibleImpressionStore(File(temporary.root, "${"a".repeat(64)}.json"), now = { namespaceNow })

        expired.forEach { assertFalse(it.name, it.exists()) }
        unsynced.forEach { file ->
            assertTrue(file.name, file.exists())
            assertEquals(file.name, namespaceNow, file.lastModified())
        }
    }

    @Test fun namespaceCleanupNeverTouchesTheCurrentLiveFile() {
        for (modified in listOf(42_000L, namespaceNow - VisibleImpressionStore.DELIVERY_TTL_MILLIS, namespaceNow + 86_400_000L)) {
            val directory = temporary.newFolder()
            val file = File(directory, "a".repeat(64) + ".json").apply {
                writeText("[]"); assertTrue(setLastModified(modified))
            }

            assertTrue(VisibleImpressionStore(file, now = { namespaceNow }).all().isEmpty())

            assertTrue(file.exists())
            assertEquals(modified, file.lastModified())
        }
    }

    @Test fun ownCorruptAndTmpExpireAtTtl() {
        val expired = namespaceNow - VisibleImpressionStore.DELIVERY_TTL_MILLIS - 1
        for (stamp in listOf(expired, namespaceNow - 1)) {
            val directory = temporary.newFolder()
            val live = File(directory, "a".repeat(64) + ".json").apply {
                writeText("[]"); assertTrue(setLastModified(expired))
            }
            val artifacts = listOf(".tmp", ".corrupt").map { suffix ->
                File(live.path + suffix).apply { writeText("[]"); assertTrue(setLastModified(stamp)) }
            }

            VisibleImpressionStore(live, now = { namespaceNow })

            assertTrue("The live queue is kept at any age", live.exists())
            assertEquals(expired, live.lastModified())
            artifacts.forEach { assertEquals(it.name, stamp != expired, it.exists()) }
        }
    }

    private fun namespaceFile(hash: Char, modified: Long, suffix: String = ".json"): File =
        temporary.newFile(hash.toString().repeat(64) + suffix).apply {
            writeText("[]")
            assertTrue(setLastModified(modified))
        }

    @Test fun corruptedAndIncompatibleFilesAreQuarantinedAndDoNotCrashStartup() {
        for (payload in listOf("garbage", "[{\"campaignId\":42}]")) {
            val file = File(temporary.root, "queue")
            file.writeText(payload)
            var reported = false
            val store = VisibleImpressionStore(file, onCorrupt = { reported = true })
            assertTrue(store.all().isEmpty())
            assertTrue(reported)
            assertFalse(file.exists())
            assertTrue(File(file.path + ".corrupt").exists())
        }
    }

    @Test fun newerSchemaFieldsDoNotDiscardValidEvents() {
        val file = File(temporary.root, "queue")
        val event = QueuedVisibleImpression(campaignId = "c", contentId = "content", identity = "u", urls = listOf("url"))
        file.writeText(Json { encodeDefaults = true }.encodeToString(listOf(event)).replaceFirst("{", "{\"futureField\":true,"))
        assertEquals(listOf(event), VisibleImpressionStore(file).all())
    }
    @Test fun siblingCleanupRetainsOneDayQueuesAndDeletesOnlySevenDayOldFiles() {
        val oneDayStamp = namespaceNow - VisibleImpressionStore.PROTECTION_MILLIS
        val oneDay = namespaceFile('b', oneDayStamp)
        val sevenDays = namespaceFile('c', namespaceNow - VisibleImpressionStore.DELIVERY_TTL_MILLIS)
        VisibleImpressionStore(File(temporary.root, "${"a".repeat(64)}.json"), now = { namespaceNow })
        assertTrue(oneDay.exists())
        assertEquals(oneDayStamp, oneDay.lastModified())
        assertFalse(sevenDays.exists())
    }

    @Test fun protectionReadersDoNotWaitForDiskMutation() {
        val store = VisibleImpressionStore(File(temporary.root, "queue"))
        val writing = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val thread = Thread {
            store.update {
                writing.countDown()
                check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                it
            }
        }
        thread.start()
        assertTrue(writing.await(5, java.util.concurrent.TimeUnit.SECONDS))
        try {
            val reader = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                assertFalse(reader.submit<Boolean> { store.blocks("c", "u") }.get(1, java.util.concurrent.TimeUnit.SECONDS))
            } finally { reader.shutdownNow() }
        } finally { release.countDown(); thread.join() }
    }

    @Test fun unknownIdentitySharesProtectionWithOtherAnonymousUsers() {
        val store = VisibleImpressionStore(File(temporary.root, "queue"))
        store.update { listOf(QueuedVisibleImpression(campaignId = "c", contentId = "content",
            identity = "unidentified", urls = listOf("url"))) }
        assertTrue(store.blocks("c", null))
        assertEquals(1, store.all().size) // Delivery still retains the original URL.
    }

    private fun legacyPayload() = """[{
        "id":"legacy-event","campaignId":"c","contentId":"content","identity":"custom:old",
        "user":{"uid":"unused-uid","custom":"old","ses":"unused-session",
            "attributes":{"email":"private@example.invalid","name":"Private Name"}},
        "urls":["https://example.com/wrimp?uid=old"],"createdAtMillis":${System.currentTimeMillis()}
    }]"""

    @Test fun durableWritesContainOnlyDeliveryMetadataWithoutUserAttributes() {
        val event = Json { ignoreUnknownKeys = true }.decodeFromString<List<QueuedVisibleImpression>>(legacyPayload()).single()
        val file = File(temporary.root, "queue")
        VisibleImpressionStore(file).update { listOf(event) }
        val persisted = file.readText()
        for (unused in listOf("user", "attributes", "unused-uid", "unused-session", "private@example.invalid", "Private Name")) {
            assertFalse("Unexpected persisted field/value: $unused", persisted.contains("\"$unused\""))
        }
        assertTrue(persisted.contains("custom:old"))
        assertTrue(persisted.contains("https://example.com/wrimp?uid=old"))
    }

    @Test fun legacyUserSnapshotIsIgnoredAndScrubbedDuringLoad() {
        val file = File(temporary.root, "queue").apply { writeText(legacyPayload()) }
        val store = VisibleImpressionStore(file)
        assertEquals("legacy-event", store.all().single().id)
        assertEquals(listOf("https://example.com/wrimp?uid=old"), store.all().single().urls)
        assertTrue(store.blocks("c", "custom:old"))
        assertFalse(file.readText().contains("attributes"))
        assertFalse(file.readText().contains("unused-session"))
        assertEquals(store.all(), VisibleImpressionStore(file).all())
    }

}
