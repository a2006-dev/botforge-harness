# 17 — Blueprint 对照审计报告（MemoryEngine 不变量 + Harness 加固）

> 对照对象：`Botforge Ui And Harness Blueprint.md` Section 1（记忆引擎 7 条不变量）与 Section 2（Harness 加固）。
> 审计方式：只读核对仓库源码，逐条给出 `Status | File:Line | Fix Proposal`。
> 基线提交：`2a39818`（当前 HEAD）。本文在 hardening（1.1–1.7、2.1–2.11）与 UI 实现两轮之后重新刷新，**Status 列反映 HEAD 源码树**，不再是 `df97544` 时期的空白基线。

## 审计范围说明

- `app` 模块已是 **Jetpack Compose** 工程：`app/build.gradle.kts:26` `compose = true`、`:44` Compose BOM `2026.12.00`、`:53` `activity-compose:1.13.1`；`MainActivity.kt:11-21` 是 `ComponentActivity` + `setContent { BotForgeApp(vm) }`。`app/src/main/kotlin/com/botforge/harness/app/ui/` 下有完整 Telegram 风格自适应外壳（`Shell.kt`、`Header.kt`、`ThreadList.kt`、`ChatThread.kt`、`MessageBubble.kt`、`ToolPills.kt`、`ApprovalCard.kt`、`Composer.kt`、`Inspector.kt`、`Dialogs.kt`、`Theme.kt`、`Motion.kt`、`ChatState.kt`、`ChatViewModel.kt`、`Markdown.kt`、`UiUtil.kt`、`Locals.kt`，约 4200 行）。
- Section 3（UI/UX）因此**部分适用**，下面单列已实现与近似实现两项。
- Section 4–6（React 19 + Vite + Tailwind v4 + framer-motion + zustand 技术栈、Web 性能预算、Phase 2–5 路线）仍不适用于本仓库：没有 Web 前端，客户端是原生 Compose。
- 状态口径：**Pass** = 契约已满足；**Partial** = 主体实现并有用例，但存在明确的生产路径缺口；**Missing** = 无对应实现。

### Section 3 已实现项（`app/src/main/kotlin/com/botforge/harness/app/ui/`）

- 语义色 token，暗/亮双套：`Theme.kt:35-60`（`DarkColors`/`LightColors` + `darkColorScheme`/`lightColorScheme`）。
- 56px 半透明 header：`Header.kt:78-79`（`height(56.dp)` + `surface.copy(alpha = 0.82f)`）。
- 三断点自适应外壳 + 可拖拽 rail + Inspector 抽屉：`Shell.kt:116-121`（`>=1200dp` desktop、`768–1200dp` tablet、其余 mobile）、`:121-140` rail 宽 240–420dp 可拖拽、`:190-245` Inspector 侧栏/抽屉。
- 文件夹 tab + 滑动下划线 + 模糊过滤：`ThreadList.kt:49-75`（`FolderTab`）、`:106-155`（`Animatable` 下划线）、`:78`（`fuzzyMatch`，`UiUtil.kt:32`）。
- 32px 工具胶囊 + 折叠组胶囊：`ToolPills.kt:59`、`:123`、`:142`（`ToolGroupPillRow`）。
- 琥珀色审批卡 + AllowedOnce + 快捷键：`ApprovalCard.kt:79-88`（`colors.warning`）、`:118`（`ApprovalResult.AllowedOnce`）、`:60-70`（Esc / Ctrl+Enter）。
- `N memories used` 徽标联动 Inspector 记忆页：`MessageBubble.kt:182-193`、`:146`（`onMemoryBadgeClick` → `Shell.kt:168-169` `InspectorTab.MEMORY`）。
- 自增高输入框 + `/`、`@` 弹层 + 附件 chip：`Composer.kt:180-195`（`heightIn` + `BasicTextField`）、`:71-78`（`/` 与 `@` 触发）、`:110-113`（附件 chip 删除）。
- 消息分组 120s + 16/6px 圆角：`ChatThread.kt:128-131`、`:206`（`GROUP_WINDOW_MS = 120_000L`）、`MessageBubble.kt:67-73`。
- spring 动效常量 + 降低动效：`Motion.kt:14`（`LocalReducedMotion`）、`:34-55`（damping/stiffness）、`:42-55`（reduced 时退化为 tween）。
- 900ms 日期胶囊：`ChatThread.kt:74-97`、`:208`（`PILL_IDLE_MS = 900L`）。
- 回到底部 FAB：`ChatThread.kt:155-170`（`fabScale` + `Motion.fab`）。

