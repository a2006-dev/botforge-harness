# 15 — 子代理（Subagent）

> 参考：DSH 的 `subagent` 子系统（`docs/subsystems/subagent.zh.md`，MIT）。只借鉴形状，不搬代码。
> 本篇只描述**设计**，不是实现。

## 先说结论

**第一版要做。** 用户明确要求：**有任务就让模型自己去开子代理跑，不挡当前对话。**

这条要求带来的三个硬约束，决定了下面的形状：

1. **不阻塞**：子代理必须挂在**独立**的 `SessionKey` 上跑，不能占当前会话的那把 `Mutex`（`SessionManager` per-session 串行），否则"不挡对话"做不到。
2. **模型自己决定**：主代理通过一个**内置工具** `subagent.spawn` 开子代理（模型自己判断该不该开），不是用户手动点。
3. **结果回得来**：子代理跑完往主会话发一条消息（像"同事在群里说话"），并且**能中断它**（取消）。

之前写过"第一版不做"，理由（多 agent 编排不在范围内、per-session 互斥会和子代理打架、上下文预算已有 60% 压缩）在用户确认"要做"后作废——把冲突显式解决掉（如下），而不是留成缺口。

---

## DSH 怎么做的（要点）

- `SubagentProvider`（执行后端注册表：`spawn` 新开 / `fork` 复制父上下文 / `acp` / `claude-code`）、`SubagentActivation`（一次受管的 child 执行，有 `childId` / `name` / `result` / `dispose()`）、`SubagentCapacity`（`running` / `limit`）。
- `SubagentResult(output, structured, diagnostic, stopReason)`；`stopReason` ∈ `completed | aborted | error | max-tokens | refusal`，对齐 turn-end 词汇。
- `inheritsParentContext`（fork 继承父历史，spawn 不继承）；`delivery: parent | caller`（结果回给父 agent 还是只回调用方）。
- `SubagentNames`：模型看到的名字是路径（`lead` / `a/b`），`SessionId` 才是唯一身份。
- `dispose()` 幂等：清理失败不覆盖已捕获的结果。
- `SubagentInterruptAuthority`：`user`（可信主机操作）与 `ancestor`（创建它的祖先）可中断。

---

## 我们的最小设计

### 数据与接口

```kotlin
// harness-core

data class SubagentRequest(
    val task: String,                 // 交给子代理的说明（必填）
    val inheritsParentContext: Boolean = false,  // fork = true（带父历史），spawn = false
    val maxTurns: Int = 8,
    val outputSchema: JsonObject? = null,        // 可选：要结构化结果就填
    val background: Boolean = true,              // 默认 true：不挡对话
)

sealed interface SubagentResult {
    data class Completed(val output: String, val structured: JsonObject? = null) : SubagentResult
    data class Failed(val reason: String, val stopReason: SubagentStopReason) : SubagentResult
    data class Running(val handle: String) : SubagentResult     // 后台在跑，先返回句柄
}

enum class SubagentStopReason { COMPLETED, ABORTED, ERROR, MAX_TOKENS, REFUSAL }

interface SubagentManager {
    suspend fun spawn(request: SubagentRequest, parent: SessionKey, ctx: ToolContext): SubagentResult
    fun list(): List<SubagentInfo>               // 在线子代理
    suspend fun cancel(handle: String): Boolean  // 可被用户 / 祖先中断
    fun observe(handle: String): Flow<SubagentEvent>
}

data class SubagentInfo(
    val handle: String,
    val session: SessionKey,          // 独立：chatId 加后缀（见下）
    val task: String,
    val state: SubagentState,         // RUNNING / COMPLETED / FAILED / CANCELLED
    val startedAt: Long,
)
```

### 会话怎么开（解决"不挡对话"）

- **子代理用自己的 `SessionKey`**：`chatId = "${parent.chatId}#subagent/${handle}"`，其余三段与父相同。
- 这个 key 是**派生**的，不是新开聊天——**消息只写一份**（子代理的独立历史，不污染父会话），共享 `SessionManager` 的机制但**不抢父的那把 Mutex**（`SessionManager` 对派生 key 单独发锁）。
- **不阻塞**：`spawn` 立即返回 `Running(handle)`，子代理在后台协程里跑；父的 run 继续/结束都不影响它。
- 子代理跑完 → 发一条消息回父会话（`delivery = parent`）：一句话摘要 + 结构化结果。
  - 父当前有 run 在跑 → 进 `SessionQueue`（16.6 的 FIFO 排队）等它结束。
  - 父空闲 → 直接起一个 "子代理回报" 的小 run 把结果说给用户听。

### 模型怎么用（内置工具）

注册一个内置工具 **`subagent.spawn`**（`ToolSpec.approval = INHERIT`，走身份检查）：

```
subagent.spawn(task: string, inheritsParentContext: boolean = false, outputSchema?: object)
  → {"handle": "sa-2", "state": "running"}
```

模型自己判断：**任务大、能并行、不需要马上回话** → 开子代理；**对话里的小事** → 自己干。

另外两个工具（第一版就做，便宜）：`subagent.list`（看有哪些在跑）、`subagent.cancel(handle)`。

### 容量与上限

| 项 | 值 | 为什么 |
|---|---|---|
| `maxDepth` | 3（子代理还能开子代理，最多 3 层） | 防无限套娃 |
| `limit` | 3 个并发子代理（跟随主进程） | 别把手机打爆（电量/网络/内存） |
| `maxTurns` | 8（默认） | 子代理是"去干活"，不是"聊到底" |
| 超限 | `spawn` 返回 `ToolResult.Failure("子代理已满 3/3")` | 模型可换做法 |

### 工具清单继承

子代理的可用工具 = **父那份过滤结果**（身份 + 档位 + `enabled` 插件），**不因是子代理就多给**（15 的旧约定保留）。子代理不能改父会话的审批状态。

### 中断

- 用户可以在群里说"停掉它"→ `subagent.cancel(handle)`；父代理也能调。
- `cancel` 走协程 Job 取消（04 的取消），子代理写 `CANCELLED`，已产生的中间结果保留在它自己的 session 里。

---

## 与已有文档的冲突（已解决）

| 冲突 | 处理 |
|---|---|
| 01/10 的"不做多 agent 编排（含子代理）" | 改成"子代理**做**（15-subagents.md），其他多 agent 编排不做" |
| per-session `Mutex` 会让子代理挡父 | 子代理用**派生 SessionKey**，不抢父的锁（上文） |
| `SessionKey` 四段结构装不下子代理 | `chatId` 加后缀派生，不新增字段 |

---

## 路线图位置

- **阶段 7.5 — 子代理**（对外适配器之后，或并入阶段 5 之后看依赖）。
- 依赖：`AgentRuntime`、`ToolRegistry`、`SessionManager`（派生 session）、`SessionQueue`（16.6，回报不走队列也行但排上更简单）。
- **验收**：群里说一句"帮我写个插件文档"→ 模型调 `subagent.spawn` 拿到 `handle` 立刻回一句"已派给子代理"；对话继续；子代理跑完在群里发一条结果；同时开 3 个后第 4 个被拒。

---

## 开放项

1. 子代理结果回来是"一条消息"还是"一条消息 + 一条通知"（摘要 vs 全文）——第一版**摘要 + 可展开**。
2. 子代理的 `SessionKey` 后缀格式（`#subagent/<handle>`）——待定。
3. 无头（没有父 run 在等）的子代理结果要不要@唤醒用户——第一版：回父会话，不 @。
4. `maxDepth` 第一版就做（3 层）还是先限制 1 层——第一版**只允许 1 层**（子代理不能再开子代理），够用且简单。
