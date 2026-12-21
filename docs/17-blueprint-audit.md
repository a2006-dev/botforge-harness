# 17 — Blueprint 对照审计报告（MemoryEngine 不变量 + Harness 加固）

> 对照对象：`Botforge Ui And Harness Blueprint.md` Section 1（记忆引擎 7 条不变量）与 Section 2（Harness 加固）。
> 审计方式：只读核对仓库源码，逐条给出 `Status | File:Line | Fix Proposal`，并为每条 Partial/Missing 写出"先红后绿"的失败测试草案（本轮不改代码）。
> 基线提交：`df97544`。

## 审计范围说明

- Blueprint 的 Section 3–6（Telegram 风格 UI、React 19 + Vite + Tailwind v4 + framer-motion + zustand 技术栈、性能预算与 Phase 2–5 路线）**不适用**于本仓库：`app` 模块是纯 Android SDK 工程（`app/build.gradle.kts` 仅依赖 `harness-*` 模块、coroutines、serialization、work-runtime、shizuku），没有 Compose、没有 Web 前端、`app/src/main` 下没有 `res/` 目录，`MainActivity.kt:59-169` 用 `LinearLayout` + `TextView` 以代码方式搭界面。UI 规范若要落地，需要先决定是引入 Compose 还是 WebView 壳，本轮不碰。
- Section 1 的检索/向量相关条款（1.1 Hybrid Retrieval、1.2 Embedding Fallback）在仓库中**完全没有 embedding 实现**（`memory-core`、`memory-storage-android`、`harness-memory-engine` 全量 grep `embedding|vector|cosine|hnsw` 无命中），因此这两条的现状是"缺失整套向量通路"，而非"已有但融合方式不对"。
- 状态口径：**Pass** = 契约已满足；**Partial** = 有等价实现但缺 Blueprint 要求的某一维度；**Missing** = 无对应实现。

---

## Section 1 — MemoryEngine 7 条不变量

