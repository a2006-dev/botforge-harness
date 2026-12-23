# BotForge Harness

Android 原生 Kotlin Agent Harness。

## 模块

| 模块 | 职责 |
|---|---|
| `app` | Android 应用入口与 Compose UI |
| `harness-core` | 核心契约与数据模型 |
| `harness-runtime` | Agent 运行时间、工具调用、审批 |
| `harness-model` | 模型提供方适配 |
| `harness-tools` | 内置工具集 |
| `harness-adapters` | 平台适配层（含 QQ 官方机器人） |
| `harness-memory` / `harness-memory-engine` | 记忆引擎桥接 |
| `memory-core` / `memory-storage-android` | 记忆引擎与 Android 存储 |
| `harness-android` | Android 平台能力（Shizuku 等） |
| `harness-plugins` / `harness-mcp` / `harness-skills` | 插件、MCP、Skills |

## 构建与发布

每次推送到 `main` 由 GitHub Actions 完成构建、lint 与测试，并自动发布带 APK 的 pre-release。

## 文档

工程文档位于 `docs/`，索引见 `docs/README.md`。

