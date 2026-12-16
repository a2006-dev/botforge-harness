# 14 — 插件生态（市场、分发、安装）

> 参考：LuckyLilliaBot 的 `src/plugin/internal/tool/market/` 与 `docs/publishing.md`（GPL-2.0，只借鉴做法，不搬代码）。
> 本篇只描述**设计**，不是实现。

## 先说清一个前提

第一版的插件是 **`plugin.json` 描述符**（见 `05-plugins.md`）：`id / name / version / apiVersion / requires / tools / skills / enabled`。
所以「市场」能分发的东西是：**描述符 + 配置 + 文档**，不是可执行代码（代码已经编译进 APK 的注册表）。

这决定了两件事：

1. **市场可以很小**：不需要包管理器、不需要依赖解析器、不需要下载引擎。
2. **「装新代码」要等脚本引擎（05 的 B 方案）**：那时才需要下面的全套分发机制（npm 包、镜像、依赖树、校验和）。

下面把两条路都写清楚，标明哪部分第一版做、哪部分以后做。

---

## 第一版做：轻量市场（描述符包）

### 包形态

一个插件包 = 一个目录（或一个 zip），内容：

```
weather/
  plugin.json        # 描述符（必填）
  config.json        # 默认配置（可选）
  README.md          # 说明（可选）
```

### 市场目录

一个远程 `index.json`（静态文件，**托管在 GitHub 仓库**——已定，见下）：

```json
{
  "apiVersion": 1,
  "plugins": [
    {
      "id": "weather",
      "name": "天气",
      "version": "1.0.0",
      "apiVersion": 1,
      "requires": ["http"],
      "tools": ["weather.lookup"],
      "skills": ["weather-brief"],
      "category": "tool",
      "description": "查询天气",
      "sha256": "<zip 的 sha256>",
      "url": "https://.../weather-1.0.0.zip"
    }
  ]
}
```

**托管决定**：`index.json` 放在 **GitHub 仓库**里，客户端按 raw 地址拉取（`https://raw.githubusercontent.com/<owner>/<repo>/<branch>/index.json`）。zip 可以放同一个仓库的 release 资产，或者直接 `${index.url}` 指到别处。

- 目录里**记精确版本**（同 LuckyLilliaBot 的 `plugins.json`），不写范围。
- 每条带 `sha256`；下载后校验，不匹配就中止。
- 分类沿用 LuckyLilliaBot 的 7 类：`protocol / adapter / chat / tool / service / theme / other`。

### 安装流程

1. 拉 `index.json` 缓存到本地。
2. 用户选一个 → 下载 zip → **校验 sha256** → 解到 `plugins/<id>/`。
3. 解析 `plugin.json`，查 `tools`/`skills` 是否在已编译注册表里（`toolCatalog`）。
   - 对得上 → 状态「可用」，`enabled` 默认 `false`，等用户开。
   - 对不上 → 状态「不可用（缺编译能力）」，保留文件但不注册。
4. 用户点启用 → `PluginManager.enable(id)`。

### 更新

- 比对 `index.json` 里的 `version` 与本地 `plugin.json` 的 `version`；不同就是有新版。
- 更新 = 覆盖 `plugin.json`，**保留 `config.json`**（用户配置不丢）。
- 更新失败（校验不过 / 解析失败）→ 回滚到旧目录，不删旧的。

### 卸载

- 删 `plugins/<id>/`；先 `disable` 再删（保证工具从 `ToolRegistry` 撤销）。
- 询问「是否保留配置」——保留则把 `config.json` 挪到 `plugins/.trash/<id>/`，重装时恢复。

### 本地安装（zip）

- 用户从文件管理器选 zip → **首次必须勾「我信任这个来源」** → 解到 `plugins/<id>/`。
- 只接受 `plugin.json` 在根目录的 zip；路径穿越（`../`）直接拒绝。

### 市场本身也是一个插件

和 LuckyLilliaBot 一样，市场界面是内置的一个插件（`market`），它自己也在注册表里。这样「市场」可以停用，不影响 harness 本体。

### 第一版不做

- npm 镜像、GitHub Release 回退（没有 npm 包可下）。
- 依赖树解析（`requires` 只是服务名，不是包依赖）。
- 签名验证（只有 sha256 完整性）。
- 自动更新（用户手动点）。

---

## 以后做：完整市场（有了脚本引擎 / 可执行插件后）

这一节是给 05 的 B 方案（脚本引擎）准备的，照 LuckyLilliaBot 的做法。

### 包形态

插件 = npm 包：`package.json` + 构建产物 + 可选 `webui/ assets/ docs/`。
`package.json` 里有 `llbot` 字段（我们叫 `botforge`）：

```json
{
  "name": "@scope/plugin-weather",
  "version": "1.0.0",
  "botforge": {
    "title": "天气",
    "description": "...",
    "category": "tool",
    "icon": "...",
    "details": "...",
    "screenshots": [],
    "service": true,
    "webui": false,
    "apiVersion": 1
  },
  "dependencies": { ... }
}
```

### 分发源与回退

- 多家 npm 镜像（默认 registry、npmmirror、华为云、腾讯云），失败回退 **GitHub Release**。
- 下载后校验完整性（LuckyLilliaBot 用 tarball 摘要），不匹配中止。
- **不执行** `install` / `postinstall` 生命周期脚本——装进去就是能跑的产物，不在用户手机上构建。

### 依赖树

- `botforge.dependencies` 整棵树解析。
- 缺包 / 版本不匹配 / 循环依赖 → **中止安装**，不装一半。
- 第一版（描述符市场）没有这一层，因为 `requires` 是服务名不是包。

### 信任与覆盖

- 本地压缩包（ZIP / tgz / tar.gz）首次需勾信任。
- **内置插件不可覆盖**。
- 卸载时勾选保留配置。

---

## 权限（接 09-security.md）

- 插件注册的工具走**同一套指令级权限**（OWNER/ADMIN/EVERYONE），不因为来自插件就放宽。
- 插件声明的 `requires` 服务必须在 `PluginContext.service(...)` 里取得到；取不到 → 该插件不启用（状态「待定」）。
- 插件**无沙箱**（进程内，与 LuckyLilliaBot 一致）——文档要诚实写明：装进来就是信任它。

---

## 与 LuckyLilliaBot 的差异

| 项 | LuckyLilliaBot | 本 Harness 第一版 | 以后 |
|---|---|---|---|
| 插件形态 | npm 包 | 目录 + `plugin.json` | 脚本引擎 / npm 包 |
| 市场目录 | `plugins.json` 精确版本 | `index.json` 精确版本 + sha256 | 同 |
| 分发源 | npm 镜像 + GitHub Release | 静态 `index.json` + zip | npm 镜像 + GitHub Release |
| 依赖树 | `llbot.dependencies` | 无（`requires` 是服务名） | 有 |
| 生命周期脚本 | 不执行 | 不执行 | 不执行 |
| 本地安装 | zip/tgz/tar.gz + 信任 | zip + 信任 | 同 |
| 内置插件不可覆盖 | 是 | 是 | 是 |
| 卸载保留配置 | 是 | 是 | 是 |

---

## 开放项

1. **签名**——未定。用户目前不知道要不要做，第一版只有 sha256 完整性（防传输损坏，不防恶意作者）。以后要加的话，方向是"发布者用私钥签 `index.json` 或 zip，客户端内置公钥验"；现在别假装有。
2. 脚本引擎（B 方案）的沙箱边界——等真要做时再定，文档已说明「无沙箱」是诚实标注。
3. `index.json` 托管已定：**GitHub 仓库**（raw 地址拉取）。分支/仓库名以后定。
