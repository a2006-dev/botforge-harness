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

- `memory-core` 与 `memory-storage-android` 两个模块来自 BotForge-MemoryEngine v0.2.4（本仓库对应 `:memory-core`、`:memory-storage-android`）；其中 `AndroidMemoryDao.kt` 与上游仅在 5 处不同：列索引读取改用 `getColumnIndexOrThrow`，并包在「列缺失时返回 null」的辅助函数里（为通过 Android lint 所需），其余与上游一致。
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

实现：`harness-memory` 的 `MemoryEngineAdapter` 把 `MemoryAdapter` 调用翻译成 `MemoryEnginePort`；真正 import `com.botforge.memory.*` 的只有 `:harness-memory-engine` 的桥接（`MemoryEnginePortBridge`、`GatewayModelInvoker`、`MemoryEngineFactory`）以及 `:memory-storage-android`。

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

## 运行时行为

- **压缩只有一个所有者**：引擎在 `buildContext` 内自行压缩并通过 `compactionApplied` 上报，`DefaultContextManager` 不再因 `compactionTriggered` 二次调用 `MemoryAdapter.compact()`；`rebuildSystemPrompt`/`remeasureTokens` 以 `compactionApplied` 为准。
- **当前用户消息去重**：`ContextRequest` 新增可选字段 `currentUserMessageId` 与 `excludeMessageIds`，桥接透传给引擎，不再依赖引擎按文本比对去重；`AgentRuntime` 在附件消息与空回复纠错后都会更新当前用户消息 ID 与文本。
- **离线兜底**：离线（未配置模型提供方，`gateway == null`）时引擎没有摘要器不压缩；当引擎返回 `BUDGET_INSUFFICIENT` 时桥接做本地截断兜底——只保留最近 `keepRecentMessages` 条消息，在上下文里标注 `[历史已截断，仅保留最近消息]`，状态为 `TRIMMED`，不拒跑；在线时行为不变。
- **模型调用**：`GatewayModelInvoker` 发往网关的 `modelId` 一律用配置的模型 ID（引擎内部角色名如 `conflict-resolver` 只用于区分提示词），并固定 `maxOutputTokens = 1024`；模型调用失败会计数（`failureCount`），经 `MemoryEnginePortBridge.modelFailureCount` 可观察。
- **懒加载与共用网关**：`AndroidMemoryDao` 改为懒加载，不再在 `Application.onCreate` 里同步开库建表；运行时与记忆引擎共用同一个 `DefaultModelGateway` 实例。
- **消息组装**：`AgentRuntime.buildMessages` 不再单独发送 system 消息（引擎的 `renderedPrompt` 已含 `[SYSTEM_PROMPT]` 块）。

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
- `buildContext` 若返回 `BUDGET_INSUFFICIENT`，桥接做本地截断兜底（见「运行时行为」），不拒跑。
- `compactionApplied == true` 时 harness 侧要做三件事：**重建 system prompt、重新计量 token、发剪枝机会**（16-pipelines.md 16.3）。只信引擎的 `status` 不重建，会一直以为超阈值反复压。
- **不要**引入 `memory-storage-jvm`。

## 许可证提示

调研时未在仓库发现 LICENSE 文件；用户确认为其自写自有代码。文档按"自有组件"使用。
