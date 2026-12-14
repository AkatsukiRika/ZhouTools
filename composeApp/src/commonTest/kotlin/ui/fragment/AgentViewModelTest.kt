package ui.fragment

import helper.AgentLlmConfig
import helper.AgentLlmErrorType
import helper.AgentLlmMessage
import helper.AgentLlmNetworkHelper
import helper.AgentLlmRole
import helper.AgentLlmStreamEvent
import helper.AgentModelsResult
import helper.AgentRemoteModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.lighthousegames.logging.KmLogging
import repository.AgentConversationRepository
import repository.AgentConversationSummary
import repository.AgentPreferencesStore
import ui.fragment.agent.STREAM_DRAFT_PERSIST_INTERVAL_MS

class AgentViewModelTest {

    private class InMemoryAgentPreferencesStore(
        private var selectedModelId: String? = null
    ) : AgentPreferencesStore {
        override fun getSelectedModelId(): String? = selectedModelId

        override fun setSelectedModelId(modelId: String) {
            selectedModelId = modelId
        }

        override fun clear() {
            selectedModelId = null
        }
    }

    private class InMemoryAgentConversationRepository : AgentConversationRepository {
        private data class StoredMessage(
            val sortOrder: Long,
            val message: AgentMessage
        )

        private val conversations = linkedMapOf<String, AgentConversationSummary>()
        private val messagesByConversation = linkedMapOf<String, MutableList<StoredMessage>>()
        private val _clearVersion = MutableStateFlow(0L)
        override val clearVersion: StateFlow<Long> = _clearVersion.asStateFlow()

        val getMessagesCalls = mutableListOf<String>()
        val saveMessageCalls = mutableListOf<AgentMessage>()
        val deletedMessageIds = mutableListOf<String>()

        fun seedConversation(
            id: String,
            title: String,
            createdAt: Long,
            updatedAt: Long,
            messages: List<AgentMessage>
        ) {
            conversations[id] = AgentConversationSummary(
                id = id,
                title = title,
                createdAt = createdAt,
                updatedAt = updatedAt
            )
            messagesByConversation[id] = messages.mapIndexed { index, message ->
                StoredMessage(sortOrder = index + 1L, message = message)
            }.toMutableList()
        }

        fun snapshotConversationIds(): List<String> {
            return conversations.values
                .sortedWith(compareByDescending<AgentConversationSummary> { it.updatedAt }.thenByDescending { it.createdAt })
                .map { it.id }
        }

        fun snapshotMessages(conversationId: String): List<AgentMessage> {
            return messagesByConversation[conversationId]
                .orEmpty()
                .sortedWith(compareBy<StoredMessage> { it.sortOrder }.thenBy { it.message.createdAt })
                .map { it.message }
        }

        override suspend fun recoverStaleMessages() {
            messagesByConversation.values.forEach { list ->
                list.removeAll {
                    it.message.status == AgentMessageStatus.Sending && it.message.content.isBlank()
                }
                for (i in list.indices) {
                    val item = list[i]
                    if (item.message.status == AgentMessageStatus.Sending) {
                        list[i] = item.copy(message = item.message.copy(status = AgentMessageStatus.Failed))
                    }
                }
            }
        }

        override suspend fun getConversations(): List<AgentConversationSummary> {
            return conversations.values
                .sortedWith(compareByDescending<AgentConversationSummary> { it.updatedAt }.thenByDescending { it.createdAt })
        }

        override suspend fun getMessages(conversationId: String): List<AgentMessage> {
            getMessagesCalls.add(conversationId)
            return snapshotMessages(conversationId)
        }

        override suspend fun saveMessage(
            conversationId: String,
            conversationTitle: String,
            conversationUpdatedAt: Long,
            message: AgentMessage,
            expectedClearVersion: Long?
        ) {
            if (expectedClearVersion != null && _clearVersion.value != expectedClearVersion) {
                return
            }
            saveMessageCalls.add(message)
            val existingConversation = conversations[conversationId]
            conversations[conversationId] = AgentConversationSummary(
                id = conversationId,
                title = conversationTitle,
                createdAt = existingConversation?.createdAt ?: conversationUpdatedAt,
                updatedAt = conversationUpdatedAt
            )
            val list = messagesByConversation.getOrPut(conversationId) { mutableListOf() }
            val existingIndex = list.indexOfFirst { it.message.id == message.id }
            if (existingIndex >= 0) {
                val existing = list[existingIndex]
                list[existingIndex] = existing.copy(
                    message = message.copy(createdAt = existing.message.createdAt)
                )
            } else {
                val nextOrder = (list.maxOfOrNull { it.sortOrder } ?: 0L) + 1L
                list.add(StoredMessage(sortOrder = nextOrder, message = message))
            }
        }

        override suspend fun deleteMessage(
            conversationId: String,
            messageId: String,
            conversationTitle: String,
            conversationUpdatedAt: Long,
            expectedClearVersion: Long?
        ) {
            if (expectedClearVersion != null && _clearVersion.value != expectedClearVersion) {
                return
            }
            deletedMessageIds.add(messageId)
            messagesByConversation[conversationId]?.removeAll { it.message.id == messageId }
            val existing = conversations[conversationId]
            if (existing != null) {
                conversations[conversationId] = existing.copy(
                    title = conversationTitle,
                    updatedAt = conversationUpdatedAt
                )
            }
        }

