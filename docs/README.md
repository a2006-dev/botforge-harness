# BotForge Harness — 工程文档

> Android 原生 Kotlin Agent Harness。从零设计，不继承旧 BotForge 应用架构。
> 唯一既有组件：BotForge Memory Engine（Kotlin/JVM，独立仓库，作者自有）。

## 文档索引

| 文档 | 内容 |
|---|---|
| [01-overview.md](01-overview.md) | 系统定位、范围、不做什么 |
| [02-architecture.md](02-architecture.md) | 组件划分、依赖方向、Kotlin 模块结构 |
| [03-contracts.md](03-contracts.md) | 核心接口与数据模型（Kotlin 签名） |
| [04-execution.md](04-execution.md) | Agent 执行时序、工具调用、取消/超时/重试 |
| [05-plugins.md](05-plugins.md) | 插件模型、热插拔方案、生命周期 |
| [06-mcp-skills.md](06-mcp-skills.md) | MCP 集成、Skills 系统 |
| [07-memory.md](07-memory.md) | Memory Engine 集成、上下文组装、60% 压缩流 |
| [08-persistence-recovery.md](08-persistence-recovery.md) | 任务状态持久化、进程死亡恢复 |
| [09-security.md](09-security.md) | 权限模型、指令级权限、身份来源 |
| [10-roadmap.md](10-roadmap.md) | 最小实现路线图、验证方式 |
| [11-providers.md](11-providers.md) | Provider 清单（照搬 Operit2）与工厂模式 |
| [12-versions.md](12-versions.md) | Kotlin/AGP/Gradle 版本组合 |
| [13-privilege-tiers.md](13-privilege-tiers.md) | 权限档位（普通 / Shizuku / Root） |
| [14-plugin-ecosystem.md](14-plugin-ecosystem.md) | 插件生态（市场、分发、安装） |
| [15-subagents.md](15-subagents.md) | 子代理（模型自开、后台跑、不挡对话） |
| [16-pipelines.md](16-pipelines.md) | 管线与兜底：系统提示词组装、token 计量、剪枝/spill、审批词汇、附件、排队、即时纠正 |
| [17-blueprint-audit.md](17-blueprint-audit.md) | Blueprint 对照审计：记忆引擎不变量与 Harness 加固现状、缺失项失败测试草案 |
| [18-ui-rebuild-task-plan.md](18-ui-rebuild-task-plan.md) | UI 重建任务书：根因诊断 + Phase 0–6 实施计划 |
| [19-memory-engine-reconciliation.md](19-memory-engine-reconciliation.md) | standalone `BotForge-MemoryEngine` 与仓内 vendored 副本的版本分歧及归档决定 |
| [decisions.md](decisions.md) | 关键决策与备选方案（含取舍理由） |
| [research-refs.md](research-refs.md) | 调研来源、许可证、可复用 vs 仅借鉴 |

## 技术基线

- Kotlin：**不钉 1.9.22**（用户确认：只要 GitHub CI 能构建即可）。选定 **2.5.0**（详见 `12-versions.md`）。
- AGP 8.1.4 起，按所选 Kotlin 版本对齐。选定 **9.5.0** + Gradle **9.6.0** + JDK 17。
- JVM Target 17。
- minSdk 26。
- 纯 Android 原生，无 Rust、无 Flutter、无分布式服务。
- 存储：SQLite（`SQLiteOpenHelper`），与 Memory Engine 一致，不引入 Room。
- 网络：OkHttp + SSE。
- 模型提供方：参考 Operit2 的 provider 清单与适配器做法。

## 状态

- 阶段：**实现中**（多模块 Android 原生 Kotlin 工程，CI 构建 + 自动发布 APK）。
- 本文档中的接口签名为设计契约，实现已随 `botforge-harness` 各模块落地并持续演进。
