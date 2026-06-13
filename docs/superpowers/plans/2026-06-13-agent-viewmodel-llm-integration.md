# Agent ViewModel LLM Integration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Connect the Agent page MVI flow to `AgentLlmNetworkHelper` while leaving API Key and Base URL empty for later configuration.

**Architecture:** Keep networking out of `AgentFragment`; it continues to render `AgentState` and dispatch `AgentAction`. `AgentViewModel` owns the send workflow, maps UI models/messages to `AgentLlmConfig` and `AgentLlmMessage`, and accepts an injectable sender function for tests.

**Tech Stack:** Kotlin Multiplatform, Compose Multiplatform, AndroidX ViewModel, kotlinx.coroutines, kotlin.test.

---

## File Structure

- Modify: `composeApp/src/commonMain/kotlin/ui/fragment/AgentViewModel.kt`
  - Responsibility: Agent MVI state/action reducer, model mapping, LLM request orchestration, conversation updates.
- Modify: `composeApp/src/commonMain/kotlin/ui/fragment/AgentFragment.kt`
  - Responsibility: render Agent state, dispatch UI actions, show dismissible error message from state.
- Modify: `composeApp/src/commonTest/kotlin/ui/fragment/AgentViewModelTest.kt`
  - Responsibility: ViewModel behavior tests using a fake LLM sender.

---

### Task 1: Add Failing ViewModel Tests for LLM Integration

**Files:**
- Modify: `composeApp/src/commonTest/kotlin/ui/fragment/AgentViewModelTest.kt`

- [ ] **Step 1: Replace the test file with async-aware tests**

Update `composeApp/src/commonTest/kotlin/ui/fragment/AgentViewModelTest.kt` to include fake sender support and these tests:

```kotlin
package ui.fragment

import helper.AgentLlmConfig
import helper.AgentLlmMessage
import helper.AgentLlmResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

class AgentViewModelTest {

    @Test
    fun initialStateContainsWelcomeMessageAndEmptyInput() {
        val viewModel = AgentViewModel()

        val state = viewModel.uiState.value

        assertEquals("", state.inputText)
        assertFalse(state.isSending)
        assertNull(state.errorMessage)
        assertEquals(1, state.conversations.size)
        assertEquals(state.conversations.first().id, state.currentConversationId)
        assertEquals("Balanced", state.selectedModel.displayName)
        assertEquals("claude-sonnet-4-6", state.selectedModel.llmModelId)
        assertEquals(1, state.messages.size)
        assertEquals(AgentRole.Assistant, state.messages.first().role)
        assertEquals(AgentMessageStatus.Sent, state.messages.first().status)
    }

    @Test
    fun defaultModelsMapToClaudeModels() {
        val models = AgentModel.defaults()

        assertEquals("claude-haiku-4-5", models.first { it.id == "fast" }.llmModelId)
        assertEquals("claude-sonnet-4-6", models.first { it.id == "balanced" }.llmModelId)
        assertEquals("claude-opus-4-8", models.first { it.id == "deep" }.llmModelId)
    }

    @Test
    fun inputChangedUpdatesInputText() {
        val viewModel = AgentViewModel()

        viewModel.dispatch(AgentAction.InputChanged("Plan my day"))

        assertEquals("Plan my day", viewModel.uiState.value.inputText)
    }

    @Test
    fun sendMessageIgnoresBlankInput() {
        val viewModel = AgentViewModel()

        viewModel.dispatch(AgentAction.InputChanged("   "))
        viewModel.dispatch(AgentAction.SendMessage)

        val state = viewModel.uiState.value
        assertEquals("   ", state.inputText)
        assertEquals(1, state.messages.size)
    }

    @Test
    fun sendMessageAppendsUserAndAssistantMessages() = runBlocking {
        val viewModel = AgentViewModel(
            llmSender = { _, _ -> AgentLlmResult.Success("Here is the plan.") }
        )

        viewModel.dispatch(AgentAction.InputChanged("Plan my day"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()

        val state = viewModel.uiState.value
        assertEquals("", state.inputText)
        assertFalse(state.isSending)
        assertNull(state.errorMessage)
        assertEquals(3, state.messages.size)
        assertEquals(AgentRole.User, state.messages[1].role)
        assertEquals("Plan my day", state.messages[1].content)
        assertEquals(AgentMessageStatus.Sent, state.messages[1].status)
        assertEquals(AgentRole.Assistant, state.messages[2].role)
        assertEquals("Here is the plan.", state.messages[2].content)
        assertEquals(AgentMessageStatus.Sent, state.messages[2].status)
    }

    @Test
    fun sendMessagePassesSelectedClaudeModelToLlmSender() = runBlocking {
        var capturedConfig: AgentLlmConfig? = null
        var capturedMessages: List<AgentLlmMessage> = emptyList()
        val viewModel = AgentViewModel(
            llmSender = { config, messages ->
                capturedConfig = config
                capturedMessages = messages
                AgentLlmResult.Success("Deep answer")
            }
        )

        viewModel.dispatch(AgentAction.SelectModel("deep"))
        viewModel.dispatch(AgentAction.InputChanged("Think deeply"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()

        assertEquals("claude-opus-4-8", capturedConfig?.model)
        assertEquals("", capturedConfig?.apiKey)
        assertEquals("", capturedConfig?.baseUrl)
        assertEquals(1, capturedMessages.size)
        assertEquals("Think deeply", capturedMessages.first().content)
    }

    @Test
    fun sendFailureKeepsUserMessageAndShowsError() = runBlocking {
        val viewModel = AgentViewModel(
            llmSender = { _, _ -> AgentLlmResult.Failure("API Key is required.") }
        )

        viewModel.dispatch(AgentAction.InputChanged("Hello"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()

        val state = viewModel.uiState.value
        assertFalse(state.isSending)
        assertEquals("API Key is required.", state.errorMessage)
        assertEquals(2, state.messages.size)
        assertEquals(AgentRole.User, state.messages[1].role)
        assertEquals("Hello", state.messages[1].content)
    }

    @Test
    fun dismissErrorClearsErrorMessage() = runBlocking {
        val viewModel = AgentViewModel(
            llmSender = { _, _ -> AgentLlmResult.Failure("API Key is required.") }
        )

        viewModel.dispatch(AgentAction.InputChanged("Hello"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()
        viewModel.dispatch(AgentAction.DismissError)

        assertNull(viewModel.uiState.value.errorMessage)
    }

    @Test
    fun createConversationAddsConversationAndSwitchesToIt() {
        val viewModel = AgentViewModel()
        val initialConversationId = viewModel.uiState.value.currentConversationId

        viewModel.dispatch(AgentAction.CreateConversation)

        val state = viewModel.uiState.value
        assertEquals(2, state.conversations.size)
        assertFalse(state.currentConversationId == initialConversationId)
        assertEquals(1, state.messages.size)
        assertEquals(AgentRole.Assistant, state.messages.first().role)
    }

    @Test
    fun openConversationSwitchesCurrentMessages() = runBlocking {
        val viewModel = AgentViewModel(
            llmSender = { _, _ -> AgentLlmResult.Success("Answer") }
        )
        val firstConversationId = viewModel.uiState.value.currentConversationId
        viewModel.dispatch(AgentAction.InputChanged("First chat"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()
        viewModel.dispatch(AgentAction.CreateConversation)
        viewModel.dispatch(AgentAction.InputChanged("Second chat"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()

        viewModel.dispatch(AgentAction.OpenConversation(firstConversationId))

        val state = viewModel.uiState.value
        assertEquals(firstConversationId, state.currentConversationId)
        assertEquals("First chat", state.messages[1].content)
    }

    @Test
    fun selectModelUpdatesSelectedModel() {
        val viewModel = AgentViewModel()

        viewModel.dispatch(AgentAction.SelectModel("deep"))

        val state = viewModel.uiState.value
        assertEquals("deep", state.selectedModel.id)
        assertEquals("Deep", state.selectedModel.displayName)
        assertEquals("claude-opus-4-8", state.selectedModel.llmModelId)
    }

    @Test
    fun firstUserMessageBecomesConversationTitle() = runBlocking {
        val viewModel = AgentViewModel(
            llmSender = { _, _ -> AgentLlmResult.Success("Summary") }
        )

        viewModel.dispatch(AgentAction.InputChanged("Summarize project status"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()

        val state = viewModel.uiState.value
        assertEquals("Summarize project status", state.conversations.first().title)
    }
}
```

- [ ] **Step 2: Run tests and verify failure**

Run:

```bash
./gradlew :composeApp:testDebugUnitTest --tests ui.fragment.AgentViewModelTest
```

Expected: FAIL with unresolved references such as `llmModelId`, constructor parameter `llmSender`, and `awaitPendingSend`.