        override suspend fun deleteConversation(conversationId: String) {
            conversations.remove(conversationId)
            messagesByConversation.remove(conversationId)
        }

        override suspend fun clearAll() {
            conversations.clear()
            messagesByConversation.clear()
            _clearVersion.value += 1L
        }
    }

    private fun defaultRemoteModelsResult(
        isAiQualified: Boolean = true
    ): AgentModelsResult.Success = AgentModelsResult.Success(
        isAiQualified = isAiQualified,
        models = listOf(
            AgentRemoteModel(id = "fast", displayName = "Fast"),
            AgentRemoteModel(id = "balanced", displayName = "Balanced"),
            AgentRemoteModel(id = "deep", displayName = "Deep")
        )
    )

    private fun createViewModel(
        llmStreamer: (AgentLlmConfig, List<AgentLlmMessage>) -> kotlinx.coroutines.flow.Flow<AgentLlmStreamEvent> = { _, _ ->
            flowOf(AgentLlmStreamEvent.Completed)
        },
        modelsFetcher: suspend (String, String) -> AgentModelsResult = { _, _ ->
            defaultRemoteModelsResult(isAiQualified = true)
        },
        tokenProvider: () -> String = { "test-jwt-token" },
        baseUrlProvider: () -> String = { "https://www.tang-ping.top" },
        repository: AgentConversationRepository = InMemoryAgentConversationRepository(),
        preferencesStore: AgentPreferencesStore = InMemoryAgentPreferencesStore(),
        clock: () -> Long = { 1000L },
        coroutineScope: CoroutineScope? = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    ): AgentViewModel {
        return AgentViewModel(
            llmStreamer = llmStreamer,
            modelsFetcher = modelsFetcher,
            tokenProvider = tokenProvider,
            baseUrlProvider = baseUrlProvider,
            repository = repository,
            preferencesStore = preferencesStore,
            clock = clock,
            coroutineScope = coroutineScope
        )
    }

    @Test
    fun initialStateHasEmptyMessagesQualifiedStatusAndDefaultModelTiers() = runBlocking {
        val viewModel = createViewModel()
        viewModel.awaitModelsLoad()

        val state = viewModel.uiState.value

        assertEquals("", state.inputText)
        assertFalse(state.isSending)
        assertFalse(state.isThinking)
        assertFalse(state.requiresLogin)
        assertEquals(true, state.isAiQualified)
        assertTrue(state.canSend)
        assertNull(state.errorMessage)
        assertEquals(1, state.conversations.size)
        assertEquals(state.conversations.first().id, state.currentConversationId)
        assertEquals("balanced", state.selectedModel.id)
        assertEquals("Balanced", state.selectedModel.displayName)
        assertTrue(state.messages.isEmpty())
    }

    @Test
    fun defaultModelsExposeServerTierIdsOnly() {
        val models = AgentModel.defaults()

        assertEquals(listOf("fast", "balanced", "deep"), models.map { it.id })
        assertEquals(listOf("Fast", "Balanced", "Deep"), models.map { it.displayName })
    }

    @Test
    fun startupFetchesRemoteModelsAndResolvesSelectedModelFallback() = runBlocking {
        val preferencesStore = InMemoryAgentPreferencesStore(selectedModelId = "deep")
        val viewModel = createViewModel(
            preferencesStore = preferencesStore,
            modelsFetcher = { _, _ ->
                AgentModelsResult.Success(
                    isAiQualified = true,
                    models = listOf(
                        AgentRemoteModel("fast", "Fast Tier", "Everyday tasks"),
                        AgentRemoteModel("balanced", "Balanced Tier", "Writing and analysis")
                    )
                )
            }
        )
        viewModel.awaitModelsLoad()

        val state = viewModel.uiState.value
        assertEquals(listOf("fast", "balanced"), state.availableModels.map { it.id })
        assertEquals("Everyday tasks", state.availableModels.first().description)
        assertEquals("Balanced Tier", state.selectedModel.displayName)
        assertEquals("Writing and analysis", state.selectedModel.description)
        assertEquals("balanced", state.selectedModelId)
    }

    @Test
    fun blankTokenRequiresLoginWithoutCallingServerAndPreservesInputOnSend() = runBlocking {
        var modelsCalled = false
        var chatCalled = false
        val viewModel = createViewModel(
            tokenProvider = { "" },
            modelsFetcher = { _, _ ->
                modelsCalled = true
                defaultRemoteModelsResult()
            },
            llmStreamer = { _, _ ->
                chatCalled = true
                flowOf(AgentLlmStreamEvent.Completed)
            }
        )

        val initial = viewModel.uiState.value
        assertFalse(modelsCalled)
        assertTrue(initial.requiresLogin)
        assertFalse(initial.canSend)
        assertEquals(AgentLlmErrorType.Unauthorized, initial.errorType)
        assertEquals(AgentLlmNetworkHelper.LOGIN_REQUIRED_MESSAGE, initial.errorMessage)

        viewModel.dispatch(AgentAction.InputChanged("Hello"))
        viewModel.dispatch(AgentAction.SendMessage)

        val afterSend = viewModel.uiState.value
        assertFalse(chatCalled)
        assertEquals("Hello", afterSend.inputText)
        assertTrue(afterSend.messages.isEmpty())
    }

