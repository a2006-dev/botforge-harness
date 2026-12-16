# 06 — MCP 集成与 Skills

## MCP 集成

### 为什么自己写

官方 `modelcontextprotocol/kotlin-sdk` 要求 Kotlin 2.4+ / Ktor 3.6 / coroutines 1.11，且 Android target 只在未合并 PR 中（minSdk 28）。即使用户放宽了 Kotlin 版本，Android target 和 minSdk 28 仍是障碍。

**结论**：自己写一个最小的 **Streamable-HTTP JSON-RPC 客户端**，复用已有的 OkHttp 栈。SSE 传输上游已弃用，不做。Android 上没有 stdio（无进程管道），远程 HTTP 是唯一现实传输。

### 协议最小步

```
POST <endpoint>   (JSON-RPC 2.0)
  1. initialize                     → 返回 serverInfo / capabilities
  2. notifications/initialized      → (通知)
  3. tools/list                     → 返回 tool 数组 (name, description, inputSchema)
  4. tools/call { name, arguments } → 返回 content 数组
```

所有方法都带 `Mcp-Session-Id` 头（若服务端发放）。

### 接口

```kotlin
interface McpManager {
    suspend fun connect(config: McpServerConfig): McpConnection
    suspend fun disconnect(serverId: String)
    fun connections(): List<McpConnection>
}

data class McpServerConfig(
    val id: String,
    val endpoint: String,       // https://...
    val bearerToken: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val toolsAllow: Set<String>? = null,
)

interface McpConnection {
    val id: String
    suspend fun listTools(): List<McpTool>
    suspend fun callTool(name: String, args: JsonObject): McpCallResult
    suspend fun close()
}

data class McpTool(val name: String, val description: String, val inputSchema: JsonObject)
data class McpCallResult(val content: String, val isError: Boolean)
```

### 接入 Harness

- 连接成功后，`listTools()` 得到的每个工具包装成 `ToolSpec + ToolExecutor`，注册到 `ToolRegistry`（名称带 `mcp.<server>.<tool>` 前缀）。
- 调用走 `McpConnection.callTool`。
- 权限照常过 `PolicyEngine`。
- 断连时从 `ToolRegistry` 反注册。

### 超时与错误

- 连接 15s / 调用 60s。
- 调用失败返回 `ToolResult.Failure`，不终止 run。
- 重连：同一 server 复用连接，失败后可重试一次。

### 不做

- 不做 OAuth 动态客户端注册。
- 不做 sampling / roots / resources 等高级能力。
- 不做 stdio 传输。

---

## Skills 系统

### 是什么

Skill = 一套"做某类事的套路"，可被加载进上下文或作为工具。它比工具轻——通常是**一段说明/步骤**（prompt 片段），而非可执行代码。

### 形态

```kotlin
data class Skill(
    val id: String,
    val name: String,
    val description: String,
    val prompt: String,             // 注入上下文的内容
    val triggers: Set<String> = emptySet(),   // 关键词触发（可选）
)

interface SkillRegistry {
    fun register(skill: Skill)
    fun unregister(id: String)
    fun list(): List<Skill>
    fun match(text: String): List<Skill>      // 按 triggers 匹配
}
```

### 来源

- 内置（随 APK）。
- 插件注册（`PluginContext.registerSkill`）。
- 从目录加载（`skills/<id>/skill.md` + 元信息）。

### 何时注入

- 在 `ContextManager.buildContext` 时，按 `triggers` 匹配当前输入，把命中的 skill 的 `prompt` 拼进系统提示区（作为额外段落）。
- 也可开"全部加载"（skill 数量少时简单）。第一版：**按 triggers 匹配**，避免上下文膨胀。

### 不做

- 不做 skill 之间的依赖编排。
- 不做 skill 版本管理。
