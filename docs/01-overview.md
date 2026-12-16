# 01 — 系统定位与范围

## 它是什么

一个跑在 Android 设备上的 **Agent Harness**：给定一条用户消息，它驱动模型走完"想 → 调工具 → 看结果 → 再想"的循环，直到任务完成、被取消、或需要用户确认。

Harness 不负责聊天传输、不负责 UI、不负责平台协议。

## 边界

**在范围内**

- Agent 执行循环（多轮模型调用 + 工具调用）
- 模型网关（多提供方、流式、适配器隔离 provider 差异）
- 工具注册与执行
- 插件管理（描述符注册 + 热插拔，见 05-plugins.md）
- MCP 工具接入
- Skills 系统
- 会话管理与会话隔离
- 上下文组装（Memory Engine 适配）
- 权限（指令级）与身份
- 事件总线 / hooks
- 任务调度、持久化、进程死亡恢复
- 对外部适配器的 API

**不在范围内**

- QQ / Telegram / 任何平台协议（属于外部适配器）
- 聊天 UI
- 记忆引擎内部实现（外部依赖，只调它的公开 API）
- 多机/分布式调度

## 外部适配器

平台适配器（如 QQ）是**独立模块**，通过 `ExternalAdapter` 接口把消息送进 Harness，并接收 Harness 产生的回复与事件。

Harness 不知道"QQ"这个东西存在。它看到的是：

- `SessionKey(platform, botAccountId, chatType, chatId)`
- 一条 `InboundMessage(text, senderIdentity, messageId, ...)`
- 一个可选的回复通道（由适配器提供）

身份（是不是管理员、是不是主人）由适配器在入站消息中提供，Harness 不猜。

## 一次典型执行（白话）

1. 适配器把"群里 @机器人 说画个 SVG 图"作为 `InboundMessage` 交给 Harness。
2. Harness 用 `SessionKey` 找到会话，调 Memory Engine 组装上下文。
3. 调模型网关，流式读取模型输出。
4. 模型返回工具调用 → 过权限检查 → 执行 → 结果回传给模型 → 再调模型。
5. 直到模型不再调工具。输出经适配器发回群里。
6. 全程任一步都可取消/超时/失败；状态已持久化，进程被杀可恢复。

## 明确不做的事（避免过度设计）

- 不做逐动作的权限表（详见 09-security.md）。
- 不做脚本沙箱 / 独立进程插件（第一版；热插拔用"目录扫描 + 注册"实现，见 05-plugins.md）。
- 不做 workflow 引擎 / Temporal 式 durable execution。
- 不做多 agent 编排——**但子代理做**（模型自己开、后台跑、不挡对话，见 15-subagents.md）；team / workflow 这类不做。
- 不引入 DI 框架（手动构造注入）。
- 不引入 EventBus / RxJava（用 Kotlin Flow）。
