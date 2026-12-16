# 05 — 插件模型与热插拔

## 先回答"热插拔怎么搞"

LuckyLilliaBot 能做到"点一下装个插件、卸了马上生效"，是因为它是 Node——代码解释执行，装进去就能跑。

Android 原生 Kotlin 的代码是**编译进 APK** 的，用户不能中途塞进新代码。所以"热插拔"在原生里只有三种实现路径：

| 方案 | 能不能"装新代码" | 复杂度 | 一句话 |
|---|---|---|---|
| A. 预编译描述符注册 | 否（能力已编进 APK） | 低 | 插件=清单文件，声明启用哪些已编译的能力 |
| B. 脚本引擎 | 能（装的是脚本） | 中 | 用 JS/WASM 引擎跑插件脚本 |
| C. 独立进程/动态加载 | 能（装的是 APK 模块） | 高 | Android 上很不干净 |

**第一版选 A**：热插拔指的是"**启停/重载/配置变更的插拔**"，不是"装新代码的插拔"。这和 LuckyLilliaBot 的插件**生命周期**（apply、自动撤销、热重载）是一样的效果，只是"内容"来自已编译的注册表，而非运行时加载的新文件。

如果以后确实要"用户装新插件"，再加 B（脚本引擎）。C 不做。

---

## A 方案的具体做法：目录扫描 + 清单

### 目录

```
<app files>/plugins/
  ├── mathematica/
  │   └── plugin.json
  ├── weather/
  │   └── plugin.json
  └── ...
```

每个插件一个目录，目录里的 `plugin.json` 是**描述符**：

```json
{
  "id": "weather",
  "name": "天气",
  "version": "1.0.0",
  "apiVersion": 1,
  "requires": ["http"],
  "tools": ["weather.lookup"],
  "skills": ["weather-brief"],
  "enabled": true
}
```

### 扫描

- 启动时（和用户手动触发时）扫 `plugins/` 目录。
- 每个 `plugin.json` 解析后，查 `tools` / `skills` 是否在**已编译注册表**里（`toolCatalog`）。
- 对得上的，注册到 `PluginManager`；对不上的，标记"不可用（缺编译能力）"。
- 用户可在设置里对每个插件 **启用/停用**，改 `enabled`。

### 热插拔能做到什么

- **启用/停用**：立即生效；停用时卸载它注册的 tools/skills（自动撤销）。
- **重载**：重读 `plugin.json`，重新注册。
- **改配置**：插件的 `config` 变更生效（重启该插件的注册）。
- **新增文件夹**：用户新建一个 `plugin.json`，如果引用的 tool 已编译在 APK 里，就能"启用它"——这就是"装了新插件"在原生里能做到的最接近形态。

---

## 插件生命周期（与 LuckyLilliaBot 一致）

1. **发现**：扫目录，解析 `plugin.json`。
2. **解析依赖**：`requires` 的服务是否就绪；不满足则"待定"，不启动。
3. **加载**：调用该插件的 `Plugin.onEnable(ctx)`（已编译实现）。
4. **注册**：通过 `ctx` 注册 tools / skills / hooks。
5. **运行**：监听事件、被调用。
6. **卸载**：`Plugin.onDisable(ctx)`；**通过 ctx 注册的一切自动撤销**。
7. **出错**：插件抛错记录并隔离，不中断整个 harness。

```kotlin
interface Plugin {
    val id: String
    val manifest: PluginManifest
    fun onEnable(ctx: PluginContext)
    fun onDisable(ctx: PluginContext)
}

interface PluginContext {
    val pluginId: String
    fun registerTool(spec: ToolSpec, executor: ToolExecutor)
    fun registerSkill(skill: Skill)
    fun onEvent(handler: (HarnessEvent) -> Unit): Subscription
    fun <T : Any> service(type: Class<T>): T?     // 取已注册服务
    val config: JsonObject
}

fun interface Subscription { fun cancel() }
```

**注册即受管**：`PluginContext.registerTool` 记录"哪些工具是哪个插件注册的"；卸载时全部撤销。

---

## 服务注入（借鉴 LuckyLilliaBot）

插件声明需要什么服务（`requires`），`PluginManager` 等服务就绪才 `onEnable`；服务消失就 `onDisable`。

```kotlin
interface PluginManager {
    suspend fun loadAll()
    suspend fun enable(pluginId: String): Boolean
    suspend fun disable(pluginId: String)
    suspend fun reload(pluginId: String)
    fun list(): List<PluginInfo>
}
```

内置服务（`ctx.service(...)` 可取）：

- `ToolRegistry`
- `SkillRegistry`
- `EventBus`
- `ModelGateway`
- `ContextManager`
- `PolicyEngine`
- `Storage`（每插件独立数据目录）

---

## 配置

每个插件可有 `config.json`（或 `plugin.json` 里的 `config` 字段），带默认值。配置变化 → 触发重载该插件。

第一版不做自动生成配置表单（Kotlin 里没有 Zod 那种 Schema）；先 JSON 手工编辑，后续需要再加。

---

## 与 LuckyLilliaBot 的差异（诚实说明）

| 项 | LuckyLilliaBot | 本 Harness 第一版 |
|---|---|---|
| 插件形态 | npm 包，运行时装载 | 目录 + `plugin.json` 描述符 |
| 装新代码 | 能（JS） | 否（编译进 APK 的注册表） |
| 热重载 | 有 | 有（启停/重载） |
| 沙箱 | 无（进程内） | 无（进程内） |
| 首次信任 | 要用户确认 | 读 `plugin.json` 的 `enabled`，默认关 |
| 依赖清单 | `llbot.dependencies` | `requires` 服务名 |
| 配置表单 | Schema 自动生成 | 第一版手工 JSON |

以后要"用户真的装新插件"，就上 B 方案（脚本引擎）——这是唯一现实的原生路径。
