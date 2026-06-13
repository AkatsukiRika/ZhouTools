# Agent ViewModel LLM Integration Design

## 背景

Agent 页面当前通过 `AgentViewModel` 管理 MVI 状态，但发送消息仍然使用本地占位回复。项目已经新增 `helper/AgentLlmNetworkHelper.kt`，可通过统一配置调用 Anthropic/OpenAI 协议。本次只把 Agent 页面接入该 Helper，不新增设置页和持久化。

## 目标

- `AgentViewModel` 使用 `AgentLlmNetworkHelper` 发起真实 LLM 请求。
- 保持 MVI：`AgentFragment` 只读取 `AgentState` 和派发 `AgentAction`，不直接调用网络。
- API Key 和 Base URL 先留为空常量，完成后由开发者在 `AgentViewModel.kt` 内填入。
- API Key 为空时仍允许点击发送，并通过 `errorMessage` 显示配置缺失错误。
- Fast / Balanced / Deep 映射到 Anthropic Claude 模型。

## 非目标

- 不新增设置页 UI。
- 不新增 API Key/Base URL 持久化。
- 不实现流式响应。
- 不切换到 OpenAI 协议；本次三档模型都使用 Anthropic 协议。

## 模型映射

`AgentModel` 增加实际模型 ID：

- Fast: `claude-haiku-4-5`
- Balanced: `claude-sonnet-4-6`
- Deep: `claude-opus-4-8`

`AgentFragment` 继续只展示 `displayName`，不展示模型 ID。

## ViewModel 设计

`AgentViewModel` 构造函数接收一个 LLM sender 依赖，默认使用 `AgentLlmNetworkHelper::sendChatCompletion`。测试可以注入 fake sender，避免真实网络。

发送流程：

1. `AgentAction.SendMessage` 进入 `sendMessage()`。
2. 空输入和 `isSending == true` 保持原行为。
3. 追加用户消息，清空输入，设置 `isSending = true`。
4. 将当前对话消息转换为 `AgentLlmMessage`：
   - `AgentRole.User` -> `AgentLlmRole.User`
   - `AgentRole.Assistant` -> `AgentLlmRole.Assistant`
   - `AgentRole.System` -> `AgentLlmRole.System`
   - welcome 消息不发送给 LLM，避免把 UI 欢迎语当成上下文。
5. 构造 `AgentLlmConfig(protocol = Anthropic, apiKey = AGENT_LLM_API_KEY, baseUrl = AGENT_LLM_BASE_URL, model = selectedModel.llmModelId)`。
6. 成功时追加 assistant 消息，状态为 `Sent`。
7. 失败时不追加空 assistant 消息，设置 `errorMessage`，并把 `isSending` 复位为 false。

失败时用户消息保持已发送状态，便于之后补充 Retry 逻辑；本次不改现有 `RetryMessage` 语义。

## Fragment 设计

`AgentFragment` 继续派发 action。为让用户能看到 API Key 缺失或网络错误，页面在 `state.errorMessage` 非空时展示一个轻量错误文本区域，并提供关闭入口或点击后派发 `DismissError`。

发送按钮保持可点击；API Key 为空时由 ViewModel 返回错误状态。

## 错误处理

- `AgentLlmResult.Failure(message)` 显示 `message`。
- message 为空时使用通用文案 `LLM request failed.`。
- 协程取消由 Helper 重抛，ViewModel 不把取消显示为错误。

## 测试

更新 `AgentViewModelTest`：

- 初始模型仍显示 Balanced。
- Fast / Balanced / Deep 的实际模型 ID 映射正确。
- 发送成功时追加 user 和 assistant 消息，并更新会话标题。
- API Key 为空或 fake sender 返回失败时，允许发送但设置 `errorMessage`，`isSending` 复位。
- 发送时传给 fake sender 的 model 是当前选中的 `llmModelId`。

更新 `AgentFragment` 的行为不新增 UI 截图测试；通过编译校验覆盖。

不运行 iOS 测试。
