package com.botforge.harness.runtime

import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.Attachment
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.DefaultSystemPromptBuilder
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.PolicyDecision
import com.botforge.harness.core.PolicyEngine
import com.botforge.harness.core.PolicyRequest
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.SpillStore
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val ATTACH_REPLY: String = "attachments noted"

private class AttachGateway(private val reply: String) : ModelGateway {
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        emit(ModelStreamEvent.TextDelta(reply))
        emit(ModelStreamEvent.Done)
    }
}

private class AttachMemory : MemoryAdapter {
    val userMessages: MutableList<String> = mutableListOf()
    var lastRequest: ContextRequest? = null
    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String) {
        userMessages += text
    }
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit = Unit
    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult {
        lastRequest = request
        return ContextResult(renderedPrompt = "context", contextUsage = 0.0)
    }
    override suspend fun extractMemories(session: SessionKey): Unit = Unit
    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)
    override suspend fun close(): Unit = Unit
}

private class AttachRegistry : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = null
    override fun list(): List<ToolSpec> = emptyList()
}

private class AttachPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class AttachApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class AttachSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

class AttachmentContextTest {

    @Test
    fun driveAppendsAttachmentBlockToUserMessage() = runBlocking<Unit> {
        val directory = java.nio.file.Files.createTempDirectory("attachment-context").toFile()
        try {
            val memory = AttachMemory()
            val runtime = DefaultAgentRuntime(
                modelGateway = AttachGateway(ATTACH_REPLY),
                toolRegistry = AttachRegistry(),
                policyEngine = AttachPolicy(),
                approvalService = AttachApproval(),
                memoryAdapter = memory,
                contextManager = DefaultContextManager(memory),
                systemPromptBuilder = DefaultSystemPromptBuilder(),
                tokenMeter = DefaultTokenMeter(),
                resultPruner = DefaultToolResultPruner(),
                spillStore = AttachSpill(),
                sessionQueue = DefaultSessionQueue(),
                sessionManager = DefaultSessionManager(),
                scope = this,
                attachmentStore = FilesAttachmentStore(directory),
            )
            val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-attach")
            val attachment = Attachment(
                id = "att-77",
                kind = "image",
                uri = "platform:media:77",
                mimeType = "image/png",
                sha256 = "deadbeef",
                sizeBytes = 1234L,
            )
            val request = RunRequest(
                session = session,
                input = InboundMessage(
                    session = session,
                    messageId = "m-attach",
                    text = "看看这个",
                    sender = UserIdentity("u1", "Alice"),
                    attachments = listOf(attachment),
                ),
            )
            val outcome = runtime.run(request).await()
            assertEquals(ATTACH_REPLY, assertNotNull(outcome as? RunResult.Completed).finalText)
            val appended = assertNotNull(memory.userMessages.firstOrNull())
            assertTrue(appended.startsWith("看看这个\n\n[附件]\n"))
            assertTrue(appended.contains("att-77"))
            assertTrue(appended.contains("size=1234"))
            val contextRequest = assertNotNull(memory.lastRequest)
            assertEquals("m-attach", contextRequest.currentUserMessageId)
            assertTrue(contextRequest.currentUserMessage.startsWith("看看这个\n\n[附件]\n"))
        } finally {
            directory.deleteRecursively()
        }
    }
}