| # | Invariant | Status | File:Line | Fix Proposal |
|---|---|---|---|---|
| 1.1 | Hybrid Retrieval & RRF Fusion | Missing | `memory-core/src/main/kotlin/com/botforge/memory/Engines.kt:208-232`（`retrieve()` 只走 `dao.ftsSearch` 单路，第 219 行；第 231 行用 `0.35*r + 0.25*i + 0.20*t + 0.20*c` 加权求和） | 新增 `EmbeddingIndex` 端口与 `MemoryDao` 向量查询；在 `retrieve()` 对 BM25 名次与余弦名次做 RRF `Σ 1/(60+rank)` 融合，再叠加 importance/recency/confidence 作为独立项。失败测试 `RrfFusionTest`：伪 DAO 返回 BM25 名次 [A,B,C] 与向量名次 [C,B,A]，断言融合后 B 排第一且分数等于 `1/(60+2)+1/(60+2)`。 |
| 1.2 | Temporal Decay & Superseding | Partial | 覆盖写入：`Engines.kt:129-137`（旧记录 `MemoryStatus.SUPERSEDED`，新记录 `supersedesId = existing.memoryId`）；衰减：`Engines.kt:224-231`（指数半衰期 `exp(-ln2·age/halfLife)`，不删除核心偏好）。缺 `valid_until` / 反向 `superseded_by_id` 列：`memory-core/src/main/kotlin/com/botforge/memory/Models.kt:96` 仅有前向 `supersedesId`；表结构 `memory-storage-android/src/main/kotlin/com/botforge/memory/storage/android/AndroidMemoryDao.kt:702-722` | `MemoryRecord` 增 `validUntil: Long?` 与 `supersededById: String?`，DAO 升 schema 版本并 `ALTER TABLE` 回填；`retrieve()` 过滤 `valid_until` 过期记录。失败测试 `SupersedeChainTest`：ingest 两条冲突事实（SUPERSEDE），断言旧记录 `supersededById` 指向新记录、`retrieve()` 不再返回旧事实。 |
| 1.3 | Idempotent Writes & Deduplication | Partial | 精确去重：`memory-core/src/main/kotlin/com/botforge/memory/StorageApi.kt:98-101`（`dedupKeyOf` = 规范化文本 SHA-256）；`Engines.kt:91-95`（命中即 `mergeMemorySources`）；DAO 侧兜底 `AndroidMemoryDao.kt:214-222`。无语义去重（cosine ≥ 0.92 或近似哈希） | 在 `MemoryManager.ingest` 命中 dedupKey 之前增加语义相似度检查（依赖 1.1 的 embedding 通路），阈值 0.92 时走 merge 而非 insert。失败测试 `SemanticDedupTest`：写入两条标题不同、内容近似（模拟余弦 0.95）的记忆，断言只存一条且 `sourceMessageIds` 合并。 |
| 1.4 | Scope & Tenant Isolation | Pass | DB 层硬过滤：`AndroidMemoryDao.kt:372-383`（`memoriesInScope` SQL `WHERE scope='SESSION' AND scope_id=?` 或含 `GLOBAL`）；索引 `AndroidMemoryDao.kt:723`（`idx_memories_scope ON memories(scope, scope_id, status)`）。备注：FTS 查询结果在应用层按 `scopedIds` 过滤（`AndroidMemoryDao.kt:435`、`454`），但未做 top-k 截断，不构成越界泄露 | 无需修复。可选优化：把 `scopedIds` 过滤下推到 SQL（`JOIN`/临时表），为将来向量 top-k 做准备。 |
| 1.5 | WAL Mode / Connection Pooling | Missing | `AndroidMemoryDao.kt:29-31`（`onConfigure` 只调用 `setForeignKeyConstraintsEnabled(true)`，无 WAL、无 `busy_timeout`）；`harness-android/src/main/kotlin/com/botforge/harness/android/store/RunStoreSqlite.kt:27-29` 同样为空 override | 在 `onConfigure` 增加 `db.enableWriteAheadLogging()` 与 `db.execSQL("PRAGMA busy_timeout=5000")`（`RunStoreSqlite`、`ToolLedgerSqlite`、`ApprovalStoreSqlite` 同改）。失败测试 `WalModeTest`：打开 DAO 后查 `PRAGMA journal_mode` 断言为 `wal`、`PRAGMA busy_timeout` 为 5000。 |
| 1.6 | Token-Budgeted Packing | Partial | `Engines.kt:480-482`（`ContextManager.buildContext` 用 `TokenizerRegistry.counterFor(modelId, tokenizer)` 计量）；但默认 tokenizer 是启发式 `ConservativeTokenCounter`（`memory-core/src/main/kotlin/com/botforge/memory/Contracts.kt:8-25`，CJK 1 字 1 token + 其他每 4 字符 1 token），非目标模型真实 tokenizer；预算裁剪与 `TokenBudget` 元数据齐备（`Engines.kt:776-800` `fitLines`/`truncateToTokens`） | 通过 `TokenizerRegistry.registerForModel(modelId, counter)` 绑定各模型真实 tokenizer（如 tiktoken 等价的 JVM 实现或按模型 BPE 表），默认保留保守计数作兜底。失败测试 `TokenizerExactPackingTest`：注册一个每字符 1 token 的假 tokenizer，构造超窗上下文，断言返回 `estimatedRequestTokens ≤ usable` 且 `contextUsage ≤ 1.0`。 |
| 1.7 | Embedding Failure Fallback | Missing | 无 embedding 通路，故无回退。已有的相邻兜底：FTS5→FTS4→纯表三级降级（`AndroidMemoryDao.kt:416-466`，`ftsFailuresRemaining`/`setPlainFallback`）；LLM 抽取/压缩失败计数（`harness-memory-engine/src/main/kotlin/com/botforge/harness/memory/engine/GatewayModelInvoker.kt:14-54`）与离线截断兜底（`MemoryEnginePortBridge.kt:83-159`） | 引入 embedding 客户端后：超时/限流时 `retrieve()` 直接退回 BM25 单路并返回 `embedding_degraded=true`；把失败条目写入 `embedding_retry_queue` 表由后台任务重试。失败测试 `EmbeddingFallbackTest`：注入必超时的假 embedding 客户端，断言 `retrieve()` 仍返回 BM25 结果且队列里多一条待重试记录。 |

