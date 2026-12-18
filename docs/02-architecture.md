# 02 — 架构与模块结构

## 组件划分

```
                    ┌─────────────────────────────────────────┐
   External Adapter │            Harness Core                 │
   (QQ/Telegram/UI) │                                         │
        │           │  SessionManager   EventBus/Hooks        │
        │           │  ContextManager   PolicyEngine          │
        ▼           │  MemoryAdapter    TaskStore             │
   ExternalAdapter ─┤  ToolRegistry     Scheduler             │
        ▲           │  PluginManager    SkillRegistry         │
        │           │  McpManager                             │
        │           └───────────┬─────────────────────────────┘
        │                       │
        │              ┌────────▼────────┐
        │              │  AgentRuntime   │   ← 执行循环
        │              └────────┬────────┘
        │                       │
        │         ┌─────────────┼─────────────┐
        │         ▼             ▼             ▼
        │   ModelGateway   ToolExecutor   MemoryEngine
        │   (providers)   (tools/plugins) (外部库)
        │
        └────────── 回复/事件 经 ExternalAdapter 回到平台
```

## 依赖方向（严格）

```
app (Android 入口)
  └── harness-runtime       依赖: core, model, tools, memory, plugins, mcp, skills
        ├── harness-core     无 Android 依赖，纯 Kotlin
        ├── harness-model    ModelGateway + providers
        ├── harness-tools    ToolRegistry + ToolExecutor
        ├── harness-memory   MemoryAdapter（MemoryAdapter 契约 + 端口）
        ├── harness-plugins  PluginManager
        ├── harness-mcp      McpManager
        └── harness-skills   SkillRegistry
```

规则：
- `harness-core` 不依赖 Android；可在 JVM 单测。
- 各能力实现依赖 `harness-core` 的接口，不反向。
- `harness-runtime` 是唯一把它们接起来的地方（手动注入）。
- Memory Engine 的 `memory-core` / `memory-storage-android` 只被 `harness-memory-engine` 引用。

## Kotlin 模块结构（Gradle）

```
:app                  Android 应用（前台服务、通知、入口）
:harness-runtime      组装根，依赖下面全部
:harness-core         接口、数据模型、事件、策略引擎、会话、任务存储
:harness-model        ModelGateway、各 provider 适配器
:harness-tools        ToolRegistry、ToolExecutor、内置工具
:harness-memory       MemoryAdapter、MemoryEnginePort 契约
:harness-memory-engine MemoryEngine 桥接（MemoryEnginePortBridge、GatewayModelInvoker）
:memory-core          BotForge-MemoryEngine 核心（来自 BotForge-MemoryEngine v0.2.4）
:memory-storage-android BotForge-MemoryEngine Android SQLite 存储（AndroidMemoryDao）
:harness-plugins      PluginManager、目录扫描、描述符解析
:harness-mcp          McpManager（自写 HTTP JSON-RPC 客户端）
:harness-skills       SkillRegistry
:harness-android      Android 适配（SQLiteOpenHelper、前台服务、WorkManager 恢复）
```

## 生命周期

- **App 启动**：`HarnessRuntime` 构造 → 加载插件目录 → 恢复未完成任务 → 启动前台服务。
- **一次 run**：由 `AgentRuntime.run(session, input)` 启动一个协程，任务状态写入 TaskStore。
- **App 被杀**：前台服务重新拉起；`Scheduler` 扫描 `RUNNING` 状态的任务并恢复（见 08）。
- **结束时**：写入最终状态，释放会话锁，发事件。

## 并发模型

- 每会话同一时刻只允许一个 run（`SessionManager` 持 per-session `Mutex`）。
- 同会话新消息进 `SessionQueue` 排队（FIFO，深度上限 4），不打断当前 run（16-pipelines.md 16.6）。
- 不同会话可并行。
- 工具调用：只读工具可并行，写工具串行（见 04-execution.md）；是否可并行以 `ToolSpec.concurrencySafe` 为准。
- 全局：`SupervisorJob` 作为父作用域；取消 run 只取消它自己的 Job。