- [ ] **Step 3: Commit failing tests**

Run:

```bash
git add composeApp/src/commonTest/kotlin/ui/fragment/AgentViewModelTest.kt
git commit -m "test: cover agent llm viewmodel integration"
```

---

### Task 2: Connect AgentViewModel to AgentLlmNetworkHelper

**Files:**
- Modify: `composeApp/src/commonMain/kotlin/ui/fragment/AgentViewModel.kt`
- Test: `composeApp/src/commonTest/kotlin/ui/fragment/AgentViewModelTest.kt`

- [ ] **Step 1: Implement the ViewModel integration**

Modify `AgentViewModel.kt` with these structural changes:

```kotlin
import androidx.lifecycle.viewModelScope
import helper.AgentLlmConfig
import helper.AgentLlmMessage
import helper.AgentLlmNetworkHelper
import helper.AgentLlmProtocol
import helper.AgentLlmResult
import helper.AgentLlmRole
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
```

Change `AgentModel`:

```kotlin
data class AgentModel(
    val id: String,
    val displayName: String,
    val llmModelId: String
) {
    companion object {
        fun defaults(): List<AgentModel> {
            return listOf(
                AgentModel(id = "fast", displayName = "Fast", llmModelId = "claude-haiku-4-5"),
                AgentModel(id = DEFAULT_AGENT_MODEL_ID, displayName = "Balanced", llmModelId = "claude-sonnet-4-6"),
                AgentModel(id = "deep", displayName = "Deep", llmModelId = "claude-opus-4-8")
            )
        }
    }
}
```

Change the class constructor and add a pending job:

```kotlin
class AgentViewModel(
    private val llmSender: suspend (AgentLlmConfig, List<AgentLlmMessage>) -> AgentLlmResult = AgentLlmNetworkHelper::sendChatCompletion
) : ViewModel() {

    private val _uiState = MutableStateFlow(AgentState())
    val uiState: StateFlow<AgentState> = _uiState.asStateFlow()

    private var nextMessageId = 1L
    private var nextConversationId = 1L
    private var pendingSendJob: Job? = null
```

Add a test hook:

```kotlin
    internal suspend fun awaitPendingSend() {
        pendingSendJob?.join()
    }
```

Replace placeholder send with coroutine-backed LLM send:

```kotlin
    private fun sendMessage() {
        val state = _uiState.value
        if (state.isSending) {
            return
        }

        val prompt = state.inputText.trim()
        if (prompt.isEmpty()) {
            return
        }

        val userMessage = createMessage(
            role = AgentRole.User,
            content = prompt,
            status = AgentMessageStatus.Sent
        )
        val requestMessages = (state.messages + userMessage).toLlmMessages()
        val requestConfig = AgentLlmConfig(
            protocol = AgentLlmProtocol.Anthropic,
            apiKey = AGENT_LLM_API_KEY,
            baseUrl = AGENT_LLM_BASE_URL,
            model = state.selectedModel.llmModelId
        )

        _uiState.update {
            val currentMessages = it.messages + userMessage
            it.copy(
                messages = currentMessages,
                conversations = it.conversations.updateCurrentConversation(
                    currentConversationId = it.currentConversationId,
                    messages = currentMessages,
                    updatedAt = userMessage.createdAt
                ),
                inputText = "",
                isSending = true,
                errorMessage = null
            )
        }

        pendingSendJob = viewModelScope.launch {
            when (val result = llmSender(requestConfig, requestMessages)) {
                is AgentLlmResult.Success -> appendAssistantMessage(result.content)
                is AgentLlmResult.Failure -> showSendError(result.message)
            }
        }
    }
```

Add helpers inside `AgentViewModel`:

```kotlin
    private fun appendAssistantMessage(content: String) {
        val assistantMessage = createMessage(
            role = AgentRole.Assistant,
            content = content,
            status = AgentMessageStatus.Sent
        )
        _uiState.update {
            val currentMessages = it.messages + assistantMessage
            it.copy(
                messages = currentMessages,
                conversations = it.conversations.updateCurrentConversation(
                    currentConversationId = it.currentConversationId,
                    messages = currentMessages,
                    updatedAt = assistantMessage.createdAt
                ),
                isSending = false,
                errorMessage = null
            )
        }
    }

    private fun showSendError(message: String?) {
        _uiState.update {
            it.copy(
                isSending = false,
                errorMessage = message ?: AGENT_LLM_REQUEST_FAILED_MESSAGE
            )
        }
    }

    private fun List<AgentMessage>.toLlmMessages(): List<AgentLlmMessage> {
        return filterNot { it.id == AGENT_WELCOME_MESSAGE_ID }
            .map { message ->
                AgentLlmMessage(
                    role = message.role.toLlmRole(),
                    content = message.content
                )
            }
    }

    private fun AgentRole.toLlmRole(): AgentLlmRole {
        return when (this) {
            AgentRole.User -> AgentLlmRole.User
            AgentRole.Assistant -> AgentLlmRole.Assistant
            AgentRole.System -> AgentLlmRole.System
        }
    }
```

