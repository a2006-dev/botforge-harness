# 03 — 核心接口与数据模型（Kotlin 签名）

> 本文件是设计契约。全部为规划中的签名，尚未编译。

## 基础类型

```kotlin
// harness-core
data class SessionKey(
    val platform: String,
    val botAccountId: String,
    val chatType: ChatType,
    val chatId: String,
)

enum class ChatType { PRIVATE, GROUP }

data class UserIdentity(
    val userId: String,
    val displayName: String?,
    val roles: Set<PlatformRole> = emptySet(),   // 平台给的群角色
    val isOwner: Boolean = false,                 // 由 owner 配置列表判定
)

enum class PlatformRole { OWNER, ADMIN, MEMBER }

data class InboundMessage(
    val session: SessionKey,
    val messageId: String,
    val text: String,
    val sender: UserIdentity,
    val replyToMessageId: String? = null,
    val attachments: List<Attachment> = emptyList(),
)

data class Attachment(val kind: String, val uri: String, val mimeType: String? = null)
```

## Agent Runtime

```kotlin
interface AgentRuntime {
    /** 启动一次 run。返回可取消的句柄；结果也通过事件流观察。 */
    fun run(request: RunRequest): RunHandle

    suspend fun cancel(runId: String): Boolean
    fun observe(runId: String): Flow<AgentEvent>
}

data class RunRequest(
    val session: SessionKey,
    val input: InboundMessage,
    val runId: String = newRunId(),
    /** 为 null 时由 SystemPromptBuilder 按 PromptContext 生成（16-pipelines.md 16.1）；显式传入则整体覆盖。 */
    val systemPrompt: String? = null,
    val maxTurns: Int = 32,
)

interface RunHandle {
    val runId: String
    val job: Job                    // 可取消
    suspend fun await(): RunResult
}

sealed interface RunResult {
    data class Completed(val finalText: String) : RunResult
    data class Cancelled(val reason: String) : RunResult
    data class Failed(val error: Throwable) : RunResult
    data class RequiresApproval(val approval: ApprovalRequest) : RunResult
}
```

## 事件

```kotlin
sealed interface AgentEvent {
    data class RunStarted(val runId: String, val session: SessionKey) : AgentEvent
    data class ModelDelta(val runId: String, val text: String) : AgentEvent
    data class ToolRequested(val runId: String, val call: ToolCall) : AgentEvent
    data class ToolFinished(val runId: String, val result: ToolResult) : AgentEvent
    data class MessageProduced(val runId: String, val text: String) : AgentEvent
    data class RunFinished(val runId: String, val result: RunResult) : AgentEvent
}
```

## 模型网关

```kotlin
interface ModelGateway {
    fun complete(request: ModelRequest): Flow<ModelStreamEvent>
}

data class ModelRequest(
    val modelId: String,
    val messages: List<ChatMessage>,
    val tools: List<ToolSpec>,
    val temperature: Double? = null,
    val maxOutputTokens: Int? = null,
    val stream: Boolean = true,
)

sealed interface ModelStreamEvent {
    data class TextDelta(val text: String) : ModelStreamEvent
    data class ToolCallDelta(val callId: String, val name: String, val argsDelta: String) : ModelStreamEvent
    data class ToolCallComplete(val call: ToolCall) : ModelStreamEvent
    data class Usage(val inputTokens: Int, val outputTokens: Int) : ModelStreamEvent
    data object Done : ModelStreamEvent
}

interface ModelProvider {
    val id: String                                  // "openai" | "claude" | "gemini" | ...
    fun isCompatible(modelId: String): Boolean
    fun complete(request: ModelRequest): Flow<ModelStreamEvent>
}
```

**规则**：provider 差异（代理、鉴权、工具调用格式、流式分片）全部在 `ModelProvider` 实现内。`AgentRuntime` 只认 `ModelStreamEvent`。

## 工具

```kotlin
interface ToolRegistry {
    fun register(spec: ToolSpec, executor: ToolExecutor)
    fun unregister(name: String)
    fun get(name: String): ToolExecutor?
    fun list(): List<ToolSpec>
}

enum class PrivilegeTier { NORMAL, SHIZUKU, ROOT }

data class ToolSpec(
    val name: String,
    val description: String,
    val parameters: JsonSchema,
    val effect: ToolEffect = ToolEffect.READ,          // 只读 / 写
    val approval: ApprovalMode = ApprovalMode.INHERIT, // 群身份层级（09-security.md）
    val tier: PrivilegeTier = PrivilegeTier.NORMAL,    // 设备能力档位（13-privilege-tiers.md）
    val outputSchema: JsonSchema? = null,              // 可选：声明输出结构，声明了就校验（16-pipelines.md）
    val concurrencySafe: Boolean = false,              // 只读且无共享状态才可 true（16.8）
    val timeoutMs: Long = 30_000,                      // 单次执行超时（16.8）
)

enum class ToolEffect { READ, WRITE }

interface ToolExecutor {
    val spec: ToolSpec
    fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult>
    fun validate(call: ToolCall): Validation
    /** 单条结果上限，默认 64000 字符（04-execution.md）。 */
    val maxResultChars: Int get() = 64_000
}

data class ToolContext(
    val session: SessionKey,
    val runId: String,
    val caller: UserIdentity,
)

data class ToolCall(
    val callId: String,
    val name: String,
    val arguments: JsonObject,
)

sealed interface ToolResult {
    data class Success(val callId: String, val content: String) : ToolResult
    data class Failure(val callId: String, val error: String) : ToolResult
    data class Progress(val callId: String, val note: String) : ToolResult
    data class Denied(val callId: String, val reason: String) : ToolResult
}
```

## 上下文管理

