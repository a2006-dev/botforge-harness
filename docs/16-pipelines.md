# 16 — 管线与兜底（对照 DSH 补齐）

> 参考：DSH 的 `system-prompt` / `token-meter` / `compaction` / `approval` / `attachment` / `tools` 子系统（`docs/subsystems/*.zh.md`，MIT）。
> 本篇只描述**设计**，不是实现。凡标「第一版做」的是阶段 1–3 就要有的；标「以后」的写清楚留给谁。

## 先说结论

对照 DSH 逐条比对后，我们缺的不是"功能"，是 **harness 自己该有的那几件管线**：

1. **系统提示词组装**（现在 `systemPrompt` 是裸字符串入参，没人负责拼）
2. **token 计量与压缩后重建**（现在只有 MemoryEngine 内部估算）
3. **工具结果剪枝与 spill**（现在只有 64k 硬截断，截掉就没了）
4. **审批结果词汇**（现在只有 Allowed/Denied/Timeout）
5. **附件**（`InboundMessage.attachments` 定义了没人处理）
6. **同会话排队消息**（per-session Mutex 只说了"串行"，没说新消息怎么办）
7. **空响应 / 非法参数 / 重复调用的即时纠正**

---

## 16.1 系统提示词组装（`SystemPromptBuilder`，照 DSH 的 `system-prompt` 改写）

**现在的问题**：`RunRequest.systemPrompt` 是个 `String`，谁把它拼出来没写。

**DSH 的做法**（`docs/subsystems/system-prompt.zh.md`）：

1. **`PromptSection` 是注册表**：`{name, order, text(静态 String 或 (ctx)=>String), interpolate, complete, retirement}`。**同作用域后者覆盖前者**，按 `order` 升序拼接（按 code-unit 排序）。`text` 可以是函数，拿 `PromptContext` 算。
2. **动态上下文不当 system 发**：`PromptContext` 里的动态内容（当前目录、会话、时间……）作为**一条 `USER` 角色的持久快照**写在历史后面；**只在快照变化或压缩时更新**——这就是它叫"缓存安全"的原因（prefix cache 不被打穿）。
3. **`{{variable}}` 插值**：`interpolate` 标记是否替换。
4. **`systemUpdates()` 比较**：把"捕获的"和"提交的"文本比一下，决定是追加还是重建。
5. **压缩后重建**：`compaction` 之后系统提示重新拼。

**我们的决定**：照这个形状抄，但只留我们用的字段。规则（DSH 的「从注册方来」）：**`rules` 段（那 6 条）不内建**——行为指导交给插件注册的段或工具 schema，DSH 就是这么分的。

```kotlin
// harness-core

data class PromptSection(
    val name: String,
    val order: Int,
    val text: (PromptContext) -> String,
    val interpolate: Boolean = true,
    val complete: Boolean = false,
    val replacement: String? = null,
    val retirement: String? = null,
)

data class PromptContext(
    val session: SessionKey,
    val caller: UserIdentity,
    val tools: List<ToolSpec>,           // 已按身份+档位过滤
    val skills: List<Skill>,
    val chatType: ChatType,
)

interface SystemPromptBuilder {
    fun add(section: PromptSection)          // 同 name 后者覆盖前者（DSH 同作用域覆盖）
    fun build(ctx: PromptContext): String    // 按 order 升序拼接
    fun snapshotText(ctx: PromptContext): String
    fun updates(ctx: PromptContext, rebuild: Boolean = false): List<SystemWrite>
    fun commit(writes: List<SystemWrite>)
    fun markRebuildRequired()
}

sealed interface SystemWrite {
    val text: String
    val sectionName: String?
    data class Append(override val text: String, override val sectionName: String? = null, val notice: String? = null) : SystemWrite
    data class Replace(override val text: String) : SystemWrite
    data class Retire(override val text: String, override val sectionName: String) : SystemWrite
}
```

**注入形式（与 DSH 一致，落在 `updates` / `commit` 上）**：

