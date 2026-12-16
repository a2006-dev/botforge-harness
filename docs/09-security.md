# 09 — 权限模型

## 结论先说

**不做逐动作的权限表；不做"权限引擎"的复杂系统。** 做**指令级权限**，参考 LuckyLilliaBot：
- 每个"功能/工具"声明"谁能用"：`OWNER` / `ADMIN` / `EVERYONE`。
- 身份从**平台事件**里读，不猜。
- 主人列表**配置**出来。

## 三个层级

### 1. 身份（来源）

`UserIdentity` 由适配器在 `InboundMessage` 里提供：

```kotlin
data class UserIdentity(
    val userId: String,
    val displayName: String?,
    val roles: Set<PlatformRole>,   // 平台给的群角色
    val isOwner: Boolean,            // 由 owner 配置判定
)
```

- **`PlatformRole`** 来自平台（QQ 群成员角色：群主/管理员/成员），适配器原样透传。
- **`isOwner`** 由 Harness 的 `ownerList` 配置判定（`platform:userId` 形式）。

### 2. 声明（谁能用）

每个 `ToolSpec` 带一个 `approval` 字段：

```kotlin
enum class ApprovalMode {
    INHERIT,      // 用默认（= ADMIN）
    EVERYONE,     // 任何人
    ADMIN,        // 群主/管理员/主人
    OWNER,        // 仅主人
}
```

默认 = `ADMIN`：普通人不能指挥机器人做管理动作。

### 3. 判定（`PolicyEngine`）

```kotlin
interface PolicyEngine {
    suspend fun check(request: PolicyRequest): PolicyDecision
}
```

规则（**就这几条**）：

```
if tool.approval == EVERYONE  → Allow
if caller.isOwner             → Allow
if tool.approval == OWNER     → Deny
if tool.approval == ADMIN     → caller.roles contains OWNER or ADMIN ? Allow : Deny
```

只有 `Ask` 作为一种可选项存在（给用户"这个操作要不要问一下"留口子），但不是必须。

### 管理动作怎么归类

- **轻**（禁言、撤回）：`ADMIN`
- **重**（踢人、设管理员）：`ADMIN`（管理员也行；`OWNER` 只在你想收紧时）
- **普通群员**：`Deny`（他们不是 ADMIN/OWNER）
- **主人**：永远 `Allow`

## 与 LuckyLilliaBot 的对应

| LuckyLilliaBot | 本 Harness |
|---|---|
| `ctx.command` 的 `authority: everyone/admin/owner` | `ToolSpec.approval` 的 `EVERYONE/ADMIN/OWNER` |
| `owners: string[]` 配置 | `ownerList` 配置 |
| `event.member?.roles` 读群角色 | `UserIdentity.roles`（适配器透传） |
| 用户可在 UI 覆盖单条指令权限 | 第一版可省（以后加） |
| 无权限回"你没有权限使用这个指令。" | `PolicyDecision.Deny` → 模型看到"无权" |

## 身份为什么由适配器给

- 平台才知道"谁是管理员"——这是硬事实，不是模型猜。
- Harness 不做网络请求去验证身份；只信适配器给的。
- 适配器本身属于"外部"，是受信组件。

## 审批（可选）

若某个工具想"问用户"，`PolicyEngine` 可返回 `Ask`，走 `ApprovalService`：
- 发一条消息到会话（群里就一句话）。
- 等用户回"可以/不行"。
- 60s 超时 → 视为拒绝。
- **群聊里适合用文字问，不弹安卓窗口**（弹窗在群里没意义）。
- 结果词汇见 `03-contracts.md` 的六态；**失败即拒**（`Denied`/`Timeout`/`Cancelled`/`Unavailable` 一律 `ToolResult.Denied`），按会话 `ApprovalPolicy`（`ASK`/`NEVER`），详见 16-pipelines.md 16.4。

## 不做

- 不做"逐动作表"（管理动作是平台管的）。
- 不做"模型判断权限"（模型判断是软的，挡不住）。
- 不做 OAuth / 细粒度资源级权限。
- 不做多租户角色系统。

## 与「权限档位」的关系（正交，见 13-privilege-tiers.md）

两个维度各管各的，**两个都要过**：

| 维度 | 回答 | 判定 |
|---|---|---|
| 指令级权限（本文） | **谁**能指挥机器人做这事 | OWNER / ADMIN / EVERYONE |
| 权限档位（13） | 这事需要**设备什么能力** | NORMAL / SHIZUKU / ROOT |

执行顺序：`PolicyEngine.check`（身份）→ 档位检查（设备能力）→ 执行。
档位不满足就返回失败原因，**不偷偷降级**（Operit strict 模式）。

## 安全边界（诚实说明）

- 插件**无沙箱**，和 LuckyLilliaBot 一样跑在进程内。
- 唯一的硬边界是 Android 的应用沙箱和系统权限。
- 上面这套权限解决的是"**谁能指挥机器人调某个功能**"，不是"**某个功能能做什么**"——后者由工具实现和平台兜底。
