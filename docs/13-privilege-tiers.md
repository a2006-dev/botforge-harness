# 13 — 权限档位（普通 / Shizuku / Root）

> 参考：Operit `core/tools/system/AndroidPermissionLevel.kt`、`AndroidShellExecutor.kt`、`ShellExecutorFactory`、
> `RootAuthorizer.kt`、`ShizukuAuthorizer.kt`、`ShizukuInstaller.kt`、`ShellIdentity`。
> 许可证：Operit 是 LGPL-3.0 —— **只借结构，代码自己写**。

## 一、Operit 的做法（真实代码）

**权限层级枚举** `AndroidPermissionLevel`：

```kotlin
enum class AndroidPermissionLevel {
    STANDARD,       // 普通应用权限
    ACCESSIBILITY,  // 无障碍服务
    DEBUGGER,       // 调试
    ADMIN,          // 设备管理员
    ROOT            // Root
}
```

**执行器抽象** `ShellExecutor`（统一接口）：

```kotlin
interface ShellExecutor {
    suspend fun executeCommand(cmd: String, identity: ShellIdentity): ShellResult
    fun hasPermission(): PermissionStatus   // granted + reason
    fun isAvailable(): Boolean
    fun startProcess(cmd: String): ShellProcess
}
```

**工厂**：`ShellExecutorFactory.getExecutor(ctx, level)` → 按级别拿执行器。

**门面** `AndroidShellExecutor.executeShellCommand(cmd, identityOverride)`：
读用户配置的首选级别 → 拿对应执行器 → 检查 `isAvailable() && hasPermission().granted`
→ 满足则 `executeCommand`；不满足则**strict 返回失败原因**，不偷偷降级。

**`ShellIdentity`**：`DEFAULT / APP / ROOT / SHELL` —— 命令以什么身份跑。

**授权器**：`RootAuthorizer`、`ShizukuAuthorizer`、`ShizukuInstaller`（装 Shizuku）。

## 二、我们的规划：保留结构，收窄到三档

Operit 的模型是 **权限级别 × 执行器** 两维度。我们保留这个结构，但级别只留三档：

```kotlin
// harness-core
enum class PrivilegeTier { NORMAL, SHIZUKU, ROOT }

enum class ShellIdentity { DEFAULT, APP, ROOT, SHELL }
```

### ShellExecutor

```kotlin
interface ShellExecutor {
    val tier: PrivilegeTier
    suspend fun execute(cmd: String, identity: ShellIdentity = ShellIdentity.DEFAULT): ShellResult
    fun isAvailable(): Boolean
    fun hasPermission(): PermissionStatus
}

data class ShellResult(
    val success: Boolean,
    val stdout: String,
    val stderr: String = "",
    val exitCode: Int = -1,
)

data class PermissionStatus(val granted: Boolean, val reason: String)
```

### 执行器实现

| 级别 | 执行器 | 说明 |
|---|---|---|
| NORMAL | `AppShellExecutor` | 应用自己权限内；用 `ProcessBuilder` 跑应用沙箱命令（受限） |
| SHIZUKU | `ShizukuShellExecutor` | 走 Shizuku（`Shizuku.bindUserService` / `Shizuku.newProcess`） |
| ROOT | `RootShellExecutor` | 调 `su`（可自定义 su 路径，参考 Operit 的 RootAuthorizer） |

### 工厂

```kotlin
interface ShellExecutorFactory {
    fun executorFor(tier: PrivilegeTier): ShellExecutor
}
```

### 门面（strict，不降级）

```kotlin
class ShellGateway(
    private val factory: ShellExecutorFactory,
    private val preferredTier: () -> PrivilegeTier,
) {
    suspend fun run(cmd: String, identity: ShellIdentity = ShellIdentity.DEFAULT): ShellResult {
        val tier = preferredTier()
        val exec = factory.executorFor(tier)
        if (!exec.isAvailable()) return ShellResult.failed("${tier} 不可用")
        val p = exec.hasPermission()
        if (!p.granted) return ShellResult.failed(p.reason)
        return exec.execute(cmd, identity)
    }
}
```

**关键**：不满足就失败并说明原因，**不偷偷降级到低级执行**（照 Operit strict 模式）。

## 三、工具怎么声明档位

`ToolSpec` 加 `tier` 字段（见 03-contracts.md）：

```kotlin
data class ToolSpec(
    ...
    val tier: PrivilegeTier = PrivilegeTier.NORMAL,
)
```

**按设备能力过滤暴露**：

```
设备实际可用档 = 能到什么就用什么（ROOT ≥ SHIZUKU ≥ NORMAL）
暴露给模型的工具 = tier <= 设备可用档
```

- 没装 Shizuku → SHIZUKU 档工具不暴露（模型根本看不到）
- 没 root → ROOT 档工具不暴露

## 四、和「指令级权限」正交

| 维度 | 回答的问题 | 判定 |
|---|---|---|
| 指令级权限（09-security） | **谁**能指挥机器人做这事 | OWNER / ADMIN / EVERYONE |
| 权限档位（本文） | 这事**需要设备什么能力** | NORMAL / SHIZUKU / ROOT |

两个都要过：先 `PolicyEngine` 判身份，再判档位（设备能力）。

## 五、注意

- Shizuku 授权需要用户装 Shizuku 并授权；这属于**用户流程**，不是代码能绕过的。
- Root 档要设备已 root；`su` 路径可配置（Operit 的 RootAuthorizer 有 custom su）。
- ACCESSIBILITY / DEBUGGER / ADMIN 这三级**第一版不做**，留以后。
- 手机操控类工具（点屏、开 App、读通知）**不在本项目范围**——这是 QQ bot 场景，工具是查天气/画图/发消息/禁言踢人这类。

## 六、要写进哪些文档

- `03-contracts.md`：加 `PrivilegeTier`、`ShellExecutor`、`ShellIdentity`、`ShellResult`、`PermissionStatus`
- `09-security.md`：加"档位"维度与正交说明
- `10-roadmap.md`：加阶段（NORMAL 内置 → Shizuku → ROOT）