1. **首次**组装投进去：`updates(ctx)` 返回一条 `Append(全文)`，在用户消息之前提交，作为 system 头。
2. **之后普通准入**：只对**变化的段**追加——文本或 order 变了就 `Append(新文本, 段名, 通知)`；段变空或消失就 `Retire`；新出现的段直接 `Append`。不重发整段，不动的段不占 token。
3. **压缩后**：`markRebuildRequired()` 或 `updates(ctx, rebuild = true)` → 一条 `Replace(当前全文)`，头节点整体替换，清掉之前的增量。
4. **`commit` 之后才算生效**：未提交的组装被拒绝或取消时，已提交的投影不变（对应 DSH 的 admission 语义）。
5. **段与动态上下文分离**：`build` 只给稳定段；`snapshotText` 是一条 `USER` 角色快照，不进 system。
6. **作用域**：`add(scope, section)` 的段只在该 scope 生效；解析时先取全局层、再取该 scope 层，同名时 scope 内的覆盖全局的（DSH 的「最近的作用域赢」）。`build(ctx, scope)` / `updates(ctx, rebuild, scope)` / `snapshotText(ctx, scope)` 都接受 scope。
7. **已提交投影可存可取**：`projection(scope)` 返回该 scope 的已提交段与「是否还欠一次重建」；`restore(scope, projection)` 灌回去。持久化由调用方（Session 日志 / TaskStore）负责，builder 本身不落盘。压缩后 `markRebuildRequired(scope)`，重启后 `restore` 即可接着增量。

**分段与顺序**（8 段）：

| order | name | 内容 |
|---|---|---|
| -1000 | `identity` | DSH 式固定开场白，一句 `You are an AI agent powered by BotForge Harness, running on a phone.`；构造参数 `includeHarnessIdentity = false` 可关 |
| 0 | `persona:prefix` | 人设前缀，**默认空**（照 DSH：persona 是部署方的选择） |
| 100 | `tools` | 可用工具清单（只列过滤后的，动态渲染；无工具时明确说没有） |
| 200 | `rules` | **不内建**（默认空）；要加规矩就注册一个同名段，或写进工具 schema（DSH 的做法） |
| 300 | `skills` | 按 triggers 命中的 skill 摘要 |
| 400 | `extra` | 插件/适配器追加的段 |
| 20 | `session` | 当前会话快照，**不进 system**，只经 `snapshotText` 输出 |
| 10200 | `persona:suffix` | 人设后缀，默认空 |

**其它已对齐 DSH 的开关**（都是构造参数）：

- `includeHarnessIdentity = false`：不输出 `identity` 那句（DSH 只在“部署方拥有完整提示词”时才关）
- `includeRuntimeContext = false`：`snapshotText()` 返回空，不发用户快照
- `toolOrder = listOf("a", "<unlisted-tools>")`：显式指定工具顺序，`<unlisted-tools>` 是兜底位
- `complete = true`：该段成为**唯一**的段，别的段全压掉
- `replacement` / `retirement`：段更新、退役时附带的提示文案，默认给一句英文兜底
- 未解析的 `{{var}}` 会让 `interpolate` 直接抛 `IllegalArgumentException`（DSH 的 fail loud）


（\*）**注意**：`session` 段的内容是动态的，按 DSH 做法它不该进 system，而应作为**一条 `USER` 快照**写在历史后面（`snapshotText` 输出）。`build` 时 session 段可留空或只放"静态部分"（如平台名）。

**缓存安全（照 DSH）**：

- system 段里只放**稳定**内容（identity / tools / skills / extra，规矩由插件注册）。
- 动态（会话、时间、发言者）→ `snapshotText(ctx)` 输出成一条 `USER` 消息，**写在消息历史之后**。
- **只在快照变化或压缩时更新**：`SystemPromptBuilder` 记住上次快照，没变就不重写。
- 第一版可先不做 prefix-cache 优化，但**接口按这个形状留好**（`snapshotText` 必须在）。

**变量插值**：`{{session.chatId}}` 这类占位在 `build` 时替换，不做模板引擎。

**给谁用**：`RunRequest.systemPrompt` 为 null 时走 `SystemPromptBuilder.build(ctx)`；显式传入则整体覆盖（适配器/测试用）。

**`rules` 段**：**不内建**（默认没有这个段了）。原来那 6 条规矩已删——DSH 不写这种段，行为指导放工具 schema 或插件注册的段里。要加回来，注册一个 `name = "rules"` 的段即可（`promptBuilder.add(PromptSection("rules", 200, { "..." }))`）；旧的 `NAME_RULES` 常量和 `rulesText()` 还在，但不再被默认段表使用。

**system 人设 vs user 人设（DSH 的分法）**：

