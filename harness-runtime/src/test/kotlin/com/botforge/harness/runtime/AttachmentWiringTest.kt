package com.botforge.harness.runtime

import com.botforge.harness.core.Attachment
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.RunRecord
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.RunState
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.TaskStore
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ATTACH_WIRING_REPLY: String = "attachment wiring reply"
private const val ATTACH_WIRING_MARKER: String = "custom-store-marker-9f3a"
private const val ATTACH_WIRING_HEADER: String = "[附件]"
private const val ATTACH_WIRING_ATTACHMENT_ID: String = "att-wiring-1"

private class AttachWiringGateway(private val reply: String) : ModelGateway {

    val requests: MutableList<ModelRequest> = CopyOnWriteArrayList()

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        requests.add(request)
        emit(ModelStreamEvent.TextDelta(reply))
        emit(ModelStreamEvent.Done)
    }
}

private class AttachWiringTaskStore : TaskStore {

    private val records = ConcurrentHashMap<String, RunRecord>()

    override suspend fun create(run: RunRecord) {
        records[run.runId] = run
    }

    override suspend fun update(run: RunRecord) {
        records[run.runId] = run
    }

    override suspend fun get(runId: String): RunRecord? = records[runId]

    override suspend fun findIncomplete(): List<RunRecord> = records.values.filter { run ->
        run.state != RunState.COMPLETED && run.state != RunState.FAILED && run.state != RunState.CANCELLED
    }

    override suspend fun delete(runId: String) {
        records.remove(runId)
    }
}

private class AttachWiringMarkerStore(private val marker: String) : AttachmentStore {

    override suspend fun store(attachment: Attachment, content: ByteArray): StoredAttachment =
        throw UnsupportedOperationException("store is not used by this test")

    override suspend fun store(attachment: Attachment, source: InputStream): StoredAttachment =
        throw UnsupportedOperationException("store is not used by this test")

    override fun locate(id: String): File? = null

    override fun describe(attachments: List<Attachment>): String = marker

    override suspend fun delete(id: String): Boolean = false
}

private fun attachWiringAttachment(): Attachment = Attachment(
    id = ATTACH_WIRING_ATTACHMENT_ID,
    kind = "image",
    uri = "platform:media:missing",
    mimeType = "image/png",
    sha256 = "deadbeef",
    sizeBytes = 42L,
)

private fun attachWiringRequest(session: SessionKey, messageId: String): RunRequest = RunRequest(
    session = session,
    input = InboundMessage(
        session = session,
        messageId = messageId,
        text = "看看这个附件",
        sender = UserIdentity("u-wiring", "Wiring"),
        attachments = listOf(attachWiringAttachment()),
    ),
)

private fun attachWiringPrompt(gateway: AttachWiringGateway): String {
    val request = assertNotNull(gateway.requests.lastOrNull())
    return request.messages.joinToString("\n") { message -> message.content }
}

class AttachmentWiringTest {

    @Test
    fun assemblyWiresDefaultAndConfiguredAttachmentStore() = runBlocking<Unit> {
        val baseDir = Files.createTempDirectory("attachment-wiring")
        val defaultGateway = AttachWiringGateway(ATTACH_WIRING_REPLY)
        val defaultConfig = HarnessConfig(
            baseDir = baseDir,
            taskStore = AttachWiringTaskStore(),
            modelGateway = defaultGateway,
        )
        val markerGateway = AttachWiringGateway(ATTACH_WIRING_REPLY)
        val markerConfig = HarnessConfig(
            baseDir = baseDir,
            taskStore = AttachWiringTaskStore(),
            modelGateway = markerGateway,
            attachmentStore = AttachWiringMarkerStore(ATTACH_WIRING_MARKER),
        )
        val defaultHarness = HarnessAssembly.build(defaultConfig)
        val markerHarness = HarnessAssembly.build(markerConfig)
        try {
            assertNull(defaultConfig.attachmentStore)
            assertNotNull(markerConfig.attachmentStore)

            val defaultSession = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-attach-default")
            val defaultOutcome = defaultHarness.runtime
                .run(attachWiringRequest(defaultSession, "m-attach-default"))
                .await()
            assertEquals(ATTACH_WIRING_REPLY, assertNotNull(defaultOutcome as? RunResult.Completed).finalText)
            assertTrue(defaultGateway.requests.isNotEmpty())
            val defaultPrompt = attachWiringPrompt(defaultGateway)
            assertTrue(defaultPrompt.contains(ATTACH_WIRING_HEADER))
            assertTrue(defaultPrompt.contains("id=$ATTACH_WIRING_ATTACHMENT_ID"))
            assertTrue(defaultPrompt.contains("size=42"))

            val markerSession = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-attach-marker")
            val markerOutcome = markerHarness.runtime
                .run(attachWiringRequest(markerSession, "m-attach-marker"))
                .await()
            assertEquals(ATTACH_WIRING_REPLY, assertNotNull(markerOutcome as? RunResult.Completed).finalText)
            assertTrue(markerGateway.requests.isNotEmpty())
            val markerPrompt = attachWiringPrompt(markerGateway)
            assertTrue(markerPrompt.contains(ATTACH_WIRING_HEADER))
            assertTrue(markerPrompt.contains(ATTACH_WIRING_MARKER))
        } finally {
            defaultHarness.close()
            markerHarness.close()
            baseDir.toFile().deleteRecursively()
        }
    }
}
