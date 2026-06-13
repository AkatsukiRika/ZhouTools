package ui.fragment

import helper.AgentLlmConfig
import helper.AgentLlmMessage
import helper.AgentLlmProtocol
import helper.AgentLlmResult
import helper.AgentLlmRole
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
        assertEquals(AgentLlmProtocol.Anthropic, capturedConfig?.protocol)
        assertEquals("", capturedConfig?.apiKey)
        assertEquals("", capturedConfig?.baseUrl)
        assertEquals(1, capturedMessages.size)
        assertEquals(AgentLlmRole.User, capturedMessages.first().role)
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