Replace hardcoded welcome id with a constant:

```kotlin
id = AGENT_WELCOME_MESSAGE_ID
```

Add constants:

```kotlin
private const val AGENT_WELCOME_MESSAGE_ID = "welcome"
private const val AGENT_LLM_API_KEY = ""
private const val AGENT_LLM_BASE_URL = ""
private const val AGENT_LLM_REQUEST_FAILED_MESSAGE = "LLM request failed."
```

Remove `buildPlaceholderReply`.

- [ ] **Step 2: Run ViewModel tests**

Run:

```bash
./gradlew :composeApp:testDebugUnitTest --tests ui.fragment.AgentViewModelTest
```

Expected: PASS.

- [ ] **Step 3: Commit ViewModel integration**

Run:

```bash
git add composeApp/src/commonMain/kotlin/ui/fragment/AgentViewModel.kt composeApp/src/commonTest/kotlin/ui/fragment/AgentViewModelTest.kt
git commit -m "feat: connect agent viewmodel to llm helper"
```

---

### Task 3: Show Dismissible Agent Errors in Fragment

**Files:**
- Modify: `composeApp/src/commonMain/kotlin/ui/fragment/AgentFragment.kt`

- [ ] **Step 1: Add error rendering to the fragment**

Add `state.errorMessage` rendering between `ChatContent` and `ChatInputBar`:

```kotlin
                AgentErrorBanner(
                    message = state.errorMessage,
                    onDismiss = {
                        viewModel.dispatch(AgentAction.DismissError)
                    }
                )
```

Add this composable in `AgentFragment.kt`:

```kotlin
@Composable
private fun AgentErrorBanner(
    message: String?,
    onDismiss: () -> Unit
) {
    if (message == null) {
        return
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(AppColors.Red.copy(alpha = 0.12f))
            .clickable(onClick = onDismiss)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = message,
            color = AppColors.Red,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f)
        )
    }
}
```

The banner dismisses on click and does not disable the send button.

- [ ] **Step 2: Run compile check**

Run:

```bash
./gradlew :composeApp:compileDebugKotlinAndroid
```

Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Commit Fragment error UI**

Run:

```bash
git add composeApp/src/commonMain/kotlin/ui/fragment/AgentFragment.kt
git commit -m "feat: show agent llm errors"
```

---

### Task 4: Final Verification

**Files:**
- Verify: `composeApp/src/commonMain/kotlin/ui/fragment/AgentViewModel.kt`
- Verify: `composeApp/src/commonMain/kotlin/ui/fragment/AgentFragment.kt`
- Verify: `composeApp/src/commonTest/kotlin/ui/fragment/AgentViewModelTest.kt`

- [ ] **Step 1: Run Agent and helper tests**

Run:

```bash
./gradlew :composeApp:testDebugUnitTest --tests ui.fragment.AgentViewModelTest --tests helper.AgentLlmNetworkHelperTest
```

Expected: BUILD SUCCESSFUL.

- [ ] **Step 2: Run Android compile check**

Run:

```bash
./gradlew :composeApp:compileDebugKotlinAndroid
```

Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Check working tree**

Run:

```bash
git status --short
```

Expected: clean working tree.

---

## Self-Review

- Spec coverage: The plan connects ViewModel to `AgentLlmNetworkHelper`, keeps Fragment MVI-only, leaves API Key/Base URL empty, allows sending with empty key and displays errors, maps all three models, and avoids settings/persistence/streaming.
- Test coverage: ViewModel tests use fake sender and no real API calls; Fragment changes are covered by compile check.
- Test policy: The plan uses Android/JVM unit tests and Android compile only; it does not run iOS tests.
- Type consistency: `llmModelId`, `llmSender`, `awaitPendingSend`, `AgentLlmConfig`, and `AgentLlmMessage` names are consistent across tasks.
