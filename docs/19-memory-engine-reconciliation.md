# 19 — MemoryEngine 版本分歧与处理决定（standalone vs vendored）

> 目的：记录 standalone 仓库 `BotForge-MemoryEngine` 与 `botforge-harness` 内 vendored 副本（`:memory-core`、`:memory-storage-android`）之间的版本分歧，并给出明确的处理决定。
> 对应任务：`docs/18-ui-rebuild-task-plan.md:172` Phase 6 第 1 项最后一条（"Reconcile divergence between standalone `BotForge-MemoryEngine` ... and the vendored Kotlin `2.5.0` copy"）。
> 本文件为只读核对 + 决定记录，**本次未修改 standalone 仓库，也未修改任何 `.kt` 文件**。

## 1. 本机查找结果

- 已按要求检查 `/sdcard/AndroidIDEProjects/`：目录下只有 `BotForge`（这是**另一个**工程：`rootProject.name = "BotForge"`，只有 `:app` 一个模块，QQ 机器人应用，Kotlin 1.9.22 / AGP 8.2.0，且 `git log` 显示 "does not have any commits yet"，0 个 tag），**不是** `BotForge-MemoryEngine`。
- 另外在 `/sdcard`（深度 4–6）和 `/storage/emulated/0` 搜索了 `*MemoryEngine*`、`*memory-engine*`、`*BotForge*` 目录，以及含 `BotForge-MemoryEngine` 字样的 gradle/README 文件，均无命中。
- **结论：本次未在设备上找到 standalone 仓库副本**（`/sdcard/AndroidIDEProjects/BotForge-MemoryEngine` 不存在）。因此下表中 standalone 一列的版本号/构建版本/About 说法，**只能引用本仓库已有文档的记载，本次无法用 standalone 仓库的 `build.gradle`、`git tag`、`git log` 现场复核**，已在表中标注来源。

## 2. 对比表

| 维度 | standalone `BotForge-MemoryEngine` | botforge-harness 内 vendored 副本 |
|---|---|---|
| 设备上是否存在 | **否** —— 本次未在设备上找到 standalone 仓库副本（`/sdcard/AndroidIDEProjects/` 下只有 `BotForge` 应用工程，无 MemoryEngine 目录） | 是：`memory-core/`、`memory-storage-android/` 两个模块，已被 `settings.gradle.kts` include（`:memory-core`、`:memory-storage-android`），共 25 个受跟踪文件 |
| 版本号 | `v0.2.4`（来源：`docs/07-memory.md:107`、`docs/02-architecture.md:59`、`docs/18-ui-rebuild-task-plan.md:172`；本次未复核） | 无独立版本号，随主仓库走；主仓库 `app/build.gradle.kts:16` `versionName = "0.1.0"`，git tag 只有 `v0.1.0` |
| Kotlin 版本 | `1.9.22`（来源同上，未复核） | **`2.5.0`**（`build.gradle.kts:2`、`:5`、`:6`，已核实） |
| AGP 版本 | `8.2.2`（来源同上，未复核） | **`9.5.0`**（`build.gradle.kts:3-4`，已核实） |
| tag 数量 | `0`（来源同上，未复核） | 主仓库 1 个（`v0.1.0`），记忆模块本身无独立 tag |
| About / 版本展示 | 文档记载 standalone 的 About 页写 `v0.1`，与 `v0.2.4` 自相矛盾（来源同上，未复核） | 无 About 页；版本只在 `versionName` 体现 |
| 与上游的偏离量 | 基线 | 自 `b504a06`（"wire BotForge-MemoryEngine as the real memory system"）引入以来，**17 次提交**改动了这两个模块：`6796701`（supersede 双向指针 + `validUntil` 过滤）、`d2599ef`（生产写入走 `ingestDeduped`）、`d463a82`（`EmbeddingProvider` + `LocalHashEmbeddingProvider`）、`e5c4b46`（embedding 重试队列 drain）、`2ff9c84`（重试上限 + 指数退避）、`2020c77`（`BpeTokenCounter`）、`52a25b2`/`776d6d0`/`66b869f`（迁移与列选择修复）等 |
| 存储 schema 版本 | `v0.2.4` 时期为 v3/v4（`docs/07-memory.md:107` 记载仅 5 处 lint 适配差异） | **`SCHEMA_VERSION = 5`**（`AndroidMemoryDao.kt:811`）；新增 `embedding_retry_queue.attempts`、`next_attempt_at` 列（`:79-83`、`:915-921`） |
| 结论 | 已明显落后，且自身版本标识不一致 | 唯一持续演进、有测试覆盖的版本 |