```kotlin
interface ContextManager {
    suspend fun buildContext(request: ContextRequest): ContextResult
}
```

`ContextRequest` / `ContextResult` 直接使用 Memory Engine 的数据模型（见 07-memory.md）。

```kotlin
sealed interface SystemWrite {
    val text: String
    val sectionName: String?
    data class Append(override val text: String, override val sectionName: String? = null, val notice: String? = null) : SystemWrite
    data class Replace(override val text: String) : SystemWrite
    data class Retire(override val text: String, override val sectionName: String) : SystemWrite
}

interface SystemPromptBuilder {
    fun add(section: PromptSection)
    fun add(scope: String, section: PromptSection)
    fun build(ctx: PromptContext, scope: String? = null): String
    fun snapshotText(ctx: PromptContext, scope: String? = null): String
    fun updates(ctx: PromptContext, rebuild: Boolean = false, scope: String? = null): List<SystemWrite>
    fun commit(writes: List<SystemWrite>)
    fun markRebuildRequired()
    fun markRebuildRequired(scope: String)
    fun projection(): CommittedProjection
    fun projection(scope: String): CommittedProjection
    fun restore(projection: CommittedProjection)
    fun restore(scope: String, projection: CommittedProjection)
}

data class CommittedProjection(val sections: Map<String, CommittedSection>, val rebuildRequired: Boolean)
data class CommittedSection(val order: Int, val text: String)

interface TokenMeter {                                // 16.2
    fun measure(messages: List<ChatMessage>, tools: List<ToolSpec>): TokenMeasurement
    fun recordUsage(runId: String, usage: Usage)
    fun snapshot(runId: String): TokenMeasurement
}

data class TokenMeasurement(
    val inputTokens: Int,
    val outputTokens: Int,
    val totalTokens: Int,
    val estimated: Boolean,
)
```

## 会话管理

```kotlin
interface SessionManager {
    suspend fun open(session: SessionKey): SessionHandle
    suspend fun close(session: SessionKey)
    fun active(): List<SessionKey>
}

interface SessionHandle {
    val session: SessionKey
    val mutex: Mutex                 // per-session 串行
}

interface SessionQueue {            // 同会话排队（16.6）：FIFO，深度上限 4，不打断当前 run
    suspend fun enqueue(session: SessionKey, request: RunRequest): QueueTicket
    fun depth(session: SessionKey): Int
}
```

## 子代理

> 详见 15-subagents.md（第一版做；模型自开、后台跑、不挡对话）。

```kotlin
enum class SubagentStopReason { COMPLETED, ABORTED, ERROR, MAX_TOKENS, REFUSAL }

interface SubagentManager {                            // 15-subagents.md
    suspend fun spawn(request: SubagentRequest, parent: SessionKey, ctx: ToolContext): SubagentResult
    fun list(): List<SubagentInfo>
    suspend fun cancel(handle: String): Boolean
    fun observe(handle: String): Flow<SubagentEvent>
}
```

子代理的 `SessionKey` 由父 `SessionKey` **派生**：`chatId = "${parent.chatId}#subagent/<handle>"`，不新增字段；它不抢父会话的 `Mutex`。

## 权限

```kotlin
interface PolicyEngine {
    suspend fun check(request: PolicyRequest): PolicyDecision
}

data class PolicyRequest(
    val tool: ToolSpec,
    val call: ToolCall,
    val caller: UserIdentity,
    val session: SessionKey,
)

sealed interface PolicyDecision {
    data object Allow : PolicyDecision
    data object Deny : PolicyDecision
    data class Ask(val prompt: String) : PolicyDecision
}

interface ApprovalService {
    suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long = 60_000): ApprovalResult
}

data class ApprovalRequest(val id: String, val session: SessionKey, val prompt: String, val toolName: String)
sealed interface ApprovalResult {
    data object Allowed : ApprovalResult            // 保留：等价于 AllowedOnce
    data object AllowedOnce : ApprovalResult        // 这一次可以，下次再问（16.4）
    data object Denied : ApprovalResult
    data object Cancelled : ApprovalResult          // 用户没回答就撤回
    data object Unavailable : ApprovalResult        // 没人能问（平台不支持/用户不在线）
    data object Timeout : ApprovalResult
}

enum class ApprovalPolicy { ASK, NEVER }            // 按会话；NEVER = 直接拒，不问（16.4）
```

## 任务存储

```kotlin
interface TaskStore {
    suspend fun create(run: RunRecord)
    suspend fun update(run: RunRecord)
    suspend fun get(runId: String): RunRecord?
    suspend fun findIncomplete(): List<RunRecord>
    suspend fun delete(runId: String)
}

data class RunRecord(
    val runId: String,
    val session: SessionKey,
    val state: RunState,
    val turns: Int,
    val lastMessage: String?,
    val pendingToolCalls: List<ToolCall>,
    val createdAt: Long,
    val updatedAt: Long,
)

enum class RunState { PENDING, RUNNING, AWAITING_APPROVAL, COMPLETED, FAILED, CANCELLED }

## 权限档位（Shell 执行器）

> 详见 13-privilege-tiers.md。这里只列签名。

```kotlin
enum class ShellIdentity { DEFAULT, APP, ROOT, SHELL }

interface ShellExecutor {
    val tier: PrivilegeTier
    suspend fun execute(cmd: String, identity: ShellIdentity = ShellIdentity.DEFAULT): ShellResult
    fun isAvailable(): Boolean
    fun hasPermission(): PermissionStatus
}

data class ShellResult(val success: Boolean, val stdout: String, val stderr: String = "", val exitCode: Int = -1)
data class PermissionStatus(val granted: Boolean, val reason: String)

interface ShellExecutorFactory {
    fun executorFor(tier: PrivilegeTier): ShellExecutor
}
```
