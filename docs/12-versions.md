# 12 — 版本组合

> 依据：kotlinlang.org 官方发布页 + Android Gradle Plugin 官方 release notes（查于 2026-12）。
> 原则：用户要求"Kotlin 不钉 1.9.22，GitHub CI 能构建即可，选体验最好的稳定组合"。

## 选型结论

| 组件 | 版本 | 说明 |
|---|---|---|
| Kotlin | **2.5.0** | 官方最新稳定语言版（2026-12-02 发布），支持到 2028-06 |
| AGP | **9.5.0** | 官方最新稳定 Android Gradle Plugin（2026-10），最低要求 JDK 17 |
| Gradle | **9.6.0** | AGP 9.5 的默认/最低 Gradle |
| JDK | **17** | AGP 9.5 最低 JDK 17（也是用户要求的 JVM Target） |
| minSdk | 26 | 用户要求 |
| JVM target | 17 | 用户要求 |

## 为什么是这组

- **Kotlin 2.5.0**：官方最新稳定语言版。选它一劳永逸解决"版本围栏"——MCP sdk、koog、Room 2.7+、workflow-kotlin 这些要求 2.0/2.3/2.4+ 的库都能用。
- **AGP 9.5.0**：官方最新稳定，2026-10 发布，支持到 API 37。Gradle 默认 9.6.0，JDK 17。
- **JDK 17**：AGP 9.5 最低要求，正好等于用户要求的 JVM Target 17。

## 备选（如果想保守）

- Kotlin **2.4.21**（2026-10 的 bugfix 版）+ AGP 9.x：与 2.5.0 只差一个大版本，但 MCP sdk 要 2.4.21、koog 要 2.3.10+、Room 2.7+ 要 2.0+ 也都满足。
- **不建议**回到 1.9.22：会让 Room 只能 ≤2.6.1、MCP 官方库完全不能用。

## 依赖库（按需在实现阶段固定）

| 库 | 用途 | 说明 |
|---|---|---|
| kotlinx-coroutines-core | 协程/Flow | 用 Kotlin 2.5 配套版本 |
| kotlinx-serialization-json | JSON | 配套版本 |
| OkHttp (+ okhttp-sse) | HTTP/SSE | 流式；真项目实测 5.x 可用 |
| （可选）KSP | 注解处理 | 若用 Room；我们不用 Room，可省 |

## 注意

- **Kotlin 2.5.0 + AGP 9.5.0 是"最新稳定"组合，未经本项目实际构建验证**。第一次搭 Gradle 时要 `./gradlew build` 跑通一次，有版本冲突就回退到 2.4.21 那组。
- Kotlin 从 2.0 起有"语言版 / 工具版 / bugfix 版"三种，选语言版（2.x.0）即可。
- 版本是"体验感最好的"——即最新稳定、库都能用。不是"随便选"。

## 来源

- Kotlin releases: https://kotlinlang.org/docs/releases.html（最新 2.5.0，2026-12-02）
- AGP release notes: https://developer.android.com/build/releases/gradle-plugin（AGP 9.5.0，Gradle 9.6.0，JDK 17）
