# 调研来源与许可证

## 直接依赖（要用的）

| 项目 | URL | 许可证 | 用途 |
|---|---|---|---|
| BotForge Memory Engine | github.com/a2006-dev/BotForge-MemoryEngine | 作者自有（仓库未见 LICENSE，用户确认自有） | 记忆引擎（唯一既有组件） |

## 参考 / 借鉴（不搬代码）

| 项目 | URL | 许可证 | 说明 |
|---|---|---|---|
| Operit | github.com/AAswordman/Operit | LGPL-3.0 | Android Kotlin Agent；工具权限、MCP、插件（ToolPkg）、流式 |
| Operit2 | github.com/AAswordman/Operit2 | AGPL-3.0 | Rust 第二代；结构化 tool call、ToolAccessSpec、provider 清单 |
| LuckyLilliaBot | github.com/LuckyLilliaDev/LuckyLilliaBot | GPL-2.0 | 插件模型（服务注入、指令权限、配置表单、中间件） |
| RikkaHub | rikkahub/rikkahub | AGPL-3.0 | Android Kotlin Agent；SSE、前台服务、Room |
| Aether | aether-aiagent/aether | MIT | Agent loop / RunManager / CheckpointStore / StreamRetrier |
| LibreChat-Mobile | garfiec/Librechat-Mobile | Apache-2.0 | KMP Kotlin SSE 客户端 |
| OpenAI Agents SDK | openai/openai-agents-python | MIT | loop / NextStep / RunState / retry 默认值 |
| DeepSeek Harness (DSH) | deepseek-ai/deepseek-harness | MIT | 子系统设计参考：system-prompt、token-meter、compaction、approval、subagent、attachment（只借鉴形状，不引 Cordis 框架） |
| LangGraph | langchain-ai/langgraph | MIT | StateGraph / checkpoint / interrupt |
| Semantic Kernel | microsoft/semantic-kernel | MIT | auto-invoke loop 上限、最后一次不带工具 |
| AutoGen | microsoft/autogen | MIT（代码）；CC-BY-4.0（文档） | AssistantAgent、handoff、save_state |
| koog | JetBrains/koog | Apache-2.0 | checkpoint/resume 参考（需 Kotlin 2.3+） |
| workflow-kotlin | square/workflow-kotlin | Apache-2.0 | 模式参考 |
| pf4j | pf4j/pf4j | Apache-2.0 | JVM 插件描述符参考 |
| modelcontextprotocol/kotlin-sdk | modelcontextprotocol/kotlin-sdk | Apache-2.0 | MCP 客户端（版本不兼容，见 D6） |

## 调研结论摘要

- **Operit v1**：`EnhancedAIService.kt` 递归循环 + XML 工具标记；权限 ALLOW/ASK/FORBID + 60s overlay；插件 `.toolpkg` ZIP + JS（QuickJS）；MCP `kotlin-sdk-client` + StreamableHTTP/SSE。
- **Operit2**：`EnhancedAIService.rs`；结构化 `MessagePart(ToolCall/ToolResult)`；`ToolAccessSpec(effect, boundary)` 预声明；`AiPermissionMode`；插件 V8；provider 20+。
- **Android 生态四个项目**共同形态：agent loop = app-scoped 单例的 `Flow<AgentEvent>`；前台服务 `dataSync` + `WAKE_LOCK`（非 WorkManager）；每步写 Room；审批状态序列化进消息。
- **框架**：OpenAI Agents SDK `while True` + `max_turns` + sealed `NextStep`；LangGraph Pregel `tick()` + checkpoint；Semantic Kernel auto-invoke 上限后最后不带工具；Temporal 事件溯源仅灵感。

## 已排除 / 未验证

- **Kelivo**：Dart/Flutter，不是 Kotlin。
- **LibreChat 服务端**：TypeScript。
- 无原生 Kotlin "Chatbox"。
- Ktor Maven 精确版本未验证（Central 403），3.6.2 是 RikkaHub 的 pin。
- 未 build/run 上述任何项目（仅静态读源码）。
