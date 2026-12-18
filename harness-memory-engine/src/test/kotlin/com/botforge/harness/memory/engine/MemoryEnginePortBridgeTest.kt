package com.botforge.harness.memory.engine

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolCall
import com.botforge.harness.memory.MemoryContextStatus
import com.botforge.harness.memory.MemoryMessage
import com.botforge.harness.memory.MemoryMessageType
import com.botforge.harness.memory.MemoryRole
import com.botforge.memory.ChatType as EngineChatType
import com.botforge.memory.CompactionResult as EngineCompactionResult
import com.botforge.memory.CompactionStatus as EngineCompactionStatus
import com.botforge.memory.ContextBlock as EngineContextBlock
import com.botforge.memory.ContextBlockType
import com.botforge.memory.ContextRequest as EngineContextRequest
import com.botforge.memory.ContextResult as EngineContextResult
import com.botforge.memory.ContextStatus as EngineContextStatus
import com.botforge.memory.MemoryCategory
import com.botforge.memory.MemoryEngine
import com.botforge.memory.MemoryMessage as EngineMemoryMessage
import com.botforge.memory.MemoryQuery
import com.botforge.memory.MemoryRecord as EngineMemoryRecord
import com.botforge.memory.MemoryScope
import com.botforge.memory.MemoryStatus
import com.botforge.memory.MessageRecord as EngineMessageRecord
import com.botforge.memory.MessageRole as EngineMessageRole
import com.botforge.memory.MessageType as EngineMessageType
import com.botforge.memory.ModelRequest as EngineModelRequest
import com.botforge.memory.ScoredMemory
import com.botforge.memory.SessionKey as EngineSessionKey
import com.botforge.memory.SessionSummaryRecord
import com.botforge.memory.SourceType
import com.botforge.memory.StructuredSummary
import com.botforge.memory.TaskContextRecord
import com.botforge.memory.TokenBudget
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemoryEnginePortBridgeTest {

    private class FakeMemoryEngine(
        private val contextStatus: EngineContextStatus = EngineContextStatus.OK,
        private val compactionStatus: EngineCompactionStatus = EngineCompactionStatus.COMPACTED,
        private val compactionApplied: Boolean = false,
        private val messages: List<EngineMessageRecord> = emptyList(),
    ) : MemoryEngine {
        val appended = mutableListOf<Pair<EngineSessionKey, EngineMemoryMessage>>()
        val contextRequests = mutableListOf<EngineContextRequest>()
        val extractCalls = mutableListOf<Pair<EngineSessionKey, String>>()
        val compactSessions = mutableListOf<EngineSessionKey>()
        var closed = false

        override suspend fun appendMessage(session: EngineSessionKey, message: EngineMemoryMessage): EngineMessageRecord {
            appended += session to message
            return EngineMessageRecord(
                id = appended.size.toLong(),
                sessionId = session.stableId(),
                session = session,
                messageId = message.messageId,
                role = message.role,
                type = message.type,
                content = message.content,
                toolName = message.toolName,
                toolCallId = message.toolCallId,
                toolArguments = message.toolArguments,
                createdAt = 0L,
            )
        }

        override suspend fun buildContext(request: EngineContextRequest): EngineContextResult {
            contextRequests += request
            val block = EngineContextBlock(ContextBlockType.RECENT_MESSAGES, "history", 7, listOf("m-1"))
            return EngineContextResult(
                session = request.session,
                blocks = listOf(block),
                renderedPrompt = "rendered",
                estimatedRequestTokens = 42,
                budget = TokenBudget(
                    contextWindow = 8192,
                    systemPromptTokens = 1,
                    toolDefinitionTokens = 0,
                    longTermMemoryTokens = 0,
                    taskContextTokens = 0,
                    currentUserTokens = 1,
                    reservedOutputTokens = 1024,
                ),
                contextUsage = 0.3,
                activeSummaryVersion = null,
                coveredUntilMessageId = 0L,
                compactionTriggered = true,
                injectedMemoryIds = emptyList(),
                tokenizer = "conservative",
                status = contextStatus,
                compactionApplied = compactionApplied,
            )
        }

        override suspend fun retrieve(query: MemoryQuery): List<ScoredMemory> = emptyList()

        override suspend fun extractMemories(session: EngineSessionKey, modelId: String): List<EngineMemoryRecord> {
            extractCalls += session to modelId
            return listOf(
                EngineMemoryRecord(
                    memoryId = "mem-1",
                    scope = MemoryScope.SESSION,
                    scopeId = session.stableId(),
                    category = MemoryCategory.FACT,
                    title = "title",
                    content = "content",
                    importance = 0.5,
                    confidence = 0.9,
                    sourceType = SourceType.EXPLICIT_USER,
                    sourceMessageIds = listOf("m-1"),
                    status = MemoryStatus.ACTIVE,
                    version = 1,
                    sessionId = session.stableId(),
                    dedupKey = "dedup-1",
                    createdAt = 0L,
                    updatedAt = 0L,
                ),
            )
        }

        override suspend fun compactContext(session: EngineSessionKey): EngineCompactionResult {
            compactSessions += session
            return EngineCompactionResult(
                status = compactionStatus,
                session = session,
                previousVersion = 1,
                newVersion = 2,
                coveredUntilMessageId = 10L,
                tokensBefore = 900,
                tokensAfter = 300,
            )
        }

        override suspend fun updateMemory(record: EngineMemoryRecord): EngineMemoryRecord = record

        override suspend fun deleteMemory(memoryId: String): Boolean = true

        override suspend fun updateTaskContext(
            session: EngineSessionKey,
            context: TaskContextRecord,
        ): TaskContextRecord = context

        override suspend fun getTaskContext(session: EngineSessionKey): TaskContextRecord? = null

        override suspend fun getMessages(
            session: EngineSessionKey,
            afterId: Long,
            limit: Int,
        ): List<EngineMessageRecord> = messages

        override suspend fun getMemories(
            session: EngineSessionKey,
            includeGlobal: Boolean,
        ): List<EngineMemoryRecord> = emptyList()

        override suspend fun getSummaryHistory(session: EngineSessionKey): List<SessionSummaryRecord> =
            listOf(
                SessionSummaryRecord(
                    id = 1L,
                    sessionId = session.stableId(),
                    version = 2,
                    coveredFromMessageId = 1L,
                    coveredUntilMessageId = 10L,
                    summary = StructuredSummary(conversationSummary = "sum"),
                    renderedText = "active summary",
                    tokenEstimate = 3,
                    isActive = true,
                    generatorModel = "m",
                    createdAt = 0L,
                ),
            )

        override suspend fun close() {
            closed = true
        }
    }

    private val scopeId = "qq|bot-1|GROUP|chat-42"

    @Test
    fun appendMessageTranslatesRoleTypeSessionAndToolCalls() = runBlocking<Unit> {
        val engine = FakeMemoryEngine()
        val bridge = MemoryEnginePortBridge(engine)
        val calls = listOf(
            ToolCall("call-1", "read_file", JsonObject(mapOf("path" to JsonPrimitive("/a.txt")))),
            ToolCall("call-2", "run_shell", JsonObject(mapOf("cmd" to JsonPrimitive("ls")))),
        )
        val record = bridge.appendMessage(
            scopeId,
            MemoryMessage(
                messageId = "m-7",
                role = MemoryRole.ASSISTANT,
                type = MemoryMessageType.TEXT,
                content = "let me check",
                toolCallsJson = HarnessJson.default.encodeToString(calls),
            ),
        )
        bridge.appendMessage(
            scopeId,
            MemoryMessage(
                messageId = "call-9",
                role = MemoryRole.TOOL,
                type = MemoryMessageType.TOOL_RESULT,
                content = "output",
                toolCallId = "call-9",
            ),
        )
        assertEquals("m-7", record.messageId)
        assertEquals(MemoryRole.ASSISTANT, record.role)
        assertEquals(4, engine.appended.size)
        val session = engine.appended[0].first
        assertEquals("qq", session.platform)
        assertEquals("bot-1", session.botAccountId)
        assertEquals(EngineChatType.GROUP, session.chatType)
        assertEquals("chat-42", session.chatId)
        assertEquals(EngineMessageRole.ASSISTANT, engine.appended[0].second.role)
        assertEquals(EngineMessageType.TEXT, engine.appended[0].second.type)
        assertEquals("let me check", engine.appended[0].second.content)
        assertEquals(EngineMessageType.TOOL_CALL, engine.appended[1].second.type)
        assertEquals("read_file", engine.appended[1].second.toolName)
        assertEquals("call-1", engine.appended[1].second.toolCallId)
        assertEquals("{\"path\":\"/a.txt\"}", engine.appended[1].second.toolArguments)
        assertEquals("m-7:tool_call:call-1", engine.appended[1].second.messageId)
        assertEquals("call-2", engine.appended[2].second.toolCallId)
        assertEquals(EngineMessageRole.TOOL, engine.appended[3].second.role)
        assertEquals(EngineMessageType.TOOL_RESULT, engine.appended[3].second.type)
        assertEquals("call-9", engine.appended[3].second.toolCallId)
    }

    @Test
    fun buildContextForwardsRequestFieldsAndMapsResult() = runBlocking<Unit> {
        val engine = FakeMemoryEngine(
            contextStatus = EngineContextStatus.TRIMMED,
            compactionApplied = true,
        )
        val bridge = MemoryEnginePortBridge(engine, defaultModelId = "model-x", defaultContextWindow = 4096)
        val request = ContextRequest(
            session = SessionKey("qq", "bot-1", ChatType.GROUP, "chat-42"),
            currentUserMessage = "hello",
            systemPrompt = "sys",
            toolDefinitions = listOf("shell"),
            modelContextWindow = 0,
            compactThreshold = 0.5,
            targetUsageAfterCompact = 0.3,
            keepRecentMessages = 4,
            currentUserMessageId = "m-9",
            excludeMessageIds = setOf("m-8"),
        )
        val result = bridge.buildContext(scopeId, request)
        val forwarded = engine.contextRequests.single()
        assertEquals("hello", forwarded.currentUserMessage)
        assertEquals("sys", forwarded.systemPrompt)
        assertEquals(listOf("shell"), forwarded.toolDefinitions)
        assertEquals(4096, forwarded.modelContextWindow)
        assertEquals(0.5, forwarded.compactThreshold, 0.0)
        assertEquals(0.3, forwarded.targetUsageAfterCompact, 0.0)
        assertEquals(4, forwarded.keepRecentMessages)
        assertEquals("model-x", forwarded.modelId)
        assertEquals("m-9", forwarded.currentUserMessageId)
        assertEquals(setOf("m-8"), forwarded.excludeMessageIds)
        assertEquals("rendered", result.renderedPrompt)
        assertEquals(0.3, result.contextUsage, 0.0)
        assertTrue(result.compactionTriggered)
        assertTrue(result.compactionApplied)
        assertEquals(MemoryContextStatus.TRIMMED, result.status)
        assertEquals(42, result.inputTokens)
        assertEquals(listOf("RECENT_MESSAGES"), result.blocks.map { it.kind })
        assertEquals(listOf("history"), result.blocks.map { it.text })
        assertEquals(listOf(7), result.blocks.map { it.tokens })
    }

    @Test
    fun budgetInsufficientFallsBackToOfflineTruncation() = runBlocking<Unit> {
        val session = SessionKey("qq", "bot-1", ChatType.GROUP, "chat-42")
        val engine = FakeMemoryEngine(
            contextStatus = EngineContextStatus.BUDGET_INSUFFICIENT,
            messages = listOf("h1", "h2", "h3", "h4").mapIndexed { index, messageId ->
                EngineMessageRecord(
                    id = index + 1L,
                    sessionId = EngineSessionKey("qq", "bot-1", EngineChatType.GROUP, "chat-42").stableId(),
                    session = EngineSessionKey("qq", "bot-1", EngineChatType.GROUP, "chat-42"),
                    messageId = messageId,
                    role = EngineMessageRole.USER,
                    type = EngineMessageType.TEXT,
                    content = "content-$messageId",
                    createdAt = 0L,
                )
            },
        )
        val bridge = MemoryEnginePortBridge(
            engine = engine,
            fallbackTruncation = true,
            defaultContextWindow = 4096,
        )
        val result = bridge.buildContext(
            scopeId,
            ContextRequest(
                session = session,
                currentUserMessage = "hello",
                systemPrompt = "sys",
                modelContextWindow = 4096,
                keepRecentMessages = 2,
                currentUserMessageId = "h4",
            ),
        )
        assertEquals(MemoryContextStatus.TRIMMED, result.status)
        assertTrue(result.renderedPrompt.contains("[历史已截断"))
        assertTrue(result.renderedPrompt.contains("content-h3"))
        assertFalse(result.renderedPrompt.contains("content-h1"))
        assertFalse(result.renderedPrompt.contains("content-h4"))
    }

    @Test
    fun budgetInsufficientStaysWhenFallbackDisabled() = runBlocking<Unit> {
        val session = SessionKey("qq", "bot-1", ChatType.GROUP, "chat-42")
        val engine = FakeMemoryEngine(
            contextStatus = EngineContextStatus.BUDGET_INSUFFICIENT,
            messages = listOf("h1", "h2", "h3", "h4").mapIndexed { index, messageId ->
                EngineMessageRecord(
                    id = index + 1L,
                    sessionId = EngineSessionKey("qq", "bot-1", EngineChatType.GROUP, "chat-42").stableId(),
                    session = EngineSessionKey("qq", "bot-1", EngineChatType.GROUP, "chat-42"),
                    messageId = messageId,
                    role = EngineMessageRole.USER,
                    type = EngineMessageType.TEXT,
                    content = "content-$messageId",
                    createdAt = 0L,
                )
            },
        )
        val bridge = MemoryEnginePortBridge(
            engine = engine,
            fallbackTruncation = false,
            defaultContextWindow = 4096,
        )
        val result = bridge.buildContext(
            scopeId,
            ContextRequest(
                session = session,
                currentUserMessage = "hello",
                systemPrompt = "sys",
                modelContextWindow = 4096,
                keepRecentMessages = 2,
                currentUserMessageId = "h4",
            ),
        )
        assertEquals(MemoryContextStatus.BUDGET_INSUFFICIENT, result.status)
    }

    @Test
    fun extractMemoriesMapsRecordsAndModelId() = runBlocking<Unit> {
        val engine = FakeMemoryEngine()
        val bridge = MemoryEnginePortBridge(engine, defaultModelId = "model-y")
        val records = bridge.extractMemories(scopeId, "model-z")
        assertEquals("model-z", engine.extractCalls.single().second)
        assertEquals("title: content", records.single().text)
        assertEquals("dedup-1", records.single().dedupKey)
        assertEquals(scopeId, records.single().sessionScopeId)
    }

    @Test
    fun compactContextMapsStatusSummaryAndCloseDelegates() = runBlocking<Unit> {
        val engine = FakeMemoryEngine()
        val bridge = MemoryEnginePortBridge(engine)
        val compacted = bridge.compactContext(scopeId)
        assertTrue(compacted.compacted)
        assertEquals("active summary", compacted.summary)
        assertEquals(900.0, compacted.usageBefore, 0.0)
        assertEquals(300.0, compacted.usageAfter, 0.0)
        val skipped = MemoryEnginePortBridge(
            FakeMemoryEngine(compactionStatus = EngineCompactionStatus.SKIPPED),
        ).compactContext(scopeId)
        assertFalse(skipped.compacted)
        assertNull(skipped.summary)
        bridge.close()
        assertTrue(engine.closed)
    }

    @Test
    fun gatewayModelInvokerSendsSystemAndUserMessagesAndCollectsText() = runBlocking<Unit> {
        val captured = mutableListOf<ModelRequest>()
        val gateway = object : ModelGateway {
            override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
                captured += request
                emit(ModelStreamEvent.TextDelta("[]"))
                emit(ModelStreamEvent.Done)
            }
        }
        val response = GatewayModelInvoker(gateway, "model-x").invoke(
            EngineModelRequest(
                modelId = "model-x",
                systemPrompt = "sys",
                userPrompt = "user",
                timeoutMs = 5000,
                temperature = 0.2,
            ),
        )
        val sent = captured.single()
        assertEquals("model-x", sent.modelId)
        assertEquals(2, sent.messages.size)
        assertEquals("sys", sent.messages[0].content)
        assertEquals("user", sent.messages[1].content)
        assertTrue(sent.tools.isEmpty())
        assertEquals(0.2, sent.temperature ?: 0.0, 0.0)
        assertFalse(sent.stream)
        assertEquals("[]", response.text)
        assertEquals("model-x", response.modelId)
    }
}
