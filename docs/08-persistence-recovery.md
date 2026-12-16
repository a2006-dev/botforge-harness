# 08 — 任务持久化与恢复

## 目标

- 安卓会杀进程。进程死了，正在跑的任务要能**接着跑**，不是从头来。
- 每一步状态可查、可恢复、不重复副作用。

## 存什么

`RunRecord`（见 03-contracts.md）存在 SQLite（`harness.db`，与 Memory Engine 分库，见 `decisions.md`）。

表：`runs`

| 列 | 说明 |
|---|---|
| `run_id` | PK |
| `session_key` | `platform\|account\|chatType\|chatId` |
| `state` | PENDING / RUNNING / AWAITING_APPROVAL / COMPLETED / FAILED / CANCELLED |
| `turns` | 已执行轮次 |
| `last_message` | 最后一条 assistant 文本（可空） |
| `pending_tool_calls` | JSON：已发出但未完成的工具调用 |
| `created_at` / `updated_at` | epoch ms |

## 写时机

- 启动 run → `create(state=RUNNING)`。
- 每轮结束 → `update(turns, last_message)`。
- 工具调用前 → 记 `pending_tool_calls`。
- 工具完成 → 清对应 call、更新。
- 结束 → `state=COMPLETED/FAILED/CANCELLED`。

结果：任一时刻进程死，`runs` 表里有一条 `RUNNING` 或 `AWAITING_APPROVAL` 的记录。

## 恢复

App 启动 → `Scheduler.recover()`：

```
findIncomplete()  // state in (RUNNING, AWAITING_APPROVAL)
  │
  ├─ RUNNING   → 重新启动 AgentRuntime.run，从当前 turns 续
  ├─ AWAITING_APPROVAL → 重发审批请求，等用户回
  └─ 其余       → 不动
```

### 怎么"续"

- `turns` 记录已完成的轮次；恢复时从下一轮开始。
- 已完成的工具调用结果已经在 Memory Engine 的消息历史里（`appendToolMessage`），不会重做。
- `pending_tool_calls` 若存在：这些调用在崩溃前**已发起但未完成**。恢复策略：
  - **优先**：不重做，把它们标为"结果未知"，交回模型决定（模型可重新调用）。
  - 对**只读且幂等**的工具，可安全重跑一次。
  - 对**写工具**，一律不自动重跑（避免重复副作用），标未知，让模型/用户定夺。

## 调度器

```kotlin
interface Scheduler {
    suspend fun recover()
    fun schedule(runId: String)
    suspend fun cancelScheduled(runId: String)
}
```

- 前台服务在跑时，`Scheduler` 只负责新 run 的入队。
- 恢复在 App 启动时执行一次。
- WorkManager **只**用于"后台可用时收尾"这类杂活，不承担主循环（见 `decisions.md`）。

## 与 Memory Engine 的关系

- Memory Engine 存"消息历史 + 记忆 + 摘要"。
- Harness 的 `runs` 表存"任务状态机"。
- 两者**分库**：`harness.db` vs `memengine.db`。
- 恢复时两边对齐：消息历史从 memory 读，状态从 runs 读。

## 不做

- 不做事件溯源（event sourcing）。
- 不做多机同步。
- 不做"部分回滚"。

## 一个边界：审批中的状态

`AWAITING_APPROVAL` 被持久化后，进程死了恢复时：
- 审批请求仍有效（未超时）→ 重发提示，继续等。
- 已超时 → 视为 Denied，继续。
