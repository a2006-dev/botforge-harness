# 11 — Model Provider 清单（照搬 Operit2）

> 来源：`AAswordman/Operit2` → `core/crates/provider/services/src/chat/llmprovider/`
> 许可证：AGPL-3.0 —— **只照搬清单与设计，代码不能直接抄进闭源项目**（见 decisions.md D13）。

## 一、Provider 清单（Operit2 的，全部照搬）

按 Operit2 `AIServiceFactory.rs` 的 `ProviderServiceKind` 枚举，共 19 个：

| # | Provider 类型 | Operit2 枚举名 | 说明 |
|---|---|---|---|
| 1 | LocalGatewayProvider | `LocalGatewayProvider` | 本地网关（转发型） |
| 2 | LocalModelProvider | `LocalModelProvider` | 本地模型（llama/MNN 类） |
| 3 | OpenAIProvider | `OpenAIProvider` | OpenAI 兼容 Chat Completions |
| 4 | OpenAIResponsesProvider | `OpenAIResponsesProvider` | OpenAI Responses API |
| 5 | OpenCodeProvider | `OpenCodeProvider` | OpenCode |
| 6 | ClaudeProvider | `ClaudeProvider` | Anthropic Claude |
| 7 | GeminiProvider | `GeminiProvider` | Google Gemini |
| 8 | OllamaProvider | `OllamaProvider` | Ollama 本地 |
| 9 | QwenAIProvider | `QwenAIProvider` | 通义千问 |
| 10 | KimiProvider | `KimiProvider` | Kimi |
| 11 | MimoProvider | `MimoProvider` | MiMo |
| 12 | DeepseekProvider | `DeepseekProvider` | DeepSeek |
| 13 | MistralProvider | `MistralProvider` | Mistral |
| 14 | OpenRouterProvider | `OpenRouterProvider` | OpenRouter |
| 15 | FourRouterProvider | `FourRouterProvider` | FourRouter |
| 16 | NousPortalProvider | `NousPortalProvider` | Nous Portal |
| 17 | DoubaoAIProvider | `DoubaoAIProvider` | 豆包 |
| 18 | NvidiaAIProvider | `NvidiaAIProvider` | NVIDIA NIM |
| 19 | ToolPkgJsAiProviderService | `ToolPkgJsAiProviderService` | 插件提供的 AI provider |

## 二、共享基础设施（Operit2 里跟 provider 并列的那堆文件）

这些不是某个厂商，是所有 provider 共用的：

| 文件（Operit2） | 作用 | 我们的对应 |
|---|---|---|
| `AIService.rs` | provider trait 定义（流式、用量、取消） | `ModelProvider` 接口 |
| `AIServiceFactory.rs` | 按配置选 provider、构造参数 | `ModelProviderFactory` |
| `ProviderHttp.rs` | 共用 HTTP 客户端 | `ProviderHttp` |
| `StreamingResponseLines.rs` | SSE 行解析 | `SseLineReader` |
| `FirstOutputDeadline.rs` | 首字节超时（防流卡死） | `FirstOutputDeadline` |
| `LlmRetryPolicy.rs` | 重试策略 | `RetryPolicy` |
| `StructuredToolCallBridge.rs` | 结构化 tool call 桥 | `ToolCallBridge` |
| `ProviderUsageNormalizer.rs` | 用量归一化 | `UsageNormalizer` |
| `ThinkingDialect.rs` | 各家 thinking 方言 | `ThinkingDialect` |
| `RateLimitedAIService.rs` / `RateLimiterRegistry.rs` | 限流装饰器 | `RateLimiter` |
| `RequestConcurrencyRegistry.rs` | 并发控制 | `ConcurrencyRegistry` |
| `ApiKeyProvider.rs` | 多 key 池 | `ApiKeyProvider` |
| `ModelListFetcher.rs` / `ModelConfigConnectionTester.rs` | 拉模型列表 / 测连通 | `ModelCatalog` |
| `ProviderQuotaProber.rs` | 额度探测 | 可后置 |

## 三、工厂模式（照搬）

Operit2 的做法：配置 → **解析成一个 provider 类型 + 一组构造参数** → 工厂 new 出来。

```kotlin
// harness-model
enum class ProviderKind {
    LOCAL_GATEWAY, LOCAL_MODEL,
    OPENAI, OPENAI_RESPONSES, OPENCODE,
    CLAUDE, GEMINI, OLLAMA,
    QWEN, KIMI, MIMO, DEEPSEEK, MISTRAL,
    OPENROUTER, FOUR_ROUTER, NOUS_PORTAL,
    DOUBAO, NVIDIA, TOOLPKG_JS,
}

interface ModelProviderFactory {
    fun create(config: ResolvedModelConfig): ModelProvider
}
```

`ResolvedModelConfig` 需要带：`apiEndpoint`、`apiKeyProvider`、`modelName`、`customHeaders`、`providerType`、能力标志（vision/audio/video）、`enableToolCall`、`builtinTools` 等——照 Operit2 的 `ProviderCreateParams` 那几个字段。

## 四、第一批做哪些

Operit2 的 19 个里，**第一批做 4 个**，覆盖大部分场景：

1. **OpenAIProvider**（OpenAI 兼容） —— 一家适配器覆盖 OpenAI / Deepseek / Qwen / Kimi / 豆包 / OpenRouter / Ollama / xAI 等一堆
2. **ClaudeProvider**（格式不同，单独）
3. **GeminiProvider**（格式不同，单独）
4. **OpenAIResponsesProvider**（Responses API）

其余按同一 `ModelProvider` 接口补，模式不变。

## 五、要照搬的「差异全在适配器」原则

Operit2 里 provider 的差异（代理、鉴权、tool call 格式、流式分片、thinking 回放）**全部在各自 provider 文件内**，核心只认统一事件。

我们的 `ModelProvider` 也一样：`AgentRuntime` 只认 `ModelStreamEvent`（见 03-contracts.md），不关心是哪家。

## 六、许可证注意

Operit2 是 **AGPL-3.0**。照搬「清单 + 接口形状 + 工厂思路」属于做法借鉴；**代码不能整段抄**（AGPL 传染）。我们在 Kotlin 里自己写实现，只沿用它的结构。
