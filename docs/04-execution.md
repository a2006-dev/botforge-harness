# 04 — Agent 执行时序

## 一轮 run 的完整流程

```
AgentRuntime.run(RunRequest)
  │
  1. SessionManager.open(session) → 拿 per-session Mutex
  2. TaskStore.create(RunRecord(state=RUNNING))
  3. loop (turn = 1..maxTurns):
  │     a. ContextManager.buildContext(...)  → 拼上下文（含记忆）
  │     b. ModelGateway.complete(...)         → Flow<ModelStreamEvent>
  │     c. 收集 TextDelta → 发 AgentEvent.ModelDelta
  │     d. 若有 ToolCallComplete:
  │           i.   PolicyEngine.check(ToolCall)
  │           ii.  Allow  → ToolExecutor.execute → ToolResult
  │           iii. Deny   → ToolResult.Denied（回给模型）
  │           iv.  Ask    → ApprovalService.requestApproval(timeout 60s)
  │                         Allowed → 执行；Denied/Timeout → Denied
  │           v.   把 ToolResult 追加进消息历史
  │           vi.  回 3 继续下一 turn
  │     e. 无工具调用 → 结束循环
  4. MessageProduced → ExternalAdapter 发出去
  5. TaskStore.update(state=COMPLETED)
  6. SessionManager.close(session)
```

## 空转与最大轮数

- `maxTurns` 默认 32。到达上限后强制结束（不再调模型），返回 `Completed` 并注明截断。
- 防止无限循环。

## 取消

- `RunHandle.job` 是协程 Job；`cancel(runId)` 即 `job.cancel()`。
- 取消后写 `TaskStore.update(state=CANCELLED)`，发 `RunFinished(Cancelled)`。
- 取消可发生在：等模型流、工具执行、等审批任一 await 点。
- 取消一个 run 不影响同会话之外的其它 run。
- **同会话新消息**：不打断当前 run，进 `SessionQueue` 排队（FIFO，深度上限 4；16-pipelines.md 16.6）。

## 超时

- **模型首字节超时**：由 provider 实现内部处理（如 30s 无首字抛异常）。
- **工具超时**：`ToolExecutor` 用 `withTimeout(timeoutMs)` 包装；超时返回 `ToolResult.Failure("timeout")`，不取消整个 run（模型可换办法）。
- **审批超时**：`ApprovalService` 默认 60s，超时返回 `Timeout`（等同拒绝）。

## 失败与重试

- **模型调用失败**：重试（指数退避，0.25s→2s，最多 2 次），仅对可重试错误（IOException / 5xx）。见 `decisions.md`。
- **工具执行异常**：映射为 `ToolResult.Failure`，交回模型，不终止 run。
- **连续失败**：同一次 run 内，若模型连续 3 次调用都失败/被拒，可提前终止（避免空转），在 `RunResult.Failed` 中说明。
- **run 级失败**：写 `TaskStore(state=FAILED)`，发 `RunFinished(Failed)`。

## 工具调用并发

- 同一 turn 中模型可能返回多个工具调用。
- **只读工具**（`ToolEffect.READ`）可并行（`awaitAll`），但结果按原顺序回填。
- **写工具**（`ToolEffect.WRITE`）串行。
- 每个调用的权限检查在**执行前**独立进行。

## 流式输出

- `ModelStreamEvent.TextDelta` 直接转发为 `AgentEvent.ModelDelta`，UI/适配器可实时显示。
- 工具调用的参数是流式分片到达的，`ToolCallComplete` 才视为完整可用。
- 若 provider 不支持流式，网关内部缓冲后一次发 `TextDelta` + `Done`。

## 审批（Ask）流程

1. `PolicyEngine.check` 返回 `Ask`。
2. 发 `AgentEvent.ToolRequested`，`ApprovalService.requestApproval` 挂起等结果。
3. 适配器把审批提示发到会话（群里就是一条消息）。
4. 用户回答（或超时）→ 恢复。
5. `Allowed` / `AllowedOnce` 则执行工具；`Denied` / `Timeout` / `Cancelled` / `Unavailable` 一律返回 `ToolResult.Denied`（**失败即拒**，16-pipelines.md 16.4）。
6. 审批等待期间 run 状态可标 `AWAITING_APPROVAL` 并持久化（见 08）。

审批策略按会话：`ApprovalPolicy.ASK`（默认）或 `NEVER`（直接拒，不问）。

## 工具结果大小上限

- 单条 `ToolResult` 序列化后的上限 **64,000 字符**（照 Operit2 的 `MAX_SINGLE_TOOL_RESULT_MESSAGE_CHARS`）。
- 超了按 Unicode 字符边界截断，末尾追加 `\n[工具结果过长，已截断]`，保证总长不超上限。
- **只截单条，不截整批**：一个 turn 里多个工具结果按调用顺序全部保留（否则 `toolCallId` 对不上）。整批的上下文预算交给 `ContextManager`（07-memory.md 的 60% 压缩）。
- 上限是 harness 层硬兜底；单个工具可以自己报更小的上限（`ToolExecutor` 可覆写）。

### 超限时落盘（spill）

- 单条结果超过上限时，**完整内容落盘** `filesDir/tool-results/<callId>.txt`，回给模型的是截断后的内容 + "完整内容在 `<path>`，可用 read_file 工具读"（16-pipelines.md 16.3）。
- 落盘失败则退化为纯截断（不因为 spill 失败而拖垮 run）。

### 主动剪枝（`ToolResultPruner`）

- 预算紧张（`buildContext` 返回 `TRIMMED`）时，对**上一轮之前**的超长工具结果做 head 512 / tail 512 剪枝（16.3）。
- 默认不剪，只剪旧不剪新。

## 即时纠正

空响应 / 纯思考 / 参数非法 / 重复调用**不终止 run**，追加纠正消息让模型重来（16-pipelines.md 16.7），每种同一 run 内最多 2 次，超了 `RunResult.Failed`。

## 工具结果回填

- `ToolResult` 序列化为 `ChatMessage(role=TOOL, toolCallId, content)` 追加到消息历史。
- 下一次 `buildContext` 会包含这些消息（Memory Engine 的 `MessageType.TOOL_RESULT`）。