- **system 人设** = 注册表里的段：`identity` 固定句 + `persona:prefix`（order 0）+ `persona:suffix`（order 10200）+ 各插件段。`build()` 拼出来进 system。
- **user 人设** = 运行时上下文（runtime context）：会话、时间、工作目录、说话人身份……它们**不是段**，由 `snapshotText()` 输出成**一条 `USER` 角色的持久快照**，带来源写进历史；只在快照变化或压缩后重发。DSH 的 `working-directory-context` / `latest-reminder` / `time-context` 就是这一类（`<system-reminder>` 的 user 消息）。
- 我们的 `sessionSnapshot()` 沿用纯英文方括号块（`[system-reminder]` 包住），不写 XML 尖括号。
- 所以 `PromptContext` 里的动态字段（speaker、nowMillis、groupName）走 `snapshotText`，不进 `build`。

---

## 16.2 token 计量（`TokenMeter`）

**现在的问题**：只有 MemoryEngine 内部估算，harness 侧看不到"这次 run 烧了多少 token"，也没法在压缩前后做对比。

```kotlin
// harness-core

data class TokenMeasurement(
    val inputTokens: Int,
    val outputTokens: Int,
    val totalTokens: Int,
    val estimated: Boolean,       // true = 启发式估的，false = 来自 usage
)

interface TokenMeter {
    fun measure(messages: List<ChatMessage>, tools: List<ToolSpec>): TokenMeasurement
    fun recordUsage(runId: String, usage: Usage)      // 模型回报的 usage 是锚点
    fun snapshot(runId: String): TokenMeasurement
}
```

**规则**：

- 有 `ModelStreamEvent.Usage` 就以它为锚点（`estimated=false`）；没有就按 `chars/4` 估（`estimated=true`），并**标注**是估的。
- 每次 `buildContext` 之后量一次，供 60% 阈值参考（引擎自己也算，两边不冲突）。
- **压缩后必须重新量**：压缩会把历史缩短，不重新量就会一直以为超阈值，反复压。
- 计费/统计用途：`RunResult` 里带一条 `TokenMeasurement`。

**为什么现在做**：不做的话，`ContextManager` 和 `AgentRuntime` 只能盲信引擎的 `status`，出问题（比如 BUDGET_INSUFFICIENT）没法诊断。

---

## 16.3 压缩后重建 & 工具结果剪枝 & spill

**现在的问题**：07-memory.md 说"引擎自己压，harness 读 `compactionTriggered`"——但压完之后 system prompt、token 计量、工具结果都要跟着动，这些没写。

### 压缩后（`compactionTriggered == true`）

1. **重建 system prompt**：`SystemPromptBuilder.build(ctx)` 重新跑一遍（会话段可能变了）。
2. **重新计量**：`TokenMeter.measure(...)`。
3. **发事件**：`AgentEvent.ContextCompacted(before, after)`。

### 工具结果剪枝（`ToolResultPruner`）

64k 是**单条硬上限**，剪枝是**主动腾预算**：

```kotlin
interface ToolResultPruner {
    /** 把一条超长结果剪成 head + middle + tail，中间用 `[... N 字符省略 ...]` 占位。 */
    fun prune(content: String, budgetChars: Int): String
}
```

- **默认不剪**：只有在 `buildContext` 报预算紧张（`TRIMMED` 或超阈值）时才剪。
- **剪旧不剪新**：只剪**上一轮之前**的工具结果（最近一轮的结果模型还要用）。
- 剪完保留 head 512 / tail 512 字符，中间省略——模型能看到"结果开头是什么、结尾是什么"。

### spill（大结果落盘）

```kotlin
interface SpillStore {
    /** 返回可读路径，写进 ToolResult 的 content 里。 */
    suspend fun spill(callId: String, content: String): String
}
```

- 触发条件：单条 `ToolResult` 超过 `maxResultChars`（64k）**且**开启 spill。
- 落盘路径：`filesDir/tool-results/<callId>.txt`。
- 回给模型的是：**截断后的 head + "完整内容在 <path>，可用 read_file 工具读"**。
- **第一版做**：只是落盘 + 给路径（模型有读文件工具就能读）。
- **不做**：自动分页、自动摘要。

---

## 16.4 审批结果词汇（补 03-contracts 的 `ApprovalResult`）

**现在的问题**：只有 `Allowed / Denied / Timeout` 三态。DSH 有六态，而且**失败即拒**。

