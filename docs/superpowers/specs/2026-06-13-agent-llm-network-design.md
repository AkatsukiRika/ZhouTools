# Agent LLM Network Design

## 背景

Agent 页面当前只有本地占位回复。项目已经在 `commonMain` 使用 Ktor 和 kotlinx.serialization，并且已有 `helper/NetworkHelper.kt` 处理普通业务接口。LLM API 的认证、路径、请求体和响应结构与现有业务接口不同，因此新增一个 Agent 专用网络类，避免把通用同步接口和第三方 LLM 协议混在一起。

## 目标

- 在 `composeApp/src/commonMain/kotlin/helper` 新增 Agent 专用 LLM 网络请求类。
- 支持 OpenAI Chat Completions 协议和 Anthropic Messages 协议。
- 支持调用方配置 API Key、Base URL、协议和模型名。
- 提供统一的请求/响应结果，便于 `AgentViewModel` 后续替换占位回复。
- 保持 Kotlin Multiplatform commonMain 可用，不引入平台专属实现。

## 非目标

- 本次不扩展设置页 UI。
- 本次不新增 API Key 持久化入口。
- 本次不实现流式输出。
- 本次不改造 Agent 页面消息展示交互。

## 设计

新增 `helper/AgentLlmNetworkHelper.kt`。网络类使用项目现有 Ktor 依赖和 JSON 配置，暴露一个主要 suspend 方法：

```kotlin
suspend fun sendChatCompletion(
    config: AgentLlmConfig,
    messages: List<AgentLlmMessage>
): AgentLlmResult
```

`AgentLlmConfig` 包含：

- `protocol`: `OpenAI` 或 `Anthropic`
- `apiKey`: 调用方传入的 API Key
- `baseUrl`: 可选。为空时按协议使用默认官方 Base URL
- `model`: 实际模型名，例如 `gpt-4.1-mini`、`claude-3-5-sonnet-latest`
- `maxTokens`: Anthropic 必需，OpenAI 可不传

`AgentLlmMessage` 包含统一 role 和 content。OpenAI 请求会直接映射为 `messages`；Anthropic 请求会把 system 消息合并到顶层 `system` 字段，并把 user/assistant 消息放入 `messages`。

`AgentLlmResult` 使用 sealed interface：

- `Success(content: String)`
- `Failure(message: String?)`

失败包括空 API Key、空模型、HTTP 异常、响应解析失败、供应商返回错误等。

## 协议细节

OpenAI:

- 默认 Base URL: `https://api.openai.com`
- Endpoint: `/v1/chat/completions`
- Header: `Authorization: Bearer <apiKey>`
- Body: `model`、`messages`
- Response: 解析 `choices[0].message.content`

Anthropic:

- 默认 Base URL: `https://api.anthropic.com`
- Endpoint: `/v1/messages`
- Header: `x-api-key: <apiKey>`、`anthropic-version: 2023-06-01`
- Body: `model`、`max_tokens`、`messages`，有 system 消息时追加顶层 `system`
- Response: 解析 `content` 数组内第一个 `type == "text"` 的 `text`

Base URL 拼接时会移除末尾 `/`，避免产生双斜杠。

## 错误处理

网络类不抛出业务异常给调用方，统一返回 `AgentLlmResult.Failure`。错误消息优先使用供应商响应里的 `error.message`；如果没有可读错误，使用异常 message；仍为空时返回通用失败。

请求前会校验：

- API Key 不能为空。
- Model 不能为空。
- 消息列表不能为空。

## 测试

新增 commonTest，优先覆盖纯逻辑：

- OpenAI 请求 JSON 和 Header 映射，通过可测试的请求构建逻辑覆盖。
- Anthropic 请求 JSON、Header 和 system 字段映射，通过可测试的请求构建逻辑覆盖。
- OpenAI 响应内容解析。
- Anthropic 响应内容解析。
- 空 API Key、空模型、空消息的失败结果。

不跑 iOS 测试，遵守项目指令。

## 后续接入

后续可以在 `AgentViewModel` 注入或调用 `AgentLlmNetworkHelper`，将当前 `buildPlaceholderReply` 替换为真实 API 调用。设置页可单独加入 LLM 配置项，并把 API Key、Base URL、协议、模型持久化到 `AppStore`。