## 3. 决定

**本仓以 `botforge-harness` 内的 vendored 副本（`:memory-core` + `:memory-storage-android`）为唯一真源（single source of truth）；standalone `BotForge-MemoryEngine` 仓库标记为归档 / 停止维护，不再单独发版。**

依据：

1. **vendored 副本已实质领先，不是"拷贝落后于上游"而是"上游落后于拷贝"**。17 次提交里包含 blueprint 审计要求的多项不变量修复（1.2 supersede 指针与 `validUntil` 过滤、1.3 `ingestDeduped` 生产写入路径、1.7 重试上限与退避、1.6 `BpeTokenCounter`），这些都不在 `v0.2.4` 里；反过来 standalone 没有任何本仓缺失的能力。
2. **构建栈不可兼容**。standalone 的 Kotlin 1.9.22 / AGP 8.2.2 与本仓 Kotlin 2.5.0 / AGP 9.5.0 不同代；把 vendored 副本回推给 standalone 需要它单独维护一套旧栈构建，属于纯成本。
3. **双向同步已不现实**。两个模块已在 schema（v4→v5）、公开契约（`EmbeddingProvider`、`drainEmbeddingRetries`、`ingestDeduped`、`markEmbeddingRetryFailed`）上分叉，合并冲突面持续扩大；继续"双写"只会制造第三个版本。
4. **仓库唯一性优先**。`docs/07-memory.md:107` 与 `docs/02-architecture.md:59-60` 已把这两个模块描述为"来自 v0.2.4 的副本"，一旦它们成为真源，文档口径必须改成"本仓自有模块"，否则下一个维护者会继续以为上游才是源。

## 4. 需要执行的后续动作（本次不执行，仅登记）

1. 在 standalone 仓库（本机不存在，需在有副本的机器上操作）：
   - 顶部 `README.md` 加归档横幅：`> 本项目已归档。真源已迁移到 a2006-dev/botforge-harness 的 :memory-core / :memory-storage-android 模块，本仓库不再接受功能更新与单独发版。`
   - 打一个收尾 tag `v0.2.4-final`（指向最后一个已知提交），之后在 GitHub 上把仓库设为 **Archived**。
   - 可选：在仓库 `ARCHIVED.md` 里链接到本文件（`docs/19-memory-engine-reconciliation.md`）说明分叉点。
2. 在本仓（后续文档轮次，本次只允许改 `docs/17` 与新建 `docs/19`）：
   - 修正 `docs/07-memory.md:107` 的"仅 5 处与上游不同"说法——现在差异已远超 5 处（schema v5、重试列、BPE 计数器、embedding provider 等），应改为"本仓自有，源自 v0.2.4，已独立演进"。
   - 修正 `docs/02-architecture.md:59` 的"来自 BotForge-MemoryEngine v0.2.4"为"源自 v0.2.4，现为本仓真源"。
   - 在 `docs/07-memory.md:5` 的"独立仓库"表述旁加一句"已归档，真源在本仓"。
3. 给 vendored 模块补一条版本锚点：在 `docs/07-memory.md` 记录"分叉基线 = `v0.2.4`（tag `v0.2.4-final`），之后全部变更见本仓 git log -- memory-core memory-storage-android"。

## 5. 风险

- **无法复核 standalone 现状**：本机无该仓库，表中 standalone 一列的 `v0.2.4` / Kotlin 1.9.22 / AGP 8.2.2 / 0 tags / About 写 v0.1 全部来自本仓既有文档记载。若 standalone 在这之后有过提交，归档前需先比对一次，避免丢掉别人推上去的改动（概率低，但归档是不可逆动作）。
- **归档需要外部操作**：本设备上没有该仓库，`git tag v0.2.4-final` 与 GitHub Archive 都只能由持有副本的一方执行；本次只登记动作，不宣称已完成。
- **许可**：`docs/research-refs.md:7` 记录该仓库"未见 LICENSE，用户确认自有"。既然转为本仓自有模块，建议在 `docs/07-memory.md` 或本仓 `LICENSE` 说明中明确这两个模块的版权归属，避免后续被误认为第三方代码。
- **外部引用断裂**：如果 standalone 曾发布到 jitpack/maven 或被其它工程以源码/依赖方式引用，归档后这些引用会停在 `v0.2.4-final` 且不再收到 schema v5 等修复。
- **文档滞后风险**：若第 4 节第 2 条的本仓文档修正不做，`docs/07-memory.md` 仍会把真源描述成上游副本，与本文决定矛盾。