```kotlin
sealed interface ApprovalResult {
    data object Allowed : ApprovalResult          // 保留，等价 AllowedOnce
    data object AllowedOnce : ApprovalResult      // 这一次可以，下次再问（默认）
    data object Denied : ApprovalResult           // 用户明确拒绝
    data object Cancelled : ApprovalResult        // 用户没回答就撤回
    data object Unavailable : ApprovalResult      // 没人能问（平台不支持审批、用户不在线）
    data object Timeout : ApprovalResult          // 60s 超时（保留）
}
```

**为什么没有 `AllowedAlways`（本会话内一直允许）**：DSH 有，但第一版不做——"一直允许"意味着权限被悄悄放宽且没人记得关，QQ 群里风险太大。要"一直允许"，用户把 `ToolSpec.approval` 改成 `EVERYONE` 就行（那是配置，可见可改）。

**失败即拒**：`Denied` / `Cancelled` / `Unavailable` / `Timeout` 一律**按拒绝处理**（返回 `ToolResult.Denied`），绝不当成"可以"。

**按会话策略**：

```kotlin
enum class ApprovalPolicy { ASK, NEVER }   // 默认 ASK；NEVER = 直接拒，不问
```

- 群聊里 `Ask` 就是发一句话等回答（09-security.md 已写）。
- `Never` 用于"这个群不想被审批打扰"。

**审计**：发 `AgentEvent.ApprovalAsked` / `ApprovalDecided`，带 `approvalId`、`toolName`、`outcome`。

---

## 16.5 附件

**现在的问题**：`InboundMessage.attachments: List<Attachment>` 定义了，但没人处理。

**决定**：附件**先持久再引用**。

```kotlin
// harness-core

data class Attachment(
    val id: String,              // 稳定 id，模型看到的就是它
    val kind: String,            // "image" | "file" | "audio" ...
    val uri: String,             // 平台侧 URI（原始）
    val mimeType: String? = null,
    val sha256: String? = null,  // 落盘后算
    val sizeBytes: Long? = null,
)
```

流程：

1. 适配器收到消息，把附件**下载到 `filesDir/attachments/<id>`**，算 sha256。
2. 进 Harness 的是 `Attachment(id, kind, mimeType, sha256, size)`，**不是字节**。
3. `ContextManager` 只把 `id + kind + mimeType` 放进消息（模型需要时用工具读）。
4. 图片：`kind=image` 且 provider 支持多模态 → 按 `ModelProvider` 的能力决定是否内联；不支持就只给 id。

**不做**：病毒扫描、格式转换、自动 OCR。

---

## 16.6 同会话排队消息

**现在的问题**：`SessionManager` 只有 per-session `Mutex`，一个会话同一刻一个 run。**新消息来了怎么办没说**。

**决定**：**排队（FIFO），不打断**。

- 同一 `SessionKey` 的第二个 `run` 不立刻执行，进 `SessionQueue` 等前一个结束。
- 队列深度上限 4；超了丢弃最旧的并回一句"前面还有 N 条在排队"。
- **不做**"新消息打断当前 run"（第一版）——打断会让工具执行到一半，状态难恢复（08 的 `pending_tool_calls` 已经够复杂了）。
- 队列随进程死一起丢（单机单进程，没必要持久化队列）。

```kotlin
interface SessionQueue {
    suspend fun enqueue(session: SessionKey, request: RunRequest): QueueTicket
    fun depth(session: SessionKey): Int
}
```

---

## 16.7 即时纠正（空响应 / 非法参数 / 重复调用）

**现在的问题**：模型返回空、参数不合法、重复调同一个工具——都没有处理，run 会空转或卡死。

**决定**：**不终止 run，追加一条纠正消息让模型重来**（照 Operit2 的 `ENHANCED_EMPTY_RESPONSE_WARNING` 思路）。

| 情况 | 处理 |
|---|---|
| 空响应（无 text 无 tool call） | 追加 `USER` 消息："你刚才没有给出任何内容，请重试或用工具。"；最多 2 次，之后 `RunResult.Failed` |
| 纯思考（只有 reasoning，无可见输出） | 同空响应，但提示改成"请给出可见回复" |
| 工具参数非法（`validate` 失败） | 把校验错误文本回给模型：`ToolResult.Failure(callId, "参数错误: ...")`，模型可改参数重调 |
| 同一 run 内重复同名同参数调用 | 不执行，回 `ToolResult.Failure("刚才已经调过同样的参数，结果是: ...")`，让模型看结果 |

