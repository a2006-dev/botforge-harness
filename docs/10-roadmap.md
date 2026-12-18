# 10 — 最小实现路线图

> 先能跑起来一条链路，再补其余。

## 阶段 0：骨架（可编译、空跑）

- Gradle 多模块搭好（见 02）。
- `:harness-core` 定义全部接口与数据模型（03 的签名）。
- 一个 `FakeModelProvider` 返回固定文本。
- 一个内置 `echo` 工具。
- JVM 单测：`AgentRuntime.run` 用 Fake provider 走完一轮。

**验收**：`gradle :harness-core:test` 通过；一次 run 能产出一条 `MessageProduced`。

## 阶段 1：真实模型 + 流式

- `harness-model` 实现 `ModelGateway` + 一个真实 provider（OpenAI 兼容，SSE）。
- 流式 `ModelStreamEvent` → `AgentEvent.ModelDelta`。
- 重试（0.25s→2s，最多 2 次，仅 IOException/5xx）、首字节超时。
- **验收**：接真模型，流式输出跑通。

## 阶段 2：工具 + 权限

- `ToolRegistry` + `ToolExecutor`（内置：读文件、写文件、访问 HTTP 这类）。
- `PolicyEngine`（指令级权限，09）。
- 工具调用闭环：模型 → 工具 → 结果回填 → 再调模型。
- 取消（协程 Job）、工具超时（withTimeout）。
- **验收**：模型能调一个工具，拿结果继续对话。

## 阶段 2.5：管线与兜底（16-pipelines）

- `SystemPromptBuilder`（6 段：identity/session/tools/rules/skills/extra）取代裸 `systemPrompt`（16.1）。
- `TokenMeter`：usage 锚点 + chars/4 估算（16.2）。
- 工具结果：超 64k 落盘给路径（spill）；预算紧张时 head/tail 剪枝（16.3）。
- `ApprovalResult` 六态 + 失败即拒 + 按会话 `ApprovalPolicy`（16.4）。
- 附件：先落盘，消息里只带 id（16.5）。
- `SessionQueue`：同会话 FIFO 排队（16.6）。
- 即时纠正：空响应/纯思考/非法参数/重复调用，各最多 2 次（16.7）。
- `ToolSpec` 加 `outputSchema` / `concurrencySafe` / `timeoutMs`（16.8）。
- **验收**：`SystemPromptBuilder.build` 产出带 6 段的提示词；一条超 64k 的工具结果能看到 spill 路径；重复调同一工具第二次被拦。

## 阶段 3：记忆接入

- `harness-memory-engine` 引入 `memory-core` + `memory-storage-android`（`harness-memory` 只保留 `MemoryAdapter` 契约与 `MemoryEngineAdapter`）。
- 实现 `ModelInvoker`（用便宜模型）。
- `MemoryAdapter` 包装 `MemoryEngine`。
- `ContextManager` 调 `buildContext` 作为模型输入。
- **验收**：跨多轮对话，`buildContext` 能带上先前内容；超过 60% 时 `compactionTriggered=true`。

## 阶段 3.5：权限档位（普通 → Shizuku → Root）

- `PrivilegeTier` + `ShellExecutor` 抽象 + `ShellExecutorFactory`（13-privilege-tiers.md）。
- `AppShellExecutor`（NORMAL）先做；`ShizukuShellExecutor` 后做；`RootShellExecutor` 最后。
- `ToolSpec.tier` 声明；按设备可用档过滤暴露给模型的工具。
- strict：不满足就失败并说明原因，不降级。
- **验收**：没 Shizuku 时 SHIZUKU 档工具不出现；装了就出现。

## 阶段 4：持久化与恢复

- `harness-android`：`SQLiteOpenHelper` 写 `runs` 表。
- `Scheduler.recover()`：启动时找未完成任务续跑。
- 前台服务（`dataSync` 类型）兜住 run。
- **验收**：杀掉进程再开，未完成任务能续。

## 阶段 5：插件 + 热插拔

- `PluginManager`：扫 `plugins/` 目录、读 `plugin.json`、注册 tools/skills。
- 启停/重载。
- 插件上下文 `PluginContext`（注册工具、事件、服务）。
- **验收**：启停一个插件，其工具立即出现在/消失于 `ToolRegistry`。

## 阶段 5.5：插件市场（轻量版）

- `index.json` 远程目录 + zip 下载 + sha256 校验（14-plugin-ecosystem.md）。
- 安装 / 更新（保留配置）/ 卸载（可选保留配置）/ 本地 zip + 首次信任。
- 内置插件（含 market 自身）不可覆盖。
- **验收**：从 `index.json` 装一个描述符插件，启用后其工具出现在 `ToolRegistry`。
- **不做**：npm 镜像、依赖树、签名——等脚本引擎（05 的 B 方案）。

## 阶段 6：MCP + Skills

- 自写 Streamable-HTTP JSON-RPC 客户端。
- `McpManager` 连接外部工具服务器，包装成工具注册。
- `SkillRegistry` 按 triggers 注入。
- **验收**：连一个真实 MCP server，能列工具、调工具。

## 阶段 7：外部适配器

- `ExternalAdapter` 接口 + 一个示例适配器（QQ 或假实现）。
- 入站消息 → Harness；Harness 输出 → 适配器发回。
- `UserIdentity` 透传（含 roles）。
- **验收**：一个假聊天平台能把消息送进 Harness 收到回复。

## 阶段 7.5：子代理（15-subagents）

- `SubagentManager`：`spawn` / `list` / `cancel` / `observe`（15-subagents.md）。
- 派生 `SessionKey`（`chatId#subagent/<handle>`），**不抢父会话的 Mutex** → 不挡对话。
- 模型通过内置工具 `subagent.spawn` 自己开；`subagent.list` / `subagent.cancel` 配套。
- 结果回父会话（`delivery=parent`）：父忙 → 进 `SessionQueue`；父空闲 → 起一次"回报"小 run。
- 容量：并发 3、`maxTurns` 8、第一版**只允许 1 层**（子代理不能再开子代理）。
- 工具清单继承父的过滤结果（身份 + 档位），不额外给权。
- **验收**：模型调 `subagent.spawn` 后立刻回话、对话继续；子代理跑完在群里发一条结果；第 4 个并发被拒。

## 明确不做（至少第一版）

- 多 agent 编排（team / workflow 这类）——**但子代理做**（15-subagents.md）。
- 工作流引擎。
- 脚本沙箱 / 独立进程插件。
- DI 框架。
- EventBus / RxJava。
- OAuth MCP。
- Room。

## 每阶段的验证方式

- 优先用项目已有测试（如果没有就写最小的针对性检查）。
- 不搭完整测试套件，不追求穷尽边界。
- 每阶段一个明确可观察的行为断言。

## 依赖版本

- 选定版本见 `12-versions.md`（Kotlin 2.5.0 / AGP 9.5.0 / Gradle 9.6.0 / JDK 17），不再"待定"。
- KSP、OkHttp、kotlinx.serialization、kotlinx.coroutines 按 Kotlin 2.5.0 对齐。
