# 关键决策与备选

> 每条：决定 + 理由 + 备选 + 为什么不选。

## 决策索引

- D1–D15 见下；D16 存储分库；D17 插件生态轻量市场；D18 管线与兜底（16-pipelines）；D19 子代理（15-subagents）；D20 市场目录放 GitHub + 签名未定。

## D1 — 语言/运行时：Kotlin 原生（不是 Node）

- **决定**：Android 原生 Kotlin App。
- **理由**：用户要求"Android 原生应用、Kotlin、JVM 17、minSdk 26"。
- **备选**：Node（LuckyLilliaBot 那样跑在安卓上）。
- **为什么不选**：Node 能热插拔 npm 插件，但那是另一个运行时；记忆引擎是 Kotlin/JVM，切 Node 后要么跨进程调用、要么重写，都不划算。

## D2 — Kotlin 版本

- **决定**：**不钉 1.9.22**，按"GitHub CI 能构建"选一个让生态好用的版本（候选 2.0+）。
- **理由**：用户确认可放宽。钉 1.9.22 会导致：官方 MCP kotlin-sdk 要 2.4+、koog 要 2.3+、Room 2.7+ 要 2.0+、workflow-kotlin 要 2.5+。
- **备选**：坚持 1.9.22。
- **代价**：坚持的话 MCP 要自己写、Room 只能 ≤2.6.1、很多框架用不了。

## D3 — 存储：SQLite（SQLiteOpenHelper），不用 Room

- **决定**：`SQLiteOpenHelper` 裸写。
- **理由**：记忆引擎就是裸 SQLite（`AndroidMemoryDao`），保持一致；少一个依赖；不受 Room 版本围栏影响。
- **备选**：Room。
- **为什么不选**：Room 新版本要 Kotlin 2.0+（D2 已放宽但仍多一个依赖），且与引擎做法不一致。

## D4 — 执行归属：前台服务（dataSync），不是 WorkManager

- **决定**：`Service.startForeground()` + `foregroundServiceType="dataSync"` + `WAKE_LOCK`。
- **理由**：四个真实安卓 Agent 项目都这么做；WorkManager 不适合"边聊边想边调工具"的长任务。
- **备选**：WorkManager。
- **为什么不选**：WorkManager 适合延迟/重试杂活，不能承载流式长循环。
- **WorkManager 用途**：仅做"崩溃后收尾"这类杂活。

## D5 — 工具调用协议：结构化 JSON

- **决定**：`ToolCall(callId, name, arguments)` 结构化，是唯一 harness IR。
- **理由**：Operit v1 用文本 XML 标记，需要 `detectAndRepairTruncatedToolRound` 之类修补；结构化更稳。
- **备选**：文本/XML 标记。
- **为什么不选**：脆。

## D6 — MCP：自写 Streamable-HTTP JSON-RPC 客户端

- **决定**：自己写，复用 OkHttp。
- **理由**：官方 kotlin-sdk 要 Kotlin 2.4+/Ktor 3.6/coroutines 1.11，Android target 未合并（minSdk 28）。
- **备选**：官方 kotlin-sdk。
- **为什么不选**：版本与 Android 障碍。
- **不做**：SSE（上游弃用）、stdio（Android 无管道）、OAuth DCR。

## D7 — 插件：目录 + 描述符注册（第一版），不做脚本沙箱/独立进程

- **决定**：`plugins/<id>/plugin.json` 描述符；工具/技能是已编译进 APK 的注册表；热插拔=启停/重载/配置。
- **理由**：Android 原生不能中途装新代码；脚本引擎（Operit 用 JS）复杂且文档自己说不是真隔离；独立进程在 Android 不干净。
- **备选**：脚本引擎（B）、独立进程（C）。
- **以后**：要"用户真装新插件"再上 B。

## D8 — 权限：指令级（OWNER/ADMIN/EVERYONE），不做逐动作表

- **决定**：每个工具声明"谁能用"；身份从平台事件读；主人列表配置。
- **理由**：LuckyLilliaBot 就是这么做的；逐动作表复杂且没必要（管理动作平台会兜底）。
- **备选**：逐动作权限引擎 / 让模型自己判断。
- **为什么不选**：逐动作太重；纯模型判断是软的挡不住。

## D9 — 事件/并发：Kotlin Flow，不用 EventBus/RxJava

- **决定**：`Flow<AgentEvent>`、`SharedFlow` 观察、协程 Job 取消。
- **理由**：原生、与 coroutines 一体；真实安卓项目都这么用。
- **备选**：EventBus / RxJava。
- **为什么不选**：多余依赖。

## D10 — 任务状态：自带 `harness.db`，与记忆引擎分库

- **决定**：`harness.db` 存 `runs` 表；`memengine.db` 归记忆引擎。
- **理由**：互不干扰；记忆引擎的 schema 由它自己管。
- **备选**：共库。
- **备注**：若以后要共库，需确认 `AndroidMemoryDao` 能否共享 handle（开放项）。

## D11 — 上下文组装：直接用记忆引擎的 `buildContext`

- **决定**：`ContextManager.buildContext` 直接调 `MemoryEngine.buildContext`。
- **理由**：引擎已算 token 预算、FTS、60% 压缩、去重，不重造。
- **备选**：自己拼。
- **为什么不选**：重复且容易和引擎的去重/水位线打架。

## D12 — 模型网关：provider 差异全在适配器