---

## Section 2 — Harness 加固 10 项

| # | Requirement | Status | File:Line | Fix Proposal |
|---|---|---|---|---|
| 2.1 | Explicit Turn State Machine | Partial | 有持久化的 run 状态枚举 `harness-core/src/main/kotlin/com/botforge/harness/core/TaskStore.kt:11`（`PENDING/RUNNING/AWAITING_APPROVAL/COMPLETED/FAILED/CANCELLED`），`AgentRuntime.kt:469`、`476`、`550` 读写；但主循环是命令式计数器（`harness-runtime/src/main/kotlin/com/botforge/harness/runtime/AgentRuntime.kt:208-215` 的 `emptyCorrections/invalidArgumentCorrections/duplicateCorrections/consecutiveToolFailures`，第 217 行 `while (turn < maxTurns)`），无 THINKING/TOOL_CALLING/STREAMING 状态、无 `run.state_changed` 事件 | 新增 `TurnState` 枚举与 `AgentRuntime` 内单一状态迁移函数，每次迁移发 `run.state_changed` 事件并落 `RunRecord`。失败测试 `TurnStateMachineTest`：脚本化模型（先发工具调用再回文本），断言事件序列为 `PLANNING→THINKING→TOOL_CALLING→THINKING→COMPLETED`。 |
| 2.2 | Hard Guardrails & Budgets | Partial | 仅有 `maxTurns`（`AgentRuntime.kt:217`、默认值 32 在 619 行）、模型超时 120s（622 行）、工具超时 30s（620 行）、连续工具失败 3 次（633 行）、空响应/参数错误/重复调用纠正各 2 次（628 行）；无 wall-time、无 per-run token 上限、无 cost 上限；重复调用检测按 `callId`（216 行 `executedCalls`、312 行）而非 `(tool_name, args_hash)`，模型换 callId 即可绕开；无循环检测 | 新增 `RunBudget(maxSteps, maxWallTimeMs, maxInputTokens, maxOutputTokens, maxCostUsd)` 与循环检测器：同一 `(tool_name, canonicalArgsHash)` 连续 ≥3 次则中止或注入反思提示。失败测试 `LoopDetectorTest`：脚本化模型连续 3 次发出同名同参不同 callId 的调用，断言第 3 次后运行以 `FAILED("loop detected")` 结束。 |
| 2.3 | Cooperative Cancellation | Partial | `AgentRuntime.kt:173-177`（`cancel(runId)` → `job.cancel()`）；协程取消穿透模型流与工具执行（`AgentRuntime.kt:480-502`，`CancellationException` 在 497-498 行原样重抛）；`RunResult.Cancelled` 在 `harness-core/src/main/kotlin/com/botforge/harness/core/AgentRuntime.kt:28`。缺：取消时丢弃已流式产出的部分文本（`textBuffer` 在 `AgentRuntime.kt:265` 局部持有，只有流完成后才在 301 行落库），无 `status: cancelled` 的部分输出持久化 | 在取消分支用 `withContext(NonCancellable)` 把 `textBuffer` 以 assistant 消息落库并标记 cancelled。失败测试 `CancellationPartialOutputTest`：模型流发出若干 delta 后调用 `cancel()`，断言 `memoryAdapter` 收到一条含已产出前缀的 assistant 消息且运行结果为 `Cancelled`。 |
| 2.4 | JSON Schema Validation & Self-Repair | Partial | `harness-core/src/main/kotlin/com/botforge/harness/core/JsonSchema.kt:77-89`（`validateAgainstSchema` 只查 required 缺失与未知字段，不校验 type/enum/数值范围/嵌套）；自修复回路已有：`AgentRuntime.kt:326-341` 把 `"参数错误: ..."` 作为 `ToolResult.Failure` 回喂模型，最多 2 次（328 行） | 扩展为递归类型校验（string/number/integer/boolean/array/object、enum、min/max、required）；错误载荷保持紧凑结构化（路径+期望+实际）。失败测试 `JsonSchemaStrictTest`：schema 要求 `{"path": string}`，传 `{"path": 123}`，断言 `validate` 返回 INVALID 且错误含字段路径。 |
| 2.5 | Risk-Tiered HITL | Partial | 现有 `ToolSpec.effect` 只有 `READ/WRITE`（`harness-core/src/main/kotlin/com/botforge/harness/core/ToolSpec.kt:5`），`PrivilegeTier` NORMAL/SHIZUKU/ROOT（第 7 行）；决策表 `harness-tools/src/main/kotlin/com/botforge/harness/tools/DefaultPolicyEngine.kt:36-60`（ALLOW/ASK/DENY）；审批等待与超时 `DefaultApprovalService.kt:25-46`；`ApprovalResult.AllowedOnce` 已定义（`harness-core/src/main/kotlin/com/botforge/harness/core/Policy.kt:32`）但没有任何代码路径会产出它（grep 仅 `Policy.kt` 与 `DefaultApprovalService.kt:119` 映射），无"会话内永久允许" | 增 `RiskTier { READ_ONLY, REVERSIBLE_WRITE, DESTRUCTIVE_OR_EXTERNAL }` 并接入 `DefaultPolicyEngine.table`；实现 `AllowedOnce` 产出路径与会话级授权缓存。失败测试 `RiskTierApprovalTest`：DESTRUCTIVE 工具触发 `PolicyDecision.Ask` 且 `ApprovalResult.AllowedOnce` 后同会话同工具不再询问。 |
| 2.6 | Idempotency Keys | Missing | 无幂等键概念。现有去重只在单次 run 内按 `callId` 记忆结果（`AgentRuntime.kt:216`、`312`）；`harness-core/src/main/kotlin/com/botforge/harness/core/ToolExecutionLedger.kt` 的 `ToolLedgerEntry` 只有 `runId/callId/toolName/state`，无参数哈希、无唯一约束 | 生成 `idempotency_key = sha256(runId|step|toolName|canonicalArgs)`，写入 `ToolLedgerEntry` 并加唯一索引；重试命中已成功条目直接返回缓存结果。失败测试 `IdempotencyKeyTest`：同 run 同 step 同参数重放一次写工具调用，断言执行器只被调用一次且第二次返回第一次的结果摘要。 |
| 2.7 | Output Truncation & Spill-to-File | Partial（含缺陷） | 内联上限 `DEFAULT_MAX_RESULT_CHARS = 64_000`（`ToolSpec.kt:51`）而非 8KB；剪枝器 `harness-runtime/src/main/kotlin/com/botforge/harness/runtime/ToolResultPruner.kt:10-43`（头 512 + 尾 512 + 省略标记）；spill 落盘 `SpillStore.kt:9-21`（`FilesSpillStore`）在 `AgentRuntime.kt:504-519` 的 `renderResult` 中调用——**但 `pruner.prune(content, limit)` 的返回值恒 ≤ limit，导致第 508 行 `if (pruned.length <= limit) return pruned` 恒真，第 510 行的 spill 分支实际不可达**（spill 从未触发） | 把阈值降到 8KB（`8192` chars 或按 token 换算），把判定改为"原始 content 超限即 spill"，返回 head + tail + 落盘路径；修正 `renderResult` 的不可达分支。失败测试 `SpillReachabilityTest`：工具返回 20KB 内容，断言 `spillStore` 被调用一次且回喂内容含落盘路径。 |
| 2.8 | Asynchronous Post-Turn Extraction | Missing | `AgentRuntime.kt:306` 与 `366` 同步 `await` `extractLongTermMemory(session)`（定义在 373-377 行），阻塞 `RunResult.Completed` 返回；`Orchestrator.kt:141-174` 的抽取为挂起调用 | 在 `MessageProduced` 之后用独立后台 scope `launch` 抽取任务（带失败计数与重试），不再在 `drive` 内 `await`。失败测试 `AsyncExtractionTest`：注入永不返回的 `extractMemories`，断言 `handle.await()` 仍在超时内返回 `Completed`。 |
| 2.9 | Pre-Turn Injection Transparency | Missing | 引擎侧有 `injectedMemoryIds`（`memory-core/src/main/kotlin/com/botforge/memory/Models.kt:240`），但桥接层 `MemoryEnginePortBridge.toHarness`（`harness-memory-engine/src/main/kotlin/com/botforge/harness/memory/engine/MemoryEnginePortBridge.kt:229-239`）未映射该字段；核心 `ContextResult`（`harness-core/src/main/kotlin/com/botforge/harness/core/MemoryModels.kt:11-19`）无此字段；`AgentEvent` 无 `memory.injected` 事件 | 在 `ContextResult`/`MemoryContextResult` 增加 `injectedMemoryIds` 并透传，`AgentRuntime` 每轮 build 后发 `AgentEvent.MemoryInjected(ids, titles, scores)`。失败测试 `MemoryInjectedEventTest`：预置一条记忆，断言事件流里出现含该记忆 id 的 `MemoryInjected`。 |
| 2.10 | Versioned Event Envelope & Replay | Missing | `AgentEvent` 是 9 种变体的 sealed interface（`harness-core/src/main/kotlin/com/botforge/harness/core/AgentRuntime.kt:33-43`），无 `schemaVersion/seq/ts/payload`；`AgentRuntime.kt:111` `MutableSharedFlow(replay = 0)` 无法重放；无 `after_seq` / `Last-Event-ID`；无 SSE/WebSocket 服务端（grep `text/event-stream|EventSource|WebSocket` 在 `harness-android`/`harness-adapters`/`harness-core` 无命中，`AgentEventSink`（`AgentRuntime.kt:45-47`）仅内存回调） | 定义 `HarnessEventEnvelope(schemaVersion=1, runId, sessionId, seq, ts, type, payload)`；按会话维护单调 `seq` 与环形缓冲，暴露 `events(sessionId, afterSeq)`；接入 SSE/WS 输出层。失败测试 `EventEnvelopeReplayTest`：跑一次运行，记录事件后以 `afterSeq=2` 重放，断言只收到 seq>2 且连续无重复。 |
| 2.11 | Structured Trace Logs & Golden Eval | Missing | 无 JSONL/SQLite trace：grep `jsonl|trace|Trace|eval|Eval` 在 `harness-core/src/main`、`harness-runtime/src/main`、`harness-android/src/main` 无命中；`TokenMeter.kt:10-40` 只按 run 记 usage，无延迟分段（`queue_ms/memory_retrieval_ms/ttft_ms/tool_ms/total_ms`）、无成本估算；无 eval 目录 | 新增 `RunTraceStore`（JSONL append-only：prompt 快照、modelId、各阶段耗时、token 用量、估算成本）；建立 `harness-eval` 或 `eval/` 目录存 20–50 条确定性回归任务。失败测试 `TraceStoreTest`：跑一次运行，断言 trace 文件含一行完整 JSON 且耗时字段均非负。 |