### Section 3 近似实现项

- header 模糊是 alpha 覆盖层（`Header.kt:79`），不是真实 backdrop blur / `RenderEffect`。
- 列表虚拟化用 `LazyColumn`（`ThreadList.kt:200`、`ChatThread.kt` 同理），不是手写 recycler + 复用池。
- 没有 Android 端拖拽上传附件（`ui/` 内无 `dragAndDrop`/`onDrop`），附件只能经系统选择器。
- Send↔Stop 是 scale 交叉淡入（`Composer.kt:224-244`，`Icons.Default.Stop`/`Send` + `sendScale`），不是路径 morph。

---

## Section 1 — MemoryEngine 7 条不变量

| # | Invariant | Status | File:Line | Fix Proposal |
|---|---|---|---|---|
| 1.1 | Hybrid Retrieval & RRF Fusion | Partial | `memory-core/src/main/kotlin/com/botforge/memory/RrfFusion.kt:4`（`fuse(lists, k = 60)`，`Σ 1/(k+rank)`）；`memory-core/src/main/kotlin/com/botforge/memory/Engines.kt:227`（`ftsSearch`）+ `:254`（`vectorSearch`）+ `:260`（`RrfFusion.fuse(listOf(ftsRanked, vectorRanked))`）；用例 `memory-core/src/test/kotlin/com/botforge/memory/RrfFusionTest.kt:8-22` | Remaining gap: 生产装配不注入 embedding provider —— `Orchestrator.kt:128` `MemoryManager(dao, tokenizer)`、`MemoryEngines.create`（`Orchestrator.kt:317-330`）均无 `EmbeddingProvider` 参数，`Engines.kt:230` 的 `provider == null` 使 `retrieve()` 恒走 FTS 单路，RRF 只在测试里被执行。 |
| 1.2 | Temporal Decay & Superseding | Partial | `memory-core/src/main/kotlin/com/botforge/memory/Models.kt:102-103`（`validUntil`、`supersededById`）；`Engines.kt:321-332`（`supersede()` 写双向指针 + `validUntil`）；`Engines.kt:283`（指数半衰期 `exp(-ln2·age/halfLife)`）；`memory-storage-android/src/main/kotlin/com/botforge/memory/storage/android/AndroidMemoryDao.kt:394`、`:411-413`（显式列 `valid_until, superseded_by_id`）、`:452-459`（映射）、`:57-63`（v4 迁移）；用例 `memory-storage-android/src/test/kotlin/com/botforge/memory/storage/android/SupersedeChainTest.kt:62-90` | Remaining gap: `Engines.kt:130-131` ingest 的 `SUPERSEDE` 分支只置 `SUPERSEDED` + version+1，未回填 `supersededById`/`validUntil`（只有 `supersede()` 走全字段）；`retrieve()`（`Engines.kt:209-222`）不按 `validUntil` 过滤过期记录。 |
| 1.3 | Idempotent Writes & Deduplication | Partial | `Engines.kt:92-95`（精确 dedupKey 命中即 `mergeMemorySources`）；`Engines.kt:296-307`（`deduplicateSemantically`，余弦 ≥ 0.92）、`:309-318`（`ingestDeduped`）、`:346`（`SEMANTIC_DEDUP_THRESHOLD = 0.92`）；`memory-core/src/main/kotlin/com/botforge/memory/StorageApi.kt`（`dedupKeyOf`）；用例 `memory-core/src/test/kotlin/com/botforge/memory/SemanticDedupTest.kt` | Remaining gap: 生产抽取事务调用的是 `ingest(...)`（`Orchestrator.kt:199`），不是 `ingestDeduped(...)`，语义去重未进入写入路径（且依赖 1.1 的 provider 接线）。 |
| 1.4 | Scope & Tenant Isolation | Pass | `AndroidMemoryDao.kt:409-419`（`memoriesInScope` SQL `WHERE ... ((scope='SESSION' AND scope_id=?) OR scope='GLOBAL')`）；`:859`（`idx_memories_scope ON memories(scope, scope_id, status)`）；向量检索同样在 SQL 层限定候选 `:568-597`（`WHERE memory_id IN (scoped ids)`） | — |
| 1.5 | WAL Mode / Connection Pooling | Pass | `AndroidMemoryDao.kt:22-26`（init 里 `helper.setWriteAheadLoggingEnabled(true)`，故意不放在 `onConfigure` 以避开 Robolectric 列元数据问题）、`:88-92`（`PRAGMA busy_timeout = 5000`）；`harness-android/src/main/kotlin/com/botforge/harness/android/store/RunStoreSqlite.kt:27-31`、`ToolLedgerSqlite.kt:20-24`、`ApprovalStoreSqlite.kt:19-23` 同构；用例 `memory-storage-android/src/test/kotlin/com/botforge/memory/storage/android/WalModeTest.kt:33-36`、`harness-android/src/test/kotlin/com/botforge/harness/android/store/StoreWalModeTest.kt:53-58` | — |
| 1.6 | Token-Budgeted Packing | Partial | `memory-core/src/main/kotlin/com/botforge/memory/Contracts.kt:27-70`（`TokenizerRegistry.register/registerForModel/counterFor`）、`:8-25`（`ConservativeTokenCounter`）；`Engines.kt:581-600`（`buildContext` 按 tokenizer 计量）、`:791`（返回 `estimatedRequestTokens`/`contextUsage`）、`:880`/`:894`（`fitLines`/`truncateToTokens` 裁剪）；用例 `memory-core/src/test/kotlin/com/botforge/memory/TokenizerExactPackingTest.kt` | Remaining gap: 全仓无 `registerForModel` 调用，也没有任何真实模型 BPE/tiktoken 计数实现，默认仍是启发式计数；该用例只断言注册表解析与保守计数，未断言打包上限。 |
| 1.7 | Embedding Failure Fallback | Partial | `memory-core/src/main/kotlin/com/botforge/memory/EmbeddingPort.kt:3-6`（`EmbeddingProvider.embed`）；`Engines.kt:230-247`（失败置 `providerFailed` → `degraded`，退回 FTS 单路返回）、`:240`（`dao.enqueueEmbeddingRetry(id, "query_embedding_failed")`）；`AndroidMemoryDao.kt:609-624`（`embedding_retry_queue` 写入 + 计数）；用例 `memory-core/src/test/kotlin/com/botforge/memory/EmbeddingFallbackTest.kt:38-56` | Remaining gap: provider 未接线（同 1.1），回退分支在生产不可达；`embedding_retry_queue` 只有写入与计数，没有后台消费/重试任务。 |