- **决定**：`ModelProvider` 接口；代理、鉴权、工具调用格式、流式分片都在实现里。
- **理由**：Operit2 二十多个 provider 都是这么做的；核心只认 `ModelStreamEvent`。
- **provider 名单**：**直接照搬 Operit2 的 19 个 provider**（见 `11-providers.md`）。

## D13 — 照搬 Operit2 的 provider（清单 + 工厂模式）

- **决定**：provider 清单、工厂模式、共享基础设施文件全部照 Operit2。
- **许可证**：Operit2 是 AGPL-3.0。**只搬清单/接口形状/工厂思路，代码不整段抄**。
- **第一批**：OpenAIProvider / ClaudeProvider / GeminiProvider / OpenAIResponsesProvider 四个（见 11-providers.md）。

## D14 — Kotlin 版本：选当前生态好用的稳定组合

- **决定**：不钉 1.9.22；按"GitHub CI 能构建"选一个让主流库能用的稳定版本（候选 Kotlin 2.0+）。
- **待查**：具体版本（Kotlin/AGP/Gradle/KSP 对齐）在 `12-versions.md` 里给出。
- **理由**：钉 1.9.22 会让官方 MCP sdk、koog、Room 2.7+、workflow-kotlin 都用不了。

## D15 — 适配器唤醒：QQ 官方机器人优先

- **决定**：第一版外部适配器对接 **QQ 官方机器人**。
- **方式**：适配器收到消息 → 调 `ExternalAdapter` 接口 → 唤醒 run。
- **备选**：NTQQ / OneBot 11。
- **先做**：QQ 官方机器人。

## D19 — 子代理：第一版就做，模型自开、后台跑、不挡对话

- **决定**：`SubagentManager` + `subagent.spawn` 工具。子代理用**派生 `SessionKey`**（`chatId#subagent/<handle>`）跑，不抢父会话的 `Mutex`；`spawn` 立刻返回 `Running(handle)`；跑完结果回父会话（父忙进 `SessionQueue`）。**第一版只允许 1 层**，并发上限 3，`maxTurns` 8。
- **理由**：用户明确要求"有任务就让模型自己去开子代理去跑，不影响对话"。不占用父会话的锁是"不影响对话"的必要条件；模型自开靠内置工具。
- **备选**：第一版不做（旧方案）；或用 workflow 编排 (不做)。
- **代价**：多了并发协程 + 派生 session 的隔离规则；工具清单继承父的过滤结果，不额外给权。
- **不做**：team / workflow 这类多 agent 编排；允许子代理再开子代理（第一版 `maxDepth=1`）。

## D20 — 插件市场目录放 GitHub 仓库；签名未定

- **决定**：`index.json` 放 GitHub 仓库，客户端按 raw 地址拉；zip 可放同仓库 release 资产或 `${index.url}` 指向别处。
- **理由**：用户选了 GitHub 建库；无需自建域名/对象存储。
- **签名**：**未定**——用户不知道要不要做。第一版只有 sha256 完整性（防损坏，不防恶意作者），文档如实标注，不假装有签名。
- **以后**：要签就"发布者私钥签 index/zip + 客户端内置公钥验"。

## D18 — 管线与兜底：照 DSH 补齐，不引入其插件框架

- **决定**：新增 `SystemPromptBuilder`（6 段 PromptSection + 排序 + `{{var}}` 插值）、`TokenMeter`、`ToolResultPruner` + `SpillStore`、`ApprovalResult` 六态（失败即拒）、附件先落盘、`SessionQueue` FIFO、即时纠正、`ToolSpec` 三个新字段。详见 `16-pipelines.md`。
- **理由**：这 7 项是 harness 自身该管的管线，不补就会在真跑时暴露（空响应卡死、截断丢内容、审批超时被当同意、多消息把会话塞爆）。DSH 的子系统文档已把这些边界写清，照形状抄设计不抄实现。
- **备选**：只做 64k 截断 + MemoryEngine 的 60% 压缩。
- **为什么不选**：只靠截断和引擎内部估算，harness 侧看不到用量，也接不住"截了还想读"和"压缩后不重建"。
- **不做**：DSH 的 Cordis 插件框架、token 计费、goal 跨轮目标、schedule 定时（`16.10` 已列）。

## D17 — 插件生态：第一版轻量市场（静态 index + zip），不走 npm

- **决定**：市场目录是一个静态 `index.json`（精确版本 + sha256），插件包是 zip（`plugin.json` + 可选 config/README）。安装=下载→校验→解到 `plugins/<id>/`→查编译注册表→用户启用。更新保留配置；卸载可选保留配置；本地 zip 首次需信任；内置插件不可覆盖。
- **理由**：第一版插件是描述符（D7），没有可执行代码要下，不需要 npm 镜像、依赖树、生命周期脚本。这些等 05 的 B 方案（脚本引擎）再做。
- **参考**：LuckyLilliaBot 的 `market`（GPL-2.0，只借鉴做法）。它用 npm 包 + 多镜像 + GitHub Release 回退 + 依赖树；我们没有包可下，所以收窄成静态目录。
- **以后**：有了脚本引擎再加 npm 镜像 / 依赖树 / 完整性校验（详见 `14-plugin-ecosystem.md` 后半）。

## D16 — 存储分库（默认）

- **决定**：`harness.db`（任务状态）与 `memengine.db`（记忆引擎）**分库**。
- **理由**：记忆引擎的 schema 它自己管；分库互不干扰，出问题好查。
- **备注**：若以后要共库，需确认 `AndroidMemoryDao` 能否共享 handle（开放项）。