---

## 缺失项失败测试草案（先红后绿清单）

| 测试类 | 目标不变量 | 断言要点 |
|---|---|---|
| `RrfFusionTest`（memory-core） | 1.1 | BM25 名次与向量名次相反时，RRF 融合分数严格等于 `Σ 1/(60+rank)`，中间项排第一 |
| `SupersedeChainTest`（memory-core） | 1.2 | SUPERSEDE 后旧记录 `supersededById` 指向新记录；`retrieve()` 不再返回旧事实 |
| `SemanticDedupTest`（memory-core） | 1.3 | 余弦 ≥ 0.92 的近重复写入只留一条，`sourceMessageIds` 合并 |
| `WalModeTest`（memory-storage-android） | 1.5 | `PRAGMA journal_mode` == `wal`，`PRAGMA busy_timeout` == 5000 |
| `TokenizerExactPackingTest`（memory-core） | 1.6 | 注册自定义 tokenizer 后打包结果 `estimatedRequestTokens ≤ usable` 且 `contextUsage ≤ 1.0` |
| `EmbeddingFallbackTest`（harness-memory-engine） | 1.7 | embedding 超时时 `retrieve()` 仍返回 BM25 结果，且重试队列新增一条 |
| `TurnStateMachineTest`（harness-runtime） | 2.1 | 事件序列包含 `run.state_changed` 且顺序符合 `PLANNING→THINKING→TOOL_CALLING→THINKING→COMPLETED` |
| `LoopDetectorTest`（harness-runtime） | 2.2 | 同名同参不同 callId 连续 3 次 → 运行 `FAILED`，原因含 loop |
| `CancellationPartialOutputTest`（harness-runtime） | 2.3 | 取消后已产出前缀作为 assistant 消息落库，结果 `Cancelled` |
| `JsonSchemaStrictTest`（harness-core） | 2.4 | 类型不符（`path: 123`）被拒，错误含字段路径 |
| `RiskTierApprovalTest`（harness-tools） | 2.5 | DESTRUCTIVE 工具触发 Ask；`AllowedOnce` 后同会话同工具免问 |
| `IdempotencyKeyTest`（harness-runtime） | 2.6 | 同 run 同 step 同参数重放，执行器只调用一次 |
| `SpillReachabilityTest`（harness-runtime） | 2.7 | 20KB 输出触发 `spillStore.spill`，回喂文本含落盘路径 |
| `AsyncExtractionTest`（harness-runtime） | 2.8 | 抽取挂起时 `await()` 仍按时返回 `Completed` |
| `MemoryInjectedEventTest`（harness-runtime） | 2.9 | 事件流出现含已注入记忆 id 的 `MemoryInjected` |
| `EventEnvelopeReplayTest`（harness-core / harness-runtime） | 2.10 | `afterSeq=2` 重放只返回 seq>2 且连续 |
| `TraceStoreTest`（harness-runtime） | 2.11 | trace 文件含完整一行 JSON，耗时字段非负 |

注：`memory-core` 当前无 `src/test` 目录（`memory-core/build.gradle.kts` 已含 `testImplementation(kotlin("test"))`，需新建测试源集）；`harness-core`、`harness-runtime`、`harness-tools`、`harness-memory-engine`、`memory-storage-android` 已有测试目录。

---

## 建议实施顺序（按风险 × 成本）

1. **先修缺陷**：2.7 `renderResult` 的 spill 不可达分支（一处逻辑错误，改动最小）。
2. **存储层并发安全**：1.5 WAL + busy_timeout（四个 SQLiteOpenHelper 同改）。
3. **运行时可观测性与止损**：2.10 事件信封/seq → 2.2 预算与循环检测 → 2.3 取消时保留部分输出 → 2.8 异步抽取。
4. **工具执行硬化**：2.4 严格 schema 校验 → 2.6 幂等键 → 2.5 风险分级与 AllowedOnce。
5. **记忆引擎检索升级**（需先决定 embedding 方案）：1.1 RRF → 1.3 语义去重 → 1.7 回退与重试队列 → 1.2 `valid_until`/反向指针 → 1.6 真实 tokenizer。
6. **Trace 与 eval**：2.11。