**计数**：上面每种情况在**同一个 run 内**各自最多触发 2 次，超了直接 `Failed`（防死循环）。

---

## 16.8 工具定义的强制项（补 `ToolSpec`）

```kotlin
data class ToolSpec(
    val name: String,
    val description: String,
    val parameters: JsonSchema,
    val effect: ToolEffect = ToolEffect.READ,
    val approval: ApprovalMode = ApprovalMode.INHERIT,
    val tier: PrivilegeTier = PrivilegeTier.NORMAL,
    // 新增：
    val outputSchema: JsonSchema? = null,        // 可选：声明输出结构，便于校验/展示
    val concurrencySafe: Boolean = false,        // 只读且无共享状态才可 true
    val timeoutMs: Long = 30_000,                // 单次执行超时
)
```

**规则**：

- `outputSchema` 第一版**可选**，但 `ToolExecutor` 若声明了就按它校验（不匹配 → `ToolResult.Failure`）。
- `concurrencySafe` 默认 `false`；只有 `effect == READ` 且无共享状态的工具才设 `true`（04 的"只读可并行"用这个，而不是用 `effect` 推断）。
- `timeoutMs` 取代 04 里"`ToolExecutor` 用 `withTimeout` 包装"的隐式约定，写进 spec 显式声明。
- **给模型的只有 schema**：`ToolSpec` 里的 `approval` / `tier` / `concurrencySafe` / `timeoutMs` 不外发给模型（04 已有"过滤后的工具清单"）。

---

## 16.9 插件目录写权限

**现在的问题**：05 说 `PluginManager` 扫 `plugins/`，没说谁能写。

**决定**：

- **只有安装器（`PluginInstaller`）能写 `plugins/`**。插件代码跑在进程内，但通过 `PluginContext` 拿不到写 `plugins/` 的句柄。
- 插件自己的数据写 `filesDir/plugin-data/<pluginId>/`。
- 用户在 UI 里手动放 zip 也算"安装器"路径。

---

## 16.10 以后再说（写清楚，免得重复讨论）

| 项 | 为什么现在不做 |
|---|---|
| **goal / 跨轮目标** | 长任务跨 turn 的目标状态（active/paused/blocked/complete）DSH 有 `GoalRef` + `maxGoalRounds`。我们的 `RunRecord` + `maxTurns` 已能覆盖"一次 run 内的目标"；跨 run 的持久目标等有人提需求。 |
| **schedule 定时跟进** | "明早九点提醒"属于调度，Android 侧用 WorkManager/ AlarmManager，不在 harness 核心。将来作为 `Scheduler` 的一个扩展。 |
| **Prompt 变量模板引擎** | `{{var}}` 字符串替换够了，不引模板引擎。 |
| **自动摘要 spill 内容** | 先落盘给路径，模型自己读。 |

---
## 16.11 与已有文档的对接

| 本文 | 要改的已有文档 |
|---|---|
| 16.1 系统提示词 | `03-contracts.md` `RunRequest.systemPrompt` 注明"默认由 SystemPromptBuilder 生成" |
| 16.2 token 计量 | `03-contracts.md` 加 `TokenMeter`；`RunResult` 带 `TokenMeasurement` |
| 16.3 剪枝/spill | `04-execution.md` 补"超限时 spill 落盘给路径" |
| 16.4 审批词汇 | `03-contracts.md` `ApprovalResult` 扩成六态；`09-security.md` 补"失败即拒" |
| 16.6 排队 | `02-architecture.md` 并发模型补一句队列 |
| 16.8 工具定义 | `03-contracts.md` `ToolSpec` 加三个字段 |

上面的改动已写入对应文档；`decisions.md` 里记为 **D18**（管线与兜底，照 DSH 补齐）。

---

## 开放项

1. `SystemPromptBuilder` 的 6 段文案谁写（产品/用户配置？）——第一版写死内置文案，插件可追加 `extra` 段。
2. `TokenMeter` 的 `chars/4` 估算对中文偏差大（中文 1 字 ≈ 1 token）——第一版先这样，有 usage 就用 usage。
3. `SpillStore` 落盘的生命周期（run 结束后保留多久）——第一版保留到 run 结束，之后由清理任务删。
4. `ApprovalPolicy.NEVER` 是全局还是按会话——第一版**按会话**（群聊各自设）。
