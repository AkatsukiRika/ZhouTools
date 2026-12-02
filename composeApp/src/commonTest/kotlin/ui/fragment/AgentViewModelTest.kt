package ui.fragment

import helper.AgentLlmConfig
import helper.AgentLlmMessage
import helper.AgentLlmProtocol
import helper.AgentLlmRole
import helper.AgentLlmStreamEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking

class AgentViewModelTest {

    @Test
    fun initialStateHasEmptyMessagesAndEmptyInput() {
        val viewModel = AgentViewModel()

        val state = viewModel.uiState.value

        assertEquals("", state.inputText)
        assertFalse(state.isSending)
        assertFalse(state.isThinking)
        assertNull(state.errorMessage)
        assertEquals(1, state.conversations.size)
        assertEquals(state.conversations.first().id, state.currentConversationId)
        assertEquals("Balanced", state.selectedModel.displayName)
        assertEquals("claude-sonnet-5-5", state.selectedModel.llmModelId)
        assertTrue(state.messages.isEmpty())
    }

    @Test
    fun defaultModelsMapToClaudeModels() {
        val models = AgentModel.defaults()

        assertEquals("claude-haiku-5-5", models.first { it.id == "fast" }.llmModelId)
        assertEquals("claude-sonnet-5-5", models.first { it.id == "balanced" }.llmModelId)
        assertEquals("claude-opus-5-5", models.first { it.id == "deep" }.llmModelId)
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
        assertTrue(state.messages.isEmpty())
    }