    @Test
    fun unqualifiedUserCannotSendUntilRefreshConfirmsQualification() = runBlocking {
        var qualified = false
        var chatCalled = false
        val viewModel = createViewModel(
            modelsFetcher = { _, _ -> defaultRemoteModelsResult(isAiQualified = qualified) },
            llmStreamer = { _, _ ->
                chatCalled = true
                flowOf(
                    AgentLlmStreamEvent.TextDelta("Welcome!"),
                    AgentLlmStreamEvent.Completed
                )
            }
        )
        viewModel.awaitModelsLoad()

        assertEquals(false, viewModel.uiState.value.isAiQualified)
        assertFalse(viewModel.uiState.value.canSend)

        viewModel.dispatch(AgentAction.InputChanged("Can I chat?"))
        viewModel.dispatch(AgentAction.SendMessage)

        assertFalse(chatCalled)
        assertEquals("Can I chat?", viewModel.uiState.value.inputText)
        assertTrue(viewModel.uiState.value.messages.isEmpty())

        qualified = true
        viewModel.dispatch(AgentAction.RefreshModels(force = true))
        viewModel.awaitModelsLoad()

        assertEquals(true, viewModel.uiState.value.isAiQualified)
        assertTrue(viewModel.uiState.value.canSend)
        assertNull(viewModel.uiState.value.errorMessage)

        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()

        assertTrue(chatCalled)
        assertEquals("Welcome!", viewModel.uiState.value.messages[1].content)
    }

    @Test
    fun modelsFetch401SetsRequiresLoginAndNetworkErrorKeepsFallbackModels() = runBlocking {
        val unauthorizedVm = createViewModel(
            modelsFetcher = { _, _ ->
                AgentModelsResult.Failure(
                    message = "invalid or expired token",
                    type = AgentLlmErrorType.Unauthorized
                )
            }
        )
        unauthorizedVm.awaitModelsLoad()

        assertTrue(unauthorizedVm.uiState.value.requiresLogin)
        assertFalse(unauthorizedVm.uiState.value.canSend)
        assertEquals(AgentLlmErrorType.Unauthorized, unauthorizedVm.uiState.value.errorType)
        assertEquals(AgentLlmNetworkHelper.SESSION_EXPIRED_MESSAGE, unauthorizedVm.uiState.value.errorMessage)

        val offlineVm = createViewModel(
            modelsFetcher = { _, _ ->
                AgentModelsResult.Failure(
                    message = "LLM request failed.",
                    type = AgentLlmErrorType.Network
                )
            }
        )
        offlineVm.awaitModelsLoad()

        assertFalse(offlineVm.uiState.value.requiresLogin)
        assertNull(offlineVm.uiState.value.isAiQualified)
        assertTrue(offlineVm.uiState.value.canSend)
        assertEquals(listOf("fast", "balanced", "deep"), offlineVm.uiState.value.availableModels.map { it.id })
    }

    @Test
    fun refreshModelsSkipsWhenUnchangedAndRefetchesWhenServerUrlChanges() = runBlocking {
        var currentBaseUrl = "https://www.tang-ping.top"
        val fetchedUrls = mutableListOf<String>()
        val viewModel = createViewModel(
            baseUrlProvider = { currentBaseUrl },
            modelsFetcher = { _, url ->
                fetchedUrls.add(url)
                defaultRemoteModelsResult(isAiQualified = true)
            }
        )
        viewModel.awaitModelsLoad()
        assertEquals(listOf("https://www.tang-ping.top"), fetchedUrls)

        viewModel.dispatch(AgentAction.RefreshModels(force = false))
        viewModel.awaitModelsLoad()
        assertEquals(listOf("https://www.tang-ping.top"), fetchedUrls)

        currentBaseUrl = "http://localhost:2096"
        viewModel.dispatch(AgentAction.RefreshModels(force = false))
        viewModel.awaitModelsLoad()
        assertEquals(listOf("https://www.tang-ping.top", "http://localhost:2096"), fetchedUrls)
    }

    @Test
    fun inputChangedUpdatesInputText() {
        val viewModel = createViewModel()

        viewModel.dispatch(AgentAction.InputChanged("Plan my day"))

        assertEquals("Plan my day", viewModel.uiState.value.inputText)
    }

    @Test
    fun sendMessageIgnoresBlankInput() {
        val repository = InMemoryAgentConversationRepository()
        val viewModel = createViewModel(repository = repository)

        viewModel.dispatch(AgentAction.InputChanged("   "))
        viewModel.dispatch(AgentAction.SendMessage)

        val state = viewModel.uiState.value
        assertEquals("   ", state.inputText)
        assertTrue(state.messages.isEmpty())
        assertTrue(repository.snapshotConversationIds().isEmpty())
    }