---

## Section 2 — Harness 加固 11 项

| # | Requirement | Status | File:Line | Fix Proposal |
|---|---|---|---|---|
| 2.1 | Explicit Turn State Machine | Pass | `harness-core/src/main/kotlin/com/botforge/harness/core/TurnState.kt:3`（9 态枚举）；`harness-core/src/main/kotlin/com/botforge/harness/core/AgentRuntime.kt:43`（`AgentEvent.StateChanged`）；`harness-runtime/src/main/kotlin/com/botforge/harness/runtime/AgentRuntime.kt:218`、`:322`、`:376`、`:517`、`:612`、`:638-647`（`transition()` + `terminalStateOf`）；用例 `harness-runtime/src/test/kotlin/com/botforge/harness/runtime/TurnStateMachineTest.kt:123-177` | — |
| 2.2 | Hard Guardrails & Budgets | Partial | `harness-runtime/.../AgentRuntime.kt:115-120`（wall-time 与 input/output/cost 预算参数）、`:249-258`（wall-time、output-token、cost 检查）、`:316-320`（input-token 检查）、`:387`（`signatureRepeats >= MAX_IDENTICAL_CALL_REPEATS`）、`:876`（`MAX_IDENTICAL_CALL_REPEATS = 3`）、`:881`（`DEFAULT_MAX_WALL_TIME_MS = 600_000L`）；用例 `RunBudgetTest.kt`、`LoopDetectorTest.kt:107` | Remaining gap: token/cost 预算默认 `0`（关闭），`app/src/main/kotlin/com/botforge/harness/app/HarnessHolder.kt:84-107` 与设置界面均未传 `maxInputTokensPerRun/maxOutputTokensPerRun/maxCostUsdPerRun`（字段在 `HarnessAssembly.kt:86-88`），生产实际只受 `maxTurns` + wall-time 约束。 |
| 2.3 | Cooperative Cancellation | Pass | `harness-runtime/.../AgentRuntime.kt:198-201`（`cancel(runId)`）、`:342-345`（`catch CancellationException` → `persistPartialOutput` 后重抛）、`:474-480`（`withContext(NonCancellable)` 落 assistant 部分输出）；用例 `harness-runtime/src/test/kotlin/com/botforge/harness/runtime/CancellationPartialOutputTest.kt:129-136`（断言 `RunResult.Cancelled` + 已产出前缀落库） | — |
| 2.4 | JSON Schema Validation & Self-Repair | Pass | `harness-core/src/main/kotlin/com/botforge/harness/core/JsonSchema.kt:81`（`validateAgainstSchema`）、`:88`（`validateElement` 递归）、`:183`/`:200`/`:213`/`:241`（number/string/array/object 分支）；自修复 `harness-runtime/.../AgentRuntime.kt:410-419`（`"参数错误: ..."` 回喂，`MAX_CORRECTION_LIMIT = 2` 于 `:865`）；用例 `harness-core/src/test/kotlin/com/botforge/harness/core/JsonSchemaStrictTest.kt:16-71` | — |
| 2.5 | Risk-Tiered HITL | Pass | `harness-core/src/main/kotlin/com/botforge/harness/core/ToolSpec.kt:9`（`RiskTier`）、`:23`（`riskTier` 字段）；`harness-core/src/main/kotlin/com/botforge/harness/core/SessionApprovalGrants.kt:5-35`；`harness-tools/src/main/kotlin/com/botforge/harness/tools/DefaultPolicyEngine.kt:51-64`（`applyRiskTier` + `recordApprovalResult` 落 grant）；`DefaultApprovalService.kt:85-88`（`allowOnce`）；UI 出口 `app/.../ui/ApprovalCard.kt:118`；用例 `harness-tools/src/test/kotlin/com/botforge/harness/tools/RiskTierApprovalTest.kt:55-107` | — |
| 2.6 | Idempotency Keys | Pass | `harness-core/src/main/kotlin/com/botforge/harness/core/ToolExecutionLedger.kt:13`（`idempotencyKey`）；`harness-android/src/main/kotlin/com/botforge/harness/android/store/ToolLedgerSqlite.kt:150`（`idx_ledger_idempotency`）、`:162`/`:178`（读写列）；生成与重放 `harness-runtime/.../AgentRuntime.kt:405`（`idempotencyKey(runId, turn, call.name, argsHash)`）、`:422-426`（命中缓存直接返回）、`:585-595`（`cachedLedgerResult`）；用例 `harness-core/src/test/kotlin/com/botforge/harness/core/IdempotencyKeyTest.kt`、`harness-runtime/src/test/kotlin/com/botforge/harness/runtime/IdempotentToolReplayTest.kt`、`harness-android/src/test/kotlin/com/botforge/harness/android/store/ToolLedgerSqliteIdempotencyTest.kt` | — |
| 2.7 | Output Truncation & Spill-to-File | Pass | `harness-runtime/.../AgentRuntime.kt:679-694`（`renderResult`：原始长度 ≥ 阈值即 spill，回喂 `prune(min(limit, SPILL_PREVIEW_CHARS))` + 落盘路径）、`:874`（`SPILL_THRESHOLD_CHARS = 8_192`）、`:875`（`SPILL_PREVIEW_CHARS = 2_048`）；`harness-runtime/.../SpillStore.kt:9-21`；用例 `harness-runtime/src/test/kotlin/com/botforge/harness/runtime/SpillReachabilityTest.kt` | — |
| 2.8 | Asynchronous Post-Turn Extraction | Pass | `harness-runtime/.../AgentRuntime.kt:372`、`:459`（触发点）、`:466-472`（`launchMemoryExtraction` 在独立 `scope.launch` 内 `runCatching`，不阻塞 `RunResult.Completed`）；用例 `harness-runtime/src/test/kotlin/com/botforge/harness/runtime/AsyncExtractionTest.kt:118`（抽取挂起时仍按时返回 `Completed`） | — |
| 2.9 | Pre-Turn Injection Transparency | Pass | `harness-core/src/main/kotlin/com/botforge/harness/core/MemoryModels.kt:19`（`ContextResult.injectedMemoryIds`）；`memory-core/.../Models.kt:242`；桥接 `harness-memory-engine/.../MemoryEnginePortBridge.kt:238`（透传）；事件 `harness-core/.../AgentRuntime.kt:44`（`AgentEvent.MemoryInjected`）与 `harness-runtime/.../AgentRuntime.kt:288-293`（每轮 build 后发事件）；用例 `harness-runtime/src/test/kotlin/com/botforge/harness/runtime/MemoryInjectedEventTest.kt`、`harness-core/src/test/kotlin/com/botforge/harness/core/ContextResultInjectedIdsTest.kt` | — |
| 2.10 | Versioned Event Envelope & Replay | Partial | `harness-core/src/main/kotlin/com/botforge/harness/core/EventEnvelope.kt:9`（`EVENT_SCHEMA_VERSION = 1`）、`:11-30`（`HarnessEventEnvelope`：schemaVersion/runId/sessionId/seq/ts/type/payload）、`:155-199`（`EventJournal`：每会话单调 seq、环形缓冲、`replay(afterSeq)`）；`harness-runtime/.../EventStreamTransport.kt:21`（`parseResumeCursor` 读 `Last-Event-ID`/`?after_seq`）、`:46`（`SseFrameEncoder`）、`:95-160`（`EventStreamService.replay`/`sseEndpointDescription`）；本地 HTTP 监听器 `harness-runtime/.../EventStreamServer.kt:55`（`start()`/`stop()`，`:71-92`）；用例 `harness-core/src/test/kotlin/com/botforge/harness/core/EventEnvelopeReplayTest.kt`、`harness-runtime/src/test/kotlin/com/botforge/harness/runtime/EventStreamTransportTest.kt`、`harness-runtime/src/test/kotlin/com/botforge/harness/runtime/EventStreamServerTest.kt` | Remaining gap: 服务端与传输层已完成，但 `app` 侧没有任何 `EventStreamServer`/`EventStreamService` 引用，UI 仍直连 runtime 事件流，`after_seq` 断线续传尚未接到客户端。 |
| 2.11 | Structured Trace Logs & Golden Eval | Partial | `harness-runtime/.../RunTraceStore.kt:9-22`（`RunTraceEntry`：queue/memoryRetrieval/model/tool/total + token + 估算成本）、`:28-54`（`JsonlTraceStore` append-only JSONL）；装配 `harness-runtime/.../HarnessAssembly.kt:191`（`runs.jsonl`）；语料 `eval/golden_tasks.jsonl`（29 条）+ `eval/README.md`；用例 `harness-runtime/src/test/kotlin/com/botforge/harness/runtime/TraceStoreTest.kt:114-125`、`harness-runtime/src/test/kotlin/com/botforge/harness/runtime/GoldenEvalTest.kt:58-107` | Remaining gap: trace 缺 blueprint 要求的 `ttft_ms` 与 prompt 快照（`RunTraceEntry` 无对应字段），延迟分段只有 queue/memoryRetrieval/model/tool/total。 |