    @Test
    fun sendMessageStreamsUserAndAssistantMessages() = runBlocking {
        val viewModel = AgentViewModel(
            llmStreamer = { _, _ ->
                flowOf(
                    AgentLlmStreamEvent.TextDelta("Here is "),
                    AgentLlmStreamEvent.TextDelta("the plan."),
                    AgentLlmStreamEvent.Completed
                )
            }
        )

        viewModel.dispatch(AgentAction.InputChanged("Plan my day"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()

        val state = viewModel.uiState.value
        assertEquals("", state.inputText)
        assertFalse(state.isSending)
        assertFalse(state.isThinking)
        assertNull(state.errorMessage)
        assertEquals(2, state.messages.size)
        assertEquals(AgentRole.User, state.messages[0].role)
        assertEquals("Plan my day", state.messages[0].content)
        assertEquals(AgentMessageStatus.Sent, state.messages[0].status)
        assertEquals(AgentRole.Assistant, state.messages[1].role)
        assertEquals("Here is the plan.", state.messages[1].content)
        assertEquals(AgentMessageStatus.Sent, state.messages[1].status)
    }

    @Test
    fun sendMessageShowsThinkingStateUntilFirstVisibleDeltaAndAppendsIncrementally() = runBlocking {
        val streamChannel = Channel<AgentLlmStreamEvent>(Channel.UNLIMITED)
        val viewModel = AgentViewModel(
            llmStreamer = { _, _ -> streamChannel.receiveAsFlow() },
            coroutineScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        )

        viewModel.dispatch(AgentAction.InputChanged("Explain SSE"))
        viewModel.dispatch(AgentAction.SendMessage)

        val thinkingState = viewModel.uiState.value
        assertTrue(thinkingState.isSending)
        assertTrue(thinkingState.isThinking)
        assertEquals(2, thinkingState.messages.size)
        val placeholderId = thinkingState.messages[1].id
        assertTrue(thinkingState.messages[1].isThinkingPlaceholder)
        assertEquals(AgentMessageStatus.Sending, thinkingState.messages[1].status)

        streamChannel.send(AgentLlmStreamEvent.TextDelta("\n"))
        assertTrue(viewModel.uiState.value.isThinking)

        streamChannel.send(AgentLlmStreamEvent.TextDelta("Server-Sent"))
        val firstChunkState = viewModel.uiState.value
        assertFalse(firstChunkState.isThinking)
        assertTrue(firstChunkState.isSending)
        assertEquals(placeholderId, firstChunkState.messages[1].id)
        assertEquals("\nServer-Sent", firstChunkState.messages[1].content)
        assertEquals(AgentMessageStatus.Sending, firstChunkState.messages[1].status)

        streamChannel.send(AgentLlmStreamEvent.TextDelta(" Events"))
        assertEquals("\nServer-Sent Events", viewModel.uiState.value.messages[1].content)

        streamChannel.send(AgentLlmStreamEvent.Completed)
        streamChannel.close()
        viewModel.awaitPendingSend()

        val finalState = viewModel.uiState.value
        assertFalse(finalState.isSending)
        assertFalse(finalState.isThinking)
        assertEquals("\nServer-Sent Events", finalState.messages[1].content)
        assertEquals(AgentMessageStatus.Sent, finalState.messages[1].status)
    }

    @Test
    fun sendMessagePassesSelectedClaudeModelToLlmStreamer() = runBlocking {
        var capturedConfig: AgentLlmConfig? = null
        var capturedMessages: List<AgentLlmMessage> = emptyList()
        val viewModel = AgentViewModel(
            llmStreamer = { config, messages ->
                capturedConfig = config
                capturedMessages = messages
                flowOf(
                    AgentLlmStreamEvent.TextDelta("Deep answer"),
                    AgentLlmStreamEvent.Completed
                )
            }
        )

        viewModel.dispatch(AgentAction.SelectModel("deep"))
        viewModel.dispatch(AgentAction.InputChanged("Think deeply"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()

        assertEquals("claude-opus-5-5", capturedConfig?.model)
        assertEquals(AgentLlmProtocol.Anthropic, capturedConfig?.protocol)
        assertEquals(1, capturedMessages.size)
        assertEquals(AgentLlmRole.User, capturedMessages.first().role)
        assertEquals("Think deeply", capturedMessages.first().content)
    }

    @Test
    fun sendFailureDuringThinkingRemovesPlaceholderAndShowsError() = runBlocking {
        val viewModel = AgentViewModel(
            llmStreamer = { _, _ ->
                flowOf(AgentLlmStreamEvent.Failure("API Key is required."))
            }
        )

        viewModel.dispatch(AgentAction.InputChanged("Hello"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()

        val state = viewModel.uiState.value
        assertFalse(state.isSending)
        assertFalse(state.isThinking)
        assertEquals("API Key is required.", state.errorMessage)
        assertEquals(1, state.messages.size)
        assertEquals(AgentRole.User, state.messages[0].role)
        assertEquals("Hello", state.messages[0].content)
    }

    @Test
    fun sendFailureAfterPartialDeltasKeepsPartialAssistantMessageAsFailed() = runBlocking {
        val viewModel = AgentViewModel(
            llmStreamer = { _, _ ->
                flowOf(
                    AgentLlmStreamEvent.TextDelta("Partial response"),
                    AgentLlmStreamEvent.Failure("Connection lost.")
                )
            }
        )

        viewModel.dispatch(AgentAction.InputChanged("Hello"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()

        val state = viewModel.uiState.value
        assertFalse(state.isSending)
        assertFalse(state.isThinking)
        assertEquals("Connection lost.", state.errorMessage)
        assertEquals(2, state.messages.size)
        assertEquals("Partial response", state.messages[1].content)
        assertEquals(AgentMessageStatus.Failed, state.messages[1].status)
    }

    @Test
    fun switchingConversationDuringStreamKeepsDeltasInOriginConversation() = runBlocking {
        val streamChannel = Channel<AgentLlmStreamEvent>(Channel.UNLIMITED)
        val viewModel = AgentViewModel(
            llmStreamer = { _, _ -> streamChannel.receiveAsFlow() },
            coroutineScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        )
        val firstConversationId = viewModel.uiState.value.currentConversationId

        viewModel.dispatch(AgentAction.InputChanged("First question"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.dispatch(AgentAction.CreateConversation)

        assertTrue(viewModel.uiState.value.messages.isEmpty())

        streamChannel.send(AgentLlmStreamEvent.TextDelta("First answer"))
        streamChannel.send(AgentLlmStreamEvent.Completed)
        streamChannel.close()
        viewModel.awaitPendingSend()

        assertTrue(viewModel.uiState.value.messages.isEmpty())

        viewModel.dispatch(AgentAction.OpenConversation(firstConversationId))
        val firstConvState = viewModel.uiState.value
        assertEquals(2, firstConvState.messages.size)
        assertEquals("First question", firstConvState.messages[0].content)
        assertEquals("First answer", firstConvState.messages[1].content)
        assertEquals(AgentMessageStatus.Sent, firstConvState.messages[1].status)
    }

    @Test
    fun dismissErrorClearsErrorMessage() = runBlocking {
        val viewModel = AgentViewModel(
            llmStreamer = { _, _ ->
                flowOf(AgentLlmStreamEvent.Failure("API Key is required."))
            }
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
        assertTrue(state.messages.isEmpty())
    }

    @Test
    fun openConversationSwitchesCurrentMessages() = runBlocking {
        val viewModel = AgentViewModel(
            llmStreamer = { _, _ ->
                flowOf(
                    AgentLlmStreamEvent.TextDelta("Answer"),
                    AgentLlmStreamEvent.Completed
                )
            }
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
        assertEquals("First chat", state.messages[0].content)
    }

    @Test
    fun selectModelUpdatesSelectedModel() {
        val viewModel = AgentViewModel()

        viewModel.dispatch(AgentAction.SelectModel("deep"))

        val state = viewModel.uiState.value
        assertEquals("deep", state.selectedModel.id)
        assertEquals("Deep", state.selectedModel.displayName)
        assertEquals("claude-opus-5-5", state.selectedModel.llmModelId)
    }

    @Test
    fun firstUserMessageBecomesConversationTitle() = runBlocking {
        val viewModel = AgentViewModel(
            llmStreamer = { _, _ ->
                flowOf(
                    AgentLlmStreamEvent.TextDelta("Summary"),
                    AgentLlmStreamEvent.Completed
                )
            }
        )

        viewModel.dispatch(AgentAction.InputChanged("Summarize project status"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()

        val state = viewModel.uiState.value
        assertEquals("Summarize project status", state.conversations.first().title)
    }
}