    @Test
    fun sendMessageStreamsUserAndAssistantMessages() = runBlocking {
        val repository = InMemoryAgentConversationRepository()
        val viewModel = createViewModel(
            repository = repository,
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

        val persistedMessages = repository.snapshotMessages(state.currentConversationId)
        assertEquals(2, persistedMessages.size)
        assertEquals("Plan my day", persistedMessages[0].content)
        assertEquals("Here is the plan.", persistedMessages[1].content)
        assertEquals(AgentMessageStatus.Sent, persistedMessages[1].status)
    }

    @Test
    fun sendMessageShowsThinkingStateUntilFirstVisibleDeltaAndAppendsIncrementally() = runBlocking {
        val streamChannel = Channel<AgentLlmStreamEvent>(Channel.UNLIMITED)
        val viewModel = createViewModel(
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
    fun sendMessagePassesSelectedTierModelJwtAndBaseUrlToServerStreamer() = runBlocking {
        var capturedConfig: AgentLlmConfig? = null
        var capturedMessages: List<AgentLlmMessage> = emptyList()
        val viewModel = createViewModel(
            tokenProvider = { "jwt-xyz" },
            baseUrlProvider = { "http://localhost:2096" },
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

        assertEquals("deep", capturedConfig?.modelId)
        assertEquals("jwt-xyz", capturedConfig?.token)
        assertEquals("http://localhost:2096", capturedConfig?.baseUrl)
        assertEquals(1, capturedMessages.size)
        assertEquals(AgentLlmRole.User, capturedMessages.first().role)
        assertEquals("Think deeply", capturedMessages.first().content)
    }

    @Test
    fun sendFailureMaps401And403And413And429And503ToStructuredState() = runBlocking {
        val unauthorizedVm = createViewModel(
            llmStreamer = { _, _ ->
                flowOf(AgentLlmStreamEvent.Failure("invalid or expired token", AgentLlmErrorType.Unauthorized))
            }
        )
        unauthorizedVm.dispatch(AgentAction.InputChanged("Hello"))
        unauthorizedVm.dispatch(AgentAction.SendMessage)
        unauthorizedVm.awaitPendingSend()
        assertTrue(unauthorizedVm.uiState.value.requiresLogin)
        assertEquals(AgentLlmErrorType.Unauthorized, unauthorizedVm.uiState.value.errorType)
        assertEquals(AgentLlmNetworkHelper.SESSION_EXPIRED_MESSAGE, unauthorizedVm.uiState.value.errorMessage)

        val unqualifiedVm = createViewModel(
            llmStreamer = { _, _ ->
                flowOf(AgentLlmStreamEvent.Failure("user not qualified to use ai function", AgentLlmErrorType.NotQualified))
            }
        )
        unqualifiedVm.dispatch(AgentAction.InputChanged("Hello"))
        unqualifiedVm.dispatch(AgentAction.SendMessage)
        unqualifiedVm.awaitPendingSend()
        assertEquals(false, unqualifiedVm.uiState.value.isAiQualified)
        assertEquals(AgentLlmErrorType.NotQualified, unqualifiedVm.uiState.value.errorType)
        assertEquals(AgentLlmNetworkHelper.NOT_QUALIFIED_MESSAGE, unqualifiedVm.uiState.value.errorMessage)

        val tooLargeVm = createViewModel(
            llmStreamer = { _, _ ->
                flowOf(AgentLlmStreamEvent.Failure("request body exceeds size limit", AgentLlmErrorType.PayloadTooLarge))
            }
        )
        tooLargeVm.dispatch(AgentAction.InputChanged("Hello"))
        tooLargeVm.dispatch(AgentAction.SendMessage)
        tooLargeVm.awaitPendingSend()
        assertEquals(AgentLlmErrorType.PayloadTooLarge, tooLargeVm.uiState.value.errorType)
        assertEquals(AgentLlmNetworkHelper.PAYLOAD_TOO_LARGE_MESSAGE, tooLargeVm.uiState.value.errorMessage)

        val rateLimitedVm = createViewModel(
            llmStreamer = { _, _ ->
                flowOf(AgentLlmStreamEvent.Failure("too many requests, please try again later", AgentLlmErrorType.RateLimited))
            }
        )
        rateLimitedVm.dispatch(AgentAction.InputChanged("Hello"))
        rateLimitedVm.dispatch(AgentAction.SendMessage)
        rateLimitedVm.awaitPendingSend()
        assertEquals(AgentLlmErrorType.RateLimited, rateLimitedVm.uiState.value.errorType)
        assertEquals(AgentLlmNetworkHelper.RATE_LIMITED_MESSAGE, rateLimitedVm.uiState.value.errorMessage)

        val serviceUnavailableVm = createViewModel(
            llmStreamer = { _, _ ->
                flowOf(AgentLlmStreamEvent.Failure("agent llm service is not configured on server", AgentLlmErrorType.ServiceUnavailable))
            }
        )
        serviceUnavailableVm.dispatch(AgentAction.InputChanged("Hello"))
        serviceUnavailableVm.dispatch(AgentAction.SendMessage)
        serviceUnavailableVm.awaitPendingSend()
        assertEquals(AgentLlmErrorType.ServiceUnavailable, serviceUnavailableVm.uiState.value.errorType)
        assertEquals(AgentLlmNetworkHelper.SERVICE_UNAVAILABLE_MESSAGE, serviceUnavailableVm.uiState.value.errorMessage)
    }

    @Test
    fun sendFailureDuringThinkingRemovesPlaceholderAndShowsError() = runBlocking {
        val repository = InMemoryAgentConversationRepository()
        val viewModel = createViewModel(
            repository = repository,
            llmStreamer = { _, _ ->
                flowOf(AgentLlmStreamEvent.Failure("upstream llm request timed out", AgentLlmErrorType.UpstreamError))
            }
        )

        viewModel.dispatch(AgentAction.InputChanged("Hello"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()

        val state = viewModel.uiState.value
        assertFalse(state.isSending)
        assertFalse(state.isThinking)
        assertEquals("upstream llm request timed out", state.errorMessage)
        assertEquals(1, state.messages.size)
        assertEquals(AgentRole.User, state.messages[0].role)
        assertEquals("Hello", state.messages[0].content)

        val persistedMessages = repository.snapshotMessages(state.currentConversationId)
        assertEquals(1, persistedMessages.size)
        assertEquals(AgentRole.User, persistedMessages[0].role)
    }

    @Test
    fun sendFailureAfterPartialDeltasKeepsPartialAssistantMessageAsFailed() = runBlocking {
        val repository = InMemoryAgentConversationRepository()
        val viewModel = createViewModel(
            repository = repository,
            llmStreamer = { _, _ ->
                flowOf(
                    AgentLlmStreamEvent.TextDelta("Partial response"),
                    AgentLlmStreamEvent.Failure("Connection lost.", AgentLlmErrorType.Network)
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

        val persistedMessages = repository.snapshotMessages(state.currentConversationId)
        assertEquals(2, persistedMessages.size)
        assertEquals("Partial response", persistedMessages[1].content)
        assertEquals(AgentMessageStatus.Failed, persistedMessages[1].status)
    }

    @Test
    fun switchingConversationDuringStreamKeepsDeltasInOriginConversation() = runBlocking {
        val streamChannel = Channel<AgentLlmStreamEvent>(Channel.UNLIMITED)
        val repository = InMemoryAgentConversationRepository()
        val viewModel = createViewModel(
            repository = repository,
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

        val persisted = repository.snapshotMessages(firstConversationId)
        assertEquals(2, persisted.size)
        assertEquals("First answer", persisted[1].content)
        assertEquals(AgentMessageStatus.Sent, persisted[1].status)
    }

    @Test
    fun dismissErrorClearsErrorMessage() = runBlocking {
        val viewModel = createViewModel(
            llmStreamer = { _, _ ->
                flowOf(AgentLlmStreamEvent.Failure("Upstream error", AgentLlmErrorType.UpstreamError))
            }
        )

        viewModel.dispatch(AgentAction.InputChanged("Hello"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()
        viewModel.dispatch(AgentAction.DismissError)

        assertNull(viewModel.uiState.value.errorMessage)
        assertNull(viewModel.uiState.value.errorType)
    }

    @Test
    fun createConversationAddsConversationAndSwitchesToItWithoutPersistingEmptyDraft() {
        val repository = InMemoryAgentConversationRepository()
        val viewModel = createViewModel(repository = repository)
        val initialConversationId = viewModel.uiState.value.currentConversationId

        viewModel.dispatch(AgentAction.CreateConversation)

        val state = viewModel.uiState.value
        assertEquals(2, state.conversations.size)
        assertFalse(state.currentConversationId == initialConversationId)
        assertTrue(state.messages.isEmpty())
        assertTrue(repository.snapshotConversationIds().isEmpty())
    }

    @Test
    fun openConversationSwitchesCurrentMessages() = runBlocking {
        val viewModel = createViewModel(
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
    fun deletionNotifiesDrawerOnlyAfterStorageAndStateAreUpdated() = runBlocking {
        val store = InMemoryAgentConversationRepository()
        val gate = CompletableDeferred<Unit>()
        val repository = object : AgentConversationRepository by store {
            override suspend fun deleteConversation(conversationId: String) {
                gate.await()
                store.deleteConversation(conversationId)
            }
        }
        store.seedConversation("chat", "Chat", 1L, 1L, emptyList())
        val viewModel = createViewModel(repository = repository)
        val notifications = mutableListOf<String>()
        val listener = launch(Dispatchers.Unconfined) {
            viewModel.conversationDeleted.collect { notifications.add(viewModel.uiState.value.currentConversationId) }
        }
        viewModel.dispatch(AgentAction.DeleteConversation("chat"))
        assertTrue(notifications.isEmpty())

        gate.complete(Unit)
        listener.cancel()
        assertTrue(store.snapshotConversationIds().isEmpty())
        assertNotEquals("chat", notifications.single())
        assertEquals(viewModel.uiState.value.currentConversationId, notifications.single())
    }

    @Test
    fun deletingCurrentChatLoadsNextChatAndDeletingLastChatCreatesEmptyDraft() = runBlocking {
        val repository = InMemoryAgentConversationRepository()
        val older = AgentMessage("m1", AgentRole.User, "First", 1L, AgentMessageStatus.Sent)
        repository.seedConversation("first", "First", 1L, 1L, listOf(older))
        repository.seedConversation("second", "Second", 2L, 2L, listOf(older.copy(id = "m2", content = "Second")))
        val viewModel = createViewModel(repository = repository)
        viewModel.dispatch(AgentAction.SelectModel("deep"))
        viewModel.dispatch(AgentAction.InputChanged("Unsent"))

        viewModel.dispatch(AgentAction.DeleteConversation("second"))
        viewModel.awaitConversationLoad()

        val remaining = viewModel.uiState.value
        assertEquals(listOf("first"), remaining.conversations.map { it.id })
        assertEquals("first", remaining.currentConversationId)
        assertEquals(listOf(older), remaining.messages)
        assertEquals("", remaining.inputText)
        assertEquals(listOf("first"), repository.snapshotConversationIds())
        assertTrue(repository.snapshotMessages("second").isEmpty())

        viewModel.dispatch(AgentAction.DeleteConversation("first"))

        val empty = viewModel.uiState.value
        assertEquals(empty.conversations.single().id, empty.currentConversationId)
        assertNotEquals("first", empty.currentConversationId)
        assertTrue(empty.messages.isEmpty())
        assertEquals("deep", empty.selectedModelId)
        assertTrue(empty.canSend)
        assertTrue(repository.snapshotConversationIds().isEmpty())
    }

    @Test
    fun deletingChatWithBackgroundReplyStopsItAndPreservesCurrentInput() = runBlocking {
        val repository = InMemoryAgentConversationRepository()
        val stream = Channel<AgentLlmStreamEvent>(Channel.UNLIMITED)
        val viewModel = createViewModel(repository = repository, llmStreamer = { _, _ -> stream.receiveAsFlow() })
        val sendingId = viewModel.uiState.value.currentConversationId
        viewModel.dispatch(AgentAction.InputChanged("Question"))
        viewModel.dispatch(AgentAction.SendMessage)
        stream.send(AgentLlmStreamEvent.TextDelta("Partial"))
        viewModel.dispatch(AgentAction.CreateConversation)
        val draftId = viewModel.uiState.value.currentConversationId
        viewModel.dispatch(AgentAction.InputChanged("Keep this"))

        viewModel.dispatch(AgentAction.DeleteConversation(sendingId))
        stream.send(AgentLlmStreamEvent.Completed)
        stream.close()
        viewModel.awaitPendingSend()

        val state = viewModel.uiState.value
        assertEquals(draftId, state.conversations.single().id)
        assertEquals(draftId, state.currentConversationId)
        assertEquals("Keep this", state.inputText)
        assertTrue(state.canSend)
        assertTrue(repository.snapshotConversationIds().isEmpty())
    }

    @Test
    fun deletingAnotherChatDoesNotInterruptCurrentReply() = runBlocking {
        val stream = Channel<AgentLlmStreamEvent>(Channel.UNLIMITED)
        val viewModel = createViewModel(llmStreamer = { _, _ -> stream.receiveAsFlow() })
        val otherId = viewModel.uiState.value.currentConversationId
        viewModel.dispatch(AgentAction.CreateConversation)
        viewModel.dispatch(AgentAction.InputChanged("Question"))
        viewModel.dispatch(AgentAction.SendMessage)

        viewModel.dispatch(AgentAction.DeleteConversation(otherId))
        assertTrue(viewModel.uiState.value.isSending)
        stream.send(AgentLlmStreamEvent.TextDelta("Answer"))
        stream.send(AgentLlmStreamEvent.Completed)
        stream.close()
        viewModel.awaitPendingSend()

        assertEquals("Answer", viewModel.uiState.value.messages.last().content)
        assertTrue(viewModel.uiState.value.canSend)
    }

    @Test
    fun failedDeletionKeepsChatAndReleasesCancelledReply() = runBlocking {
        val repository = object : AgentConversationRepository by InMemoryAgentConversationRepository() {
            override suspend fun deleteConversation(conversationId: String) {
                error("Delete failed")
            }
        }
        val stream = Channel<AgentLlmStreamEvent>(Channel.UNLIMITED)
        val viewModel = createViewModel(repository = repository, llmStreamer = { _, _ -> stream.receiveAsFlow() })
        val id = viewModel.uiState.value.currentConversationId
        viewModel.dispatch(AgentAction.InputChanged("Question"))
        viewModel.dispatch(AgentAction.SendMessage)

        var notified = false
        val listener = launch(Dispatchers.Unconfined) {
            viewModel.conversationDeleted.collect { notified = true }
        }
        // The platform logger calls android.util.Log, which is unavailable in local JVM tests.
        val loggingEnabled = KmLogging.isLoggingError
        try {
            KmLogging.isLoggingError = false
            viewModel.dispatch(AgentAction.DeleteConversation(id))
            stream.close()
            viewModel.awaitPendingSend()
        } finally {
            KmLogging.isLoggingError = loggingEnabled
            listener.cancel()
        }

        val state = viewModel.uiState.value
        assertFalse(notified)
        assertEquals(id, state.currentConversationId)
        assertEquals("Question", state.messages.single().content)
        assertTrue(state.canSend)
        assertFalse(state.errorMessage.isNullOrBlank())
    }

    @Test
    fun selectModelUpdatesAndPersistsSelectedModel() {
        val preferencesStore = InMemoryAgentPreferencesStore()
        val viewModel = createViewModel(preferencesStore = preferencesStore)

        viewModel.dispatch(AgentAction.SelectModel("deep"))

        val state = viewModel.uiState.value
        assertEquals("deep", state.selectedModel.id)
        assertEquals("Deep", state.selectedModel.displayName)
        assertEquals("deep", preferencesStore.getSelectedModelId())

        val recreated = createViewModel(preferencesStore = preferencesStore)
        assertEquals("deep", recreated.uiState.value.selectedModel.id)
    }

    @Test
    fun firstUserMessageBecomesConversationTitle() = runBlocking {
        val viewModel = createViewModel(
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

    @Test
    fun startupRestoresMostRecentConversationAndLazyLoadsOlderConversations() = runBlocking {
        val repository = InMemoryAgentConversationRepository()
        repository.seedConversation(
            id = "conv-old",
            title = "Old Topic",
            createdAt = 100L,
            updatedAt = 200L,
            messages = listOf(
                AgentMessage("m-old-1", AgentRole.User, "Old question", 100L, AgentMessageStatus.Sent),
                AgentMessage("m-old-2", AgentRole.Assistant, "Old answer", 200L, AgentMessageStatus.Sent)
            )
        )
        repository.seedConversation(
            id = "conv-recent",
            title = "Recent Topic",
            createdAt = 300L,
            updatedAt = 500L,
            messages = listOf(
                AgentMessage("m-rec-1", AgentRole.User, "Recent question", 300L, AgentMessageStatus.Sent),
                AgentMessage("m-rec-2", AgentRole.Assistant, "Recent answer", 500L, AgentMessageStatus.Sent)
            )
        )

        val viewModel = createViewModel(repository = repository)
        viewModel.awaitInitialLoad()

        val state = viewModel.uiState.value
        assertEquals("conv-recent", state.currentConversationId)
        assertEquals(listOf("conv-recent", "conv-old"), state.conversations.map { it.id })
        assertEquals(2, state.messages.size)
        assertEquals("Recent answer", state.messages[1].content)
        assertEquals(listOf("conv-recent"), repository.getMessagesCalls)

        viewModel.dispatch(AgentAction.OpenConversation("conv-old"))
        viewModel.awaitConversationLoad()

        val switchedState = viewModel.uiState.value
        assertEquals("conv-old", switchedState.currentConversationId)
        assertEquals(2, switchedState.messages.size)
        assertEquals("Old question", switchedState.messages[0].content)
        assertEquals("Old answer", switchedState.messages[1].content)
        assertEquals(listOf("conv-recent", "conv-old"), repository.getMessagesCalls)

        viewModel.dispatch(AgentAction.OpenConversation("conv-recent"))
        viewModel.dispatch(AgentAction.OpenConversation("conv-old"))
        assertEquals(listOf("conv-recent", "conv-old"), repository.getMessagesCalls)
    }

    @Test
    fun startupRecoversStaleSendingMessagesFromPreviousCrash() = runBlocking {
        val repository = InMemoryAgentConversationRepository()
        repository.seedConversation(
            id = "conv-crash",
            title = "Interrupted Chat",
            createdAt = 100L,
            updatedAt = 200L,
            messages = listOf(
                AgentMessage("m1", AgentRole.User, "Tell me a story", 100L, AgentMessageStatus.Sent),
                AgentMessage("m2", AgentRole.Assistant, "Once upon a time...", 150L, AgentMessageStatus.Sending),
                AgentMessage("m3", AgentRole.Assistant, "   ", 160L, AgentMessageStatus.Sending)
            )
        )

        val viewModel = createViewModel(repository = repository)
        viewModel.awaitInitialLoad()

        val state = viewModel.uiState.value
        assertFalse(state.isThinking)
        assertEquals(2, state.messages.size)
        assertEquals("Tell me a story", state.messages[0].content)
        assertEquals(AgentMessageStatus.Sent, state.messages[0].status)
        assertEquals("Once upon a time...", state.messages[1].content)
        assertEquals(AgentMessageStatus.Failed, state.messages[1].status)
    }

    @Test
    fun streamingThrottlesDraftPersistenceAndFinalizesOnCompletion() = runBlocking {
        var now = 1000L
        val streamChannel = Channel<AgentLlmStreamEvent>(Channel.UNLIMITED)
        val repository = InMemoryAgentConversationRepository()
        val viewModel = createViewModel(
            repository = repository,
            clock = { now },
            llmStreamer = { _, _ -> streamChannel.receiveAsFlow() }
        )

        viewModel.dispatch(AgentAction.InputChanged("Write code"))
        viewModel.dispatch(AgentAction.SendMessage)

        assertEquals(1, repository.saveMessageCalls.size)
        assertEquals(AgentRole.User, repository.saveMessageCalls.first().role)

        now += 500L
        streamChannel.send(AgentLlmStreamEvent.TextDelta("fun main() {"))
        assertEquals(1, repository.saveMessageCalls.size)

        now += STREAM_DRAFT_PERSIST_INTERVAL_MS
        streamChannel.send(AgentLlmStreamEvent.TextDelta(" println(1) }"))
        assertEquals(2, repository.saveMessageCalls.size)
        assertEquals(AgentMessageStatus.Sending, repository.saveMessageCalls.last().status)
        assertEquals("fun main() { println(1) }", repository.saveMessageCalls.last().content)

        now += 200L
        streamChannel.send(AgentLlmStreamEvent.Completed)
        streamChannel.close()
        viewModel.awaitPendingSend()

        assertEquals(3, repository.saveMessageCalls.size)
        assertEquals(AgentMessageStatus.Sent, repository.saveMessageCalls.last().status)
    }

    @Test
    fun restartPreservesMessageOrderWhenCreatedInSameMillisecondAndAvoidsIdCollision() = runBlocking {
        val repository = InMemoryAgentConversationRepository()
        val preferencesStore = InMemoryAgentPreferencesStore()
        val fixedClock = { 5000L }

        val firstSession = createViewModel(
            repository = repository,
            preferencesStore = preferencesStore,
            clock = fixedClock,
            llmStreamer = { _, _ ->
                flowOf(
                    AgentLlmStreamEvent.TextDelta("First reply"),
                    AgentLlmStreamEvent.Completed
                )
            }
        )
        firstSession.dispatch(AgentAction.InputChanged("First prompt"))
        firstSession.dispatch(AgentAction.SendMessage)
        firstSession.awaitPendingSend()

        val firstConvId = firstSession.uiState.value.currentConversationId
        val firstMessageIds = firstSession.uiState.value.messages.map { it.id }.toSet()

        val secondSession = createViewModel(
            repository = repository,
            preferencesStore = preferencesStore,
            clock = fixedClock,
            llmStreamer = { _, _ ->
                flowOf(
                    AgentLlmStreamEvent.TextDelta("Second reply"),
                    AgentLlmStreamEvent.Completed
                )
            }
        )
        secondSession.awaitInitialLoad()

        val restored = secondSession.uiState.value
        assertEquals(firstConvId, restored.currentConversationId)
        assertEquals(2, restored.messages.size)
        assertEquals(AgentRole.User, restored.messages[0].role)
        assertEquals("First prompt", restored.messages[0].content)
        assertEquals(AgentRole.Assistant, restored.messages[1].role)
        assertEquals("First reply", restored.messages[1].content)

        secondSession.dispatch(AgentAction.InputChanged("Second prompt"))
        secondSession.dispatch(AgentAction.SendMessage)
        secondSession.awaitPendingSend()

        val afterSecondTurn = secondSession.uiState.value.messages
        assertEquals(4, afterSecondTurn.size)
        assertEquals(4, afterSecondTurn.map { it.id }.toSet().size)
        assertFalse(afterSecondTurn[2].id in firstMessageIds)
        assertFalse(afterSecondTurn[3].id in firstMessageIds)

        secondSession.dispatch(AgentAction.CreateConversation)
        assertNotEquals(firstConvId, secondSession.uiState.value.currentConversationId)
    }

    @Test
    fun streamWithoutTerminalEventFinalizesOnlyVisibleReplies() = runBlocking {
        val repository = InMemoryAgentConversationRepository()
        val viewModel = createViewModel(
            repository = repository,
            llmStreamer = { _, messages ->
                val text = if (messages.last().content == "first") "answer" else "  "
                flowOf(AgentLlmStreamEvent.TextDelta(text))
            }
        )

        viewModel.dispatch(AgentAction.InputChanged("first"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()
        val first = viewModel.uiState.value
        assertFalse(first.isSending)
        assertEquals(AgentMessageStatus.Sent, first.messages.last().status)
        assertEquals("answer", first.messages.last().content)
        assertEquals(first.messages, repository.snapshotMessages(first.currentConversationId))

        viewModel.dispatch(AgentAction.InputChanged("second"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()
        val second = viewModel.uiState.value
        assertFalse(second.isSending)
        assertEquals(AgentLlmErrorType.Unknown, second.errorType)
        assertEquals(listOf("first", "answer", "second"), second.messages.map { it.content })
        assertEquals(second.messages, repository.snapshotMessages(second.currentConversationId))
    }

    @Test
    fun repositoryClearDuringRestoreDiscardsPendingHistory() = runBlocking {
        val store = InMemoryAgentConversationRepository()
        val gate = CompletableDeferred<Unit>()
        val repository = object : AgentConversationRepository by store {
            override suspend fun getMessages(conversationId: String): List<AgentMessage> {
                val messages = store.getMessages(conversationId)
                gate.await()
                return messages
            }
        }
        store.seedConversation(
            "old", "Old topic", 1L, 2L,
            listOf(AgentMessage("user", AgentRole.User, "old question", 1L, AgentMessageStatus.Sent))
        )
        val viewModel = createViewModel(repository = repository)
        assertEquals(listOf("old"), store.getMessagesCalls)

        repository.clearAll()
        val cleared = viewModel.uiState.value
        gate.complete(Unit)
        viewModel.awaitInitialLoad()

        assertEquals(cleared, viewModel.uiState.value)
        assertTrue(cleared.messages.isEmpty())
        assertNotEquals("old", cleared.currentConversationId)
    }

    @Test
    fun repositoryClearResetsActiveViewModelAndRemovesPersistedHistory() = runBlocking {
        val repository = InMemoryAgentConversationRepository()
        val preferencesStore = InMemoryAgentPreferencesStore()
        val viewModel = createViewModel(
            repository = repository,
            preferencesStore = preferencesStore,
            llmStreamer = { _, _ ->
                flowOf(
                    AgentLlmStreamEvent.TextDelta("Secret answer"),
                    AgentLlmStreamEvent.Completed
                )
            }
        )

        viewModel.dispatch(AgentAction.SelectModel("deep"))
        viewModel.dispatch(AgentAction.InputChanged("Secret question"))
        viewModel.dispatch(AgentAction.SendMessage)
        viewModel.awaitPendingSend()
        assertEquals(1, repository.snapshotConversationIds().size)

        preferencesStore.clear()
        repository.clearAll()

        val resetState = viewModel.uiState.value
        assertTrue(resetState.messages.isEmpty())
        assertEquals(1, resetState.conversations.size)
        assertEquals("balanced", resetState.selectedModel.id)
        assertTrue(repository.snapshotConversationIds().isEmpty())

        val postLogoutViewModel = createViewModel(
            repository = repository,
            preferencesStore = preferencesStore
        )
        postLogoutViewModel.awaitInitialLoad()
        assertTrue(postLogoutViewModel.uiState.value.messages.isEmpty())
        assertEquals(1, postLogoutViewModel.uiState.value.conversations.size)
        assertEquals("balanced", postLogoutViewModel.uiState.value.selectedModel.id)
    }
}
