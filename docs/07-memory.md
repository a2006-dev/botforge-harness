# 07 — Memory Engine 集成与上下文压缩

## 记忆引擎是什么

BotForge Memory Engine（`github.com/a2006-dev/BotForge-MemoryEngine`，作者自有），Kotlin/JVM + SQLite，独立仓库，作者自写。

模块：
- `memory-core`（纯 Kotlin，只依赖 coroutines）
- `memory-storage-android`（Android SQLiteOpenHelper，minSdk 26，FTS5 降级）
- `memory-storage-jvm`（**不要用**，sqlite-jdbc 在 Android 会崩）

Harness 只依赖 `memory-core` + `memory-storage-android`。

## 真实 API（来自源码）

```kotlin
interface MemoryEngine {
    suspend fun appendMessage(session: SessionKey, message: MemoryMessage): MessageRecord
    suspend fun buildContext(request: ContextRequest): ContextResult
    suspend fun retrieve(query: MemoryQuery): List<ScoredMemory>
    suspend fun extractMemories(session: SessionKey, modelId: String = "default"): List<MemoryRecord>
    suspend fun compactContext(session: SessionKey): CompactionResult     // 唯一参数是 session
    suspend fun updateMemory(record: MemoryRecord): MemoryRecord
    suspend fun deleteMemory(memoryId: String): Boolean
    suspend fun updateTaskContext(session: SessionKey, context: TaskContextRecord): TaskContextRecord
    suspend fun getTaskContext(session: SessionKey): TaskContextRecord?
    suspend fun getMessages(session: SessionKey, afterId: Long = 0, limit: Int = 1000): List<MessageRecord>
    suspend fun getMemories(session: SessionKey, includeGlobal: Boolean = false): List<MemoryRecord>
    suspend fun getSummaryHistory(session: SessionKey): List<SessionSummaryRecord>
    suspend fun close()
}
```

构造：

```kotlin
val dao = AndroidMemoryDao(context)                 // memory-storage-android
val engine: MemoryEngine = MemoryEngines.create(
    dao = dao,
    config = EngineConfig(modelId = "default"),
    invoker = modelInvoker,                         // ← 我们的 Model Gateway 接到这里
)
```

### 模型接缝

```kotlin
interface ModelInvoker { suspend fun invoke(request: ModelRequest): ModelResponse }
data class ModelRequest(val modelId: String, val systemPrompt: String, val userPrompt: String,
                        val timeoutMs: Long = 15_000, val temperature: Double = 0.0)
data class ModelResponse(val text: String, val modelId: String)
```

**Harness 实现一个 `ModelInvoker`，内部调 `ModelGateway`（走某个便宜/快的模型，别用主模型）。**

### 调试/密钥

引擎有 `SecretGuard`，自动检测是否含密钥字符串，可 `redact` 后存日志。

### 会话隔离

`SessionKey(platform, botAccountId, chatType, chatId)` → `sessionScopeId()` 拼出 `"platform|account|CHATTYPE|chatId"`。

- 私聊、群聊、不同群、不同机器人账号、不同平台**互不可见**。
- 一个群一个 key，**不是每个成员一个库**。
- `GLOBAL` 记忆要 `allowGlobalMemoryWrite` / `includeGlobal=true` 显式开启。

### 60% 压缩

`ContextRequest` 默认：
- `compactThreshold = 0.60`
- `targetUsageAfterCompact = 0.38`
- `keepRecentMessages = 8`

`buildContext` 返回 `ContextResult`，含 `contextUsage`、`compactionTriggered`、`blocks`、`renderedPrompt`、`status`（`OK`/`TRIMMED`/`BUDGET_INSUFFICIENT`）。

**用法**：

```kotlin
val ctx = engine.buildContext(
    ContextRequest(
        session = session,
        currentUserMessage = text,
        systemPrompt = systemPrompt,
        toolDefinitions = tools.map { it.toDefinitionString() },
        modelContextWindow = modelContextWindow,
    )
)
// ctx.renderedPrompt 就是发给模型的上下文
// ctx.compactionTriggered == true 时，表示引擎已经压了
```