---

## 缺失项失败测试草案（先红后绿清单）

| 测试类 | 目标不变量 | 断言要点 |
|---|---|---|
| `RrfFusionTest`（`memory-core/src/test/kotlin/com/botforge/memory/RrfFusionTest.kt`）(implemented) | 1.1 | RRF 分数严格等于 `Σ 1/(60+rank)`，双榜命中项排第一 |
| `SupersedeChainTest`（`memory-storage-android/src/test/kotlin/com/botforge/memory/storage/android/SupersedeChainTest.kt`）(implemented) | 1.2 | 旧记录 `supersededById`/`validUntil` 持久化可回读，v3→v4 迁移补列 |
| `SemanticDedupTest`（`memory-core/src/test/kotlin/com/botforge/memory/SemanticDedupTest.kt`）(implemented) | 1.3 | 余弦 ≥ 0.92 的近重复只留一条，`sourceMessageIds` 合并 |
| `WalModeTest`（`memory-storage-android/src/test/kotlin/com/botforge/memory/storage/android/WalModeTest.kt`）(implemented) | 1.5 | `PRAGMA journal_mode` == `wal`，`PRAGMA busy_timeout` == 5000；另 `harness-android/src/test/kotlin/com/botforge/harness/android/store/StoreWalModeTest.kt` 覆盖 Run/Ledger/Approval 三个 store |
| `TokenizerExactPackingTest`（`memory-core/src/test/kotlin/com/botforge/memory/TokenizerExactPackingTest.kt`）(implemented) | 1.6 | 自定义 tokenizer 注册与解析、保守计数口径（尚未断言打包上限，见 1.6 剩余缺口） |
| `EmbeddingFallbackTest`（`memory-core/src/test/kotlin/com/botforge/memory/EmbeddingFallbackTest.kt`）(implemented) | 1.7 | provider 返回 null 时退回 FTS 结果、`embeddingDegraded=true`、重试队列按 20 条封顶 |
| `TurnStateMachineTest`（`harness-runtime/src/test/kotlin/com/botforge/harness/runtime/TurnStateMachineTest.kt`）(implemented) | 2.1 | `StateChanged` 序列符合 `PLANNING→THINKING→TOOL_CALLING→…→COMPLETED` |
| `LoopDetectorTest`（`harness-runtime/src/test/kotlin/com/botforge/harness/runtime/LoopDetectorTest.kt`）(implemented) | 2.2 | 同名同参不同 callId 连续 3 次 → `FAILED`，原因含 loop；`RunBudgetTest` 覆盖 output-token/cost/wall-time |
| `CancellationPartialOutputTest`（`harness-runtime/src/test/kotlin/com/botforge/harness/runtime/CancellationPartialOutputTest.kt`）(implemented) | 2.3 | 取消后已产出前缀作为 assistant 消息落库，结果 `Cancelled` |
| `JsonSchemaStrictTest`（`harness-core/src/test/kotlin/com/botforge/harness/core/JsonSchemaStrictTest.kt`）(implemented) | 2.4 | 类型不符（`path: 123`）被拒，错误含 `path=$.path`/`expected`/`actual`；嵌套数组带下标路径 |
| `RiskTierApprovalTest`（`harness-tools/src/test/kotlin/com/botforge/harness/tools/RiskTierApprovalTest.kt`）(implemented) | 2.5 | DESTRUCTIVE 首次 Ask；`AllowedOnce` 后同会话同工具免问、跨会话仍 Ask |
| `IdempotencyKeyTest`（`harness-core/src/test/kotlin/com/botforge/harness/core/IdempotencyKeyTest.kt`）(implemented) | 2.6 | 键由 runId/turn/toolName/规范化参数派生；另有 `harness-runtime/.../IdempotentToolReplayTest.kt`（执行器只调一次）与 `harness-android/.../ToolLedgerSqliteIdempotencyTest.kt`（索引与读写） |
| `SpillReachabilityTest`（`harness-runtime/src/test/kotlin/com/botforge/harness/runtime/SpillReachabilityTest.kt`）(implemented) | 2.7 | 超 8KB 输出触发 `spillStore.spill`，回喂文本含落盘路径 |
| `AsyncExtractionTest`（`harness-runtime/src/test/kotlin/com/botforge/harness/runtime/AsyncExtractionTest.kt`）(implemented) | 2.8 | 抽取挂起时 `await()` 仍按时返回 `Completed` |
| `MemoryInjectedEventTest`（`harness-runtime/src/test/kotlin/com/botforge/harness/runtime/MemoryInjectedEventTest.kt`）(implemented) | 2.9 | 事件流出现含已注入记忆 id 的 `MemoryInjected`；`harness-core/.../ContextResultInjectedIdsTest.kt` 覆盖契约字段 |
| `EventEnvelopeReplayTest`（`harness-core/src/test/kotlin/com/botforge/harness/core/EventEnvelopeReplayTest.kt`）(implemented) | 2.10 | seq 每会话单调、`replay(afterSeq=2)` 只返回 seq>2、环形缓冲淘汰最旧、会话序列独立 |
| `TraceStoreTest`（`harness-runtime/src/test/kotlin/com/botforge/harness/runtime/TraceStoreTest.kt`）(implemented) | 2.11 | trace 文件含完整一行 JSON，耗时字段非负；`GoldenEvalTest` 跑 29 条语料并校验最终状态/工具执行次数/注入记忆 id |