引擎**自己**在 `buildContext` 里调 `CompactionEngine`（若 usage > 阈值）。Harness 不用手工触发，只读结果。若想强制压缩可显式 `compactContext(session)`。

### 去重幂等

- `MemoryRecord.dedupKey`（SHA-256）。
- `findMemoryByDedupKey` / `mergeMemorySources`。
- `insertMessage` 以 `(session_id, message_id)` 唯一约束幂等。
- 提取水位线 `compareAndSetExtractionWatermark`（CAS）。
- 摘要并发 `insertSummary(summary, expectedActiveVersion, expectedCoveredUntil)`（CAS）。

**Harness 不需要自己去重——写之前引擎已经管。**

## 落地方式

- `memory-core` 与 `memory-storage-android` 的源码原样复制到本仓库（`:memory-core`、`:memory-storage-android`），不改引擎代码。
- `:harness-memory-engine` 提供桥接：`MemoryEnginePortBridge` 实现 `MemoryEnginePort` 并转发给 `com.botforge.memory.MemoryEngine`；`GatewayModelInvoker` 实现 `ModelInvoker` 并转发给 harness 的 `ModelGateway`；`MemoryEngineFactory.createPort` 负责组装。
- `app` 的 `HarnessHolder` 用 `AndroidMemoryDao(context, "memengine.db")` + `MemoryEngineFactory.createPort(...)` + `MemoryEngineAdapter` 作为生产记忆链路。

## MemoryAdapter

```kotlin
interface MemoryAdapter {
    suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String)
    suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String)
    suspend fun appendToolMessage(session: SessionKey, callId: String, result: String)
    suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult
    suspend fun extractMemories(session: SessionKey)
    suspend fun compact(session: SessionKey): CompactionResult
    suspend fun close()
}
```

实现：直接调 `MemoryEngine` 的方法。`MemoryAdapter` 是唯一 import `com.botforge.memory.*` 的地方。

## 上下文组装流程（一次）

```
AgentRuntime.run
  └─ ContextManager.buildContext(session, input.text)
       ├─ MemoryAdapter.appendUserMessage(session, text, messageId)
       ├─ MemoryAdapter.buildContext(ContextRequest(...))
       │     └─ MemoryEngine 内部：
       │          - 读最近消息（消息表）
       │          - 读长期记忆（FTS5 检索）
       │          - 读任务上下文
       │          - 计算 token 预算
       │          - usage > 60% → CompactionEngine.compact → 新摘要
       │          - 渲染成 renderedPrompt
       └─ 返回 renderedPrompt 给 ModelGateway
```

## 与 Harness 的数据模型映射

| Harness | Memory Engine |
|---|---|
| `SessionKey` | `SessionKey`（同名同构） |
| 用户消息 | `MemoryMessage(role=USER, type=TEXT)` |
| 模型回复 | `MemoryMessage(role=ASSISTANT)` |
| 工具调用 | `MemoryMessage(type=TOOL_CALL)` |
| 工具结果 | `MemoryMessage(type=TOOL_RESULT)` |

## 要注意

- 记忆引擎的 `SessionKey` 和 Harness 的 `SessionKey` 字段一致，直接传。
- `compactContext` 只有 `session` 一个参数；阈值在 `EngineConfig` 里配。
- `buildContext` 若返回 `BUDGET_INSUFFICIENT`，Harness 应拒绝这次 run 并告诉用户（上下文塞不下），而不是硬发。
- `compactionTriggered == true` 时 harness 侧要做三件事：**重建 system prompt、重新计量 token、发剪枝机会**（16-pipelines.md 16.3）。只信引擎的 `status` 不重建，会一直以为超阈值反复压。
- **不要**引入 `memory-storage-jvm`。

## 许可证提示

调研时未在仓库发现 LICENSE 文件；用户确认为其自写自有代码。文档按"自有组件"使用。