注：原草案的模块归属已按实际落点修正（`SupersedeChainTest` 落在 `memory-storage-android`，`EmbeddingFallbackTest`、`IdempotencyKeyTest` 落在 `memory-core` / `harness-core`）。`memory-core`、`harness-core`、`harness-runtime`、`harness-tools`、`memory-storage-android`、`harness-android` 均已有测试源集。

---

## Remaining work

按价值排序，只列仍存在的缺口（已完成项保留一行结论，便于回溯）：

1. ~~**接线 embedding provider**~~ —— 已完成（`d463a82`）。`MemoryEngines.create` 与 `MemoryManager` 均带 `embeddingProvider` 参数，`MemoryEngineFactory.createPort` 注入本地 provider；`EmbeddingProviderWiringTest` 覆盖。1.1 的 RRF 与 1.7 回退分支在生产可达。
2. ~~**抽取写入改走语义去重**~~ —— 已完成（`d2599ef`）。`Orchestrator` 抽取事务改为 `txManager.ingestDeduped(...) ?: txManager.ingest(...)`；`IngestDedupedWritePathTest` 断言近重复只留一条并合并 `sourceIds`。1.3 阈值生效。
3. ~~**重试队列后台消费**~~ —— 已完成（`e5c4b46`）。`MemoryManager.retrieve` 在 provider 存在且队列非空时 `runBlocking { drainEmbeddingRetries() }`；`AndroidMemoryDao` 读 `embedding_retry_queue` 并重投 embedding；`EmbeddingRetryDrainTest` 覆盖。1.7 闭合。
4. **2.10 客户端续传（剩余缺口，明确受限）**：`EventStreamServer`/`EventStreamService`/`SseFrameEncoder`/`parseResumeCursor` 均已在 `harness-runtime` 落地并有 `EventStreamServerTest`/`EventStreamTransportTest`；`app/.../HarnessHolder.kt` 已启动 server 并暴露 `eventStreamEndpoint(sessionId, afterSeq)`。**未完成部分**：`ChatViewModel` 仍直连 `runtime.observe(runId)`，没有走 SSE 帧。根因是仓库里只有 `AgentEvent.toEnvelope(...)` 这一单向编码（`harness-core/.../EventEnvelope.kt:21`），**没有 envelope → `AgentEvent` 的反向解码器**，而 UI 需要的是结构化的 `AgentEvent`（`ModelDelta`/`ToolRequested`/`ApprovalAsked`…）才能驱动气泡与审批卡。要闭合需先在 `harness-core` 补一个 `HarnessEventEnvelope.toAgentEvent()`（镜像 `describe()` 的 12 个分支，含 `RunResult`/`ToolResult`/`ApprovalOutcome` 的反序列化），再让 `ChatViewModel` 从 SSE 帧走同一 `onEvent(...)`。当前 UI 进程内消费与 server 端 journal 共用同一 `EventJournal`，因此外部客户端续传已可用，UI 侧续传收益仅限于进程外重连场景。
5. ~~**1.2 补齐**~~ —— 已完成（`6796701`）。ingest 的 SUPERSEDE 分支回填 `supersededById`/`validUntil`，`retrieve()` 按 `validUntil` 过滤过期记录；`ValidityWindowTest` 覆盖。
6. ~~**2.2 生效化**~~ —— 已完成（`b46c3e2`）。设置界面暴露 per-run `maxInputTokensPerRun`/`maxOutputTokensPerRun`/`maxCostUsdPerRun` 并透传 `HarnessConfig`。
7. ~~**2.11 补字段**~~ —— 已完成（`a370a13`）。`RunTraceEntry` 增加 `ttftMs` 与 prompt 快照（`promptChars` + 截断快照），`TraceStoreTest` 断言非负与快照存在。
8. **1.6 真实 tokenizer（明确受限）**：`TokenizerRegistry.registerForModel` 全仓仍无调用，也没有任何真实 BPE/tiktoken 词表或依赖。仓库离线、无新增依赖、无模型词表文件，无法在不引入外部数据的前提下实现真实 BPE 计数；`ConservativeTokenCounter`（CJK 逐字 + ASCII/4）是当前唯一可行口径。要闭合需引入 `tiktoken`/`jtokkit` 依赖或自带 `.tiktoken` 词表，属于依赖与体积决策，非本仓库可自行决定。`TokenizerExactPackingTest` 仍只断言注册表解析与保守计数口径，未断言打包上限。
