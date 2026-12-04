package ui.fragment

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import helper.AgentLlmConfig
import helper.AgentLlmMessage
import helper.AgentLlmNetworkHelper
import helper.AgentLlmProtocol
import helper.AgentLlmRole
import helper.AgentLlmStreamEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logger
import repository.AgentConversationRepository
import repository.AgentPersistence
import repository.AgentPreferencesStore
import util.TimeUtil
import kotlin.random.Random

data class AgentState(
    val conversations: List<AgentConversation> = listOf(AgentConversation.initial()),
    val currentConversationId: String = DEFAULT_AGENT_CONVERSATION_ID,
    val availableModels: List<AgentModel> = AgentModel.defaults(),
    val selectedModelId: String = DEFAULT_AGENT_MODEL_ID,
    val messages: List<AgentMessage> = AgentConversation.initial().messages,
    val inputText: String = "",
    val isSending: Boolean = false,
    val errorMessage: String? = null
) {
    val selectedModel: AgentModel
        get() = availableModels.firstOrNull { it.id == selectedModelId } ?: availableModels.first()

    val isThinking: Boolean
        get() = messages.any { it.isThinkingPlaceholder }
}

data class AgentConversation(
    val id: String,
    val title: String,
    val messages: List<AgentMessage>,
    val updatedAt: Long
) {
    companion object {
        fun initial(id: String = DEFAULT_AGENT_CONVERSATION_ID): AgentConversation {
            return AgentConversation(
                id = id,
                title = DEFAULT_AGENT_CONVERSATION_TITLE,
                messages = emptyList(),
                updatedAt = 0L
            )
        }
    }
}

data class AgentModel(
    val id: String,
    val displayName: String,
    val llmModelId: String
) {
    companion object {
        fun defaults(): List<AgentModel> {
            return listOf(
                AgentModel(id = "fast", displayName = "Fast", llmModelId = "claude-haiku-5-5"),
                AgentModel(
                    id = DEFAULT_AGENT_MODEL_ID,
                    displayName = "Balanced",
                    llmModelId = "claude-sonnet-5-5"
                ),
                AgentModel(id = "deep", displayName = "Deep", llmModelId = "claude-opus-5-5")
            )
        }
    }
}

data class AgentMessage(
    val id: String,
    val role: AgentRole,
    val content: String,
    val createdAt: Long,
    val status: AgentMessageStatus
) {
    val isThinkingPlaceholder: Boolean
        get() = role == AgentRole.Assistant &&
            status == AgentMessageStatus.Sending &&
            content.isBlank()
}

enum class AgentRole {
    User,
    Assistant,
    System
}

enum class AgentMessageStatus {
    Sending,
    Sent,
    Failed
}

sealed interface AgentAction {
    data class InputChanged(val text: String) : AgentAction
    data object SendMessage : AgentAction
    data class RetryMessage(val messageId: String) : AgentAction
    data object DismissError : AgentAction
    data object CreateConversation : AgentAction
    data class OpenConversation(val conversationId: String) : AgentAction
    data class SelectModel(val modelId: String) : AgentAction
}

private data class MessagePersistenceSnapshot(
    val conversationId: String,
    val conversationTitle: String,
    val updatedAt: Long,
    val message: AgentMessage?
)

class AgentViewModel(
    private val llmStreamer: (
        AgentLlmConfig,
        List<AgentLlmMessage>
    ) -> Flow<AgentLlmStreamEvent> = AgentLlmNetworkHelper::streamChatCompletion,
    private val repository: AgentConversationRepository = AgentPersistence.repository,
    private val preferencesStore: AgentPreferencesStore = AgentPersistence.preferencesStore,
    private val clock: () -> Long = TimeUtil::currentTimeMillis,
    private val coroutineScope: CoroutineScope? = null
) : ViewModel() {

    private val activeScope: CoroutineScope
        get() = coroutineScope ?: viewModelScope

    private var nextMessageId = 1L
    private var nextConversationId = 1L
    private var pendingSendJob: Job? = null
    private var initialLoadJob: Job? = null
    private var loadConversationJob: Job? = null
    private var hasUserMutatedConversations = false
    private val loadedConversationIds = mutableSetOf<String>()

    private val _uiState = MutableStateFlow(AgentState())
    val uiState: StateFlow<AgentState> = _uiState.asStateFlow()

    init {
        val initialConversation = createDraftConversation(updatedAt = 0L)
        loadedConversationIds.add(initialConversation.id)
        _uiState.value = AgentState(
            conversations = listOf(initialConversation),
            currentConversationId = initialConversation.id,
            selectedModelId = loadSavedModelId(),
            messages = emptyList()
        )
        observeRepositoryClear()
        loadInitialData()
    }

    internal suspend fun awaitPendingSend() {
        pendingSendJob?.join()
    }

    internal suspend fun awaitInitialLoad() {
        initialLoadJob?.join()
    }

    internal suspend fun awaitConversationLoad() {
        loadConversationJob?.join()
    }

    fun dispatch(action: AgentAction) {
        when (action) {
            is AgentAction.InputChanged -> {
                _uiState.update { it.copy(inputText = action.text) }
            }

            is AgentAction.SendMessage -> {
                sendMessage()
            }

            is AgentAction.RetryMessage -> {
                retryMessage(action.messageId)
            }

            is AgentAction.DismissError -> {
                _uiState.update { it.copy(errorMessage = null) }
            }

            is AgentAction.CreateConversation -> {
                createConversation()
            }

            is AgentAction.OpenConversation -> {
                openConversation(action.conversationId)
            }

            is AgentAction.SelectModel -> {
                selectModel(action.modelId)
            }
        }
    }

    private fun loadSavedModelId(): String {
        val savedModelId = runCatching { preferencesStore.getSelectedModelId() }.getOrNull()
        val availableModels = AgentModel.defaults()
        return if (savedModelId != null && availableModels.any { it.id == savedModelId }) {
            savedModelId
        } else {
            DEFAULT_AGENT_MODEL_ID
        }
    }

    private fun observeRepositoryClear() {
        activeScope.launch {
            var lastSeenVersion = repository.clearVersion.value
            repository.clearVersion.collect { version ->
                if (version != lastSeenVersion) {
                    lastSeenVersion = version
                    resetAfterClear()
                }
            }
        }
    }

    private fun resetAfterClear() {
        pendingSendJob?.cancel()
        pendingSendJob = null
        loadConversationJob?.cancel()
        loadConversationJob = null
        loadedConversationIds.clear()
        hasUserMutatedConversations = false
        val freshConversation = createDraftConversation(updatedAt = 0L)
        loadedConversationIds.add(freshConversation.id)
        _uiState.value = AgentState(
            conversations = listOf(freshConversation),
            currentConversationId = freshConversation.id,
            selectedModelId = DEFAULT_AGENT_MODEL_ID,
            messages = emptyList()
        )
    }

    private fun loadInitialData() {
        initialLoadJob = activeScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                repository.recoverStaleMessages()
                val summaries = repository.getConversations()
                if (summaries.isEmpty()) {
                    return@launch
                }

                val mostRecentId = summaries.first().id
                val mostRecentMessages = repository.getMessages(mostRecentId)
                val restoredConversations = summaries.map { summary ->
                    AgentConversation(
                        id = summary.id,
                        title = summary.title,
                        messages = if (summary.id == mostRecentId) mostRecentMessages else emptyList(),
                        updatedAt = summary.updatedAt
                    )
                }

                loadedConversationIds.add(mostRecentId)
                _uiState.update { current ->
                    if (!hasUserMutatedConversations) {
                        current.copy(
                            conversations = restoredConversations,
                            currentConversationId = mostRecentId,
                            messages = mostRecentMessages
                        )
                    } else {
                        val existingIds = current.conversations.mapTo(mutableSetOf()) { it.id }
                        val merged = (current.conversations + restoredConversations.filterNot { it.id in existingIds })
                            .sortedByDescending { it.updatedAt }
                        current.copy(conversations = merged)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to restore persisted agent conversations" }
            }
        }
    }

    private fun createConversation() {
        hasUserMutatedConversations = true
        val conversation = createDraftConversation(updatedAt = clock())
        loadedConversationIds.add(conversation.id)
        _uiState.update {
            it.copy(
                conversations = listOf(conversation) + it.conversations,
                currentConversationId = conversation.id,
                messages = conversation.messages,
                inputText = "",
                errorMessage = null
            )
        }
    }

    private fun openConversation(conversationId: String) {
        val conversation = _uiState.value.conversations.firstOrNull { it.id == conversationId } ?: return
        hasUserMutatedConversations = true
        val alreadyLoaded = conversationId in loadedConversationIds

        _uiState.update {
            it.copy(
                currentConversationId = conversation.id,
                messages = conversation.messages,
                inputText = "",
                errorMessage = null
            )
        }

        if (alreadyLoaded) {
            return
        }

        loadConversationJob?.cancel()
        loadConversationJob = activeScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val loadedMessages = repository.getMessages(conversationId)
                loadedConversationIds.add(conversationId)
                _uiState.update { current ->
                    val target = current.conversations.firstOrNull { it.id == conversationId }
                        ?: return@update current
                    val mergedMessages = if (target.messages.isEmpty()) {
                        loadedMessages
                    } else {
                        val loadedIds = loadedMessages.mapTo(mutableSetOf()) { it.id }
                        loadedMessages + target.messages.filterNot { it.id in loadedIds }
                    }
                    val updatedConversations = current.conversations.map { item ->
                        if (item.id == conversationId) {
                            item.copy(messages = mergedMessages)
                        } else {
                            item
                        }
                    }
                    current.copy(
                        conversations = updatedConversations,
                        messages = if (current.currentConversationId == conversationId) {
                            mergedMessages
                        } else {
                            current.messages
                        }
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to load messages for conversationId=$conversationId" }
            }
        }
    }

    private fun selectModel(modelId: String) {
        if (_uiState.value.availableModels.none { it.id == modelId }) {
            return
        }
        _uiState.update { it.copy(selectedModelId = modelId) }
        runCatching { preferencesStore.setSelectedModelId(modelId) }
            .onFailure { logger.e(it) { "Failed to persist selected model id=$modelId" } }
    }

    private fun sendMessage() {
        val state = _uiState.value
        if (state.isSending) {
            return
        }

        val prompt = state.inputText.trim()
        if (prompt.isEmpty()) {
            return
        }

        hasUserMutatedConversations = true
        val targetConversationId = state.currentConversationId
        loadedConversationIds.add(targetConversationId)
        val sendClearVersion = repository.clearVersion.value

        val userMessage = createMessage(
            role = AgentRole.User,
            content = prompt,
            status = AgentMessageStatus.Sent
        )
        val llmMessages = (state.messages + userMessage).toLlmMessages()
        val assistantPlaceholder = createMessage(
            role = AgentRole.Assistant,
            content = "",
            status = AgentMessageStatus.Sending
        )

        var userConversationTitle = DEFAULT_AGENT_CONVERSATION_TITLE
        _uiState.update { current ->
            val baseMessages = current.conversations
                .firstOrNull { it.id == targetConversationId }
                ?.messages
                ?: current.messages
            val updatedMessages = baseMessages + userMessage + assistantPlaceholder
            val updatedConversations = current.conversations.updateConversation(
                conversationId = targetConversationId,
                messages = updatedMessages,
                updatedAt = userMessage.createdAt
            )
            userConversationTitle = updatedConversations
                .firstOrNull { it.id == targetConversationId }
                ?.title
                ?: DEFAULT_AGENT_CONVERSATION_TITLE
            current.copy(
                messages = if (current.currentConversationId == targetConversationId) {
                    updatedMessages
                } else {
                    current.messages
                },
                conversations = updatedConversations,
                inputText = "",
                isSending = true,
                errorMessage = null
            )
        }

        val config = AgentLlmConfig(
            protocol = AgentLlmProtocol.Anthropic,
            apiKey = AGENT_LLM_API_KEY,
            baseUrl = AGENT_LLM_BASE_URL,
            model = state.selectedModel.llmModelId
        )

        pendingSendJob = activeScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var terminated = false
            var lastDraftPersistAt = clock()
            var hasPersistedAssistantDraft = false

            persistMessageIfActive(
                expectedClearVersion = sendClearVersion,
                snapshot = MessagePersistenceSnapshot(
                    conversationId = targetConversationId,
                    conversationTitle = userConversationTitle,
                    updatedAt = userMessage.createdAt,
                    message = userMessage
                )
            )

            try {
                llmStreamer(config, llmMessages).collect { event ->
                    when (event) {
                        is AgentLlmStreamEvent.TextDelta -> {
                            if (event.delta.isNotEmpty()) {
                                val deltaSnapshot = appendAssistantDelta(
                                    conversationId = targetConversationId,
                                    messageId = assistantPlaceholder.id,
                                    delta = event.delta
                                )
                                val draftMessage = deltaSnapshot?.message
                                val now = deltaSnapshot?.updatedAt ?: clock()
                                if (
                                    deltaSnapshot != null &&
                                    draftMessage != null &&
                                    draftMessage.content.isNotBlank() &&
                                    now - lastDraftPersistAt >= STREAM_DRAFT_PERSIST_INTERVAL_MS
                                ) {
                                    persistMessageIfActive(
                                        expectedClearVersion = sendClearVersion,
                                        snapshot = deltaSnapshot
                                    )
                                    lastDraftPersistAt = now
                                    hasPersistedAssistantDraft = true
                                }
                            }
                        }

                        AgentLlmStreamEvent.Completed -> {
                            terminated = true
                            val completedSnapshot = completeAssistantMessage(
                                conversationId = targetConversationId,
                                messageId = assistantPlaceholder.id
                            )
                            if (completedSnapshot != null) {
                                persistMessageIfActive(
                                    expectedClearVersion = sendClearVersion,
                                    snapshot = completedSnapshot
                                )
                            }
                        }

                        is AgentLlmStreamEvent.Failure -> {
                            terminated = true
                            val failedSnapshot = failAssistantMessage(
                                conversationId = targetConversationId,
                                messageId = assistantPlaceholder.id,
                                errorMessage = event.message
                            )
                            persistFailureOutcome(
                                expectedClearVersion = sendClearVersion,
                                messageId = assistantPlaceholder.id,
                                snapshot = failedSnapshot,
                                hasPersistedAssistantDraft = hasPersistedAssistantDraft
                            )
                        }
                    }
                }

                if (!terminated) {
                    val targetMessage = _uiState.value.conversations
                        .firstOrNull { it.id == targetConversationId }
                        ?.messages
                        ?.firstOrNull { it.id == assistantPlaceholder.id }

                    if (targetMessage != null && targetMessage.content.isNotBlank()) {
                        val completedSnapshot = completeAssistantMessage(
                            conversationId = targetConversationId,
                            messageId = assistantPlaceholder.id
                        )
                        if (completedSnapshot != null) {
                            persistMessageIfActive(
                                expectedClearVersion = sendClearVersion,
                                snapshot = completedSnapshot
                            )
                        }
                    } else {
                        val failedSnapshot = failAssistantMessage(
                            conversationId = targetConversationId,
                            messageId = assistantPlaceholder.id,
                            errorMessage = null
                        )
                        persistFailureOutcome(
                            expectedClearVersion = sendClearVersion,
                            messageId = assistantPlaceholder.id,
                            snapshot = failedSnapshot,
                            hasPersistedAssistantDraft = hasPersistedAssistantDraft
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val failedSnapshot = failAssistantMessage(
                    conversationId = targetConversationId,
                    messageId = assistantPlaceholder.id,
                    errorMessage = null
                )
                persistFailureOutcome(
                    expectedClearVersion = sendClearVersion,
                    messageId = assistantPlaceholder.id,
                    snapshot = failedSnapshot,
                    hasPersistedAssistantDraft = hasPersistedAssistantDraft
                )
            }
        }
    }

    private suspend fun persistMessageIfActive(
        expectedClearVersion: Long,
        snapshot: MessagePersistenceSnapshot
    ) {
        val message = snapshot.message ?: return
        if (repository.clearVersion.value != expectedClearVersion) {
            return
        }
        try {
            repository.saveMessage(
                conversationId = snapshot.conversationId,
                conversationTitle = snapshot.conversationTitle,
                conversationUpdatedAt = snapshot.updatedAt,
                message = message,
                expectedClearVersion = expectedClearVersion
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.e(e) { "Failed to persist agent message id=${message.id}" }
        }
    }

    private suspend fun persistFailureOutcome(
        expectedClearVersion: Long,
        messageId: String,
        snapshot: MessagePersistenceSnapshot?,
        hasPersistedAssistantDraft: Boolean
    ) {
        if (snapshot == null || repository.clearVersion.value != expectedClearVersion) {
            return
        }
        if (snapshot.message != null) {
            persistMessageIfActive(
                expectedClearVersion = expectedClearVersion,
                snapshot = snapshot
            )
        } else if (hasPersistedAssistantDraft) {
            try {
                repository.deleteMessage(
                    conversationId = snapshot.conversationId,
                    messageId = messageId,
                    conversationTitle = snapshot.conversationTitle,
                    conversationUpdatedAt = snapshot.updatedAt,
                    expectedClearVersion = expectedClearVersion
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to delete blank assistant draft id=$messageId" }
            }
        }
    }

    private fun retryMessage(messageId: String) {
        val failedMessage = _uiState.value.messages.firstOrNull {
            it.id == messageId && it.role == AgentRole.User && it.status == AgentMessageStatus.Failed
        } ?: return

        _uiState.update { it.copy(inputText = failedMessage.content, errorMessage = null) }
        sendMessage()
    }

    private fun createDraftConversation(updatedAt: Long): AgentConversation {
        return AgentConversation(
            id = generateConversationId(),
            title = DEFAULT_AGENT_CONVERSATION_TITLE,
            messages = emptyList(),
            updatedAt = updatedAt
        )
    }

    private fun generateConversationId(): String {
        val timestamp = clock()
        val sequence = nextConversationId++
        val randomSuffix = Random.nextInt(100000, 999999)
        return "agent-conversation-$timestamp-$sequence-$randomSuffix"
    }

    private fun generateMessageId(): String {
        val timestamp = clock()
        val sequence = nextMessageId++
        val randomSuffix = Random.nextInt(100000, 999999)
        return "agent-message-$timestamp-$sequence-$randomSuffix"
    }

    private fun createMessage(
        role: AgentRole,
        content: String,
        status: AgentMessageStatus
    ): AgentMessage {
        return AgentMessage(
            id = generateMessageId(),
            role = role,
            content = content,
            createdAt = clock(),
            status = status
        )
    }

    private fun appendAssistantDelta(
        conversationId: String,
        messageId: String,
        delta: String
    ): MessagePersistenceSnapshot? {
        val now = clock()
        var snapshot: MessagePersistenceSnapshot? = null
        _uiState.update { current ->
            val targetConversation = current.conversations.firstOrNull { it.id == conversationId }
                ?: return@update current
            var updatedMessage: AgentMessage? = null
            val updatedMessages = targetConversation.messages.map { message ->
                if (message.id == messageId) {
                    message.copy(content = message.content + delta).also {
                        updatedMessage = it
                    }
                } else {
                    message
                }
            }
            val updatedConversations = current.conversations.updateConversation(
                conversationId = conversationId,
                messages = updatedMessages,
                updatedAt = now
            )
            val updatedTitle = updatedConversations
                .firstOrNull { it.id == conversationId }
                ?.title
                ?: targetConversation.title
            snapshot = MessagePersistenceSnapshot(
                conversationId = conversationId,
                conversationTitle = updatedTitle,
                updatedAt = now,
                message = updatedMessage
            )
            current.copy(
                messages = if (current.currentConversationId == conversationId) {
                    updatedMessages
                } else {
                    current.messages
                },
                conversations = updatedConversations
            )
        }
        return snapshot
    }

    private fun completeAssistantMessage(
        conversationId: String,
        messageId: String
    ): MessagePersistenceSnapshot? {
        val now = clock()
        var snapshot: MessagePersistenceSnapshot? = null
        _uiState.update { current ->
            val targetConversation = current.conversations.firstOrNull { it.id == conversationId }
            if (targetConversation == null) {
                return@update current.copy(isSending = false, errorMessage = null)
            }
            var completedMessage: AgentMessage? = null
            val updatedMessages = targetConversation.messages.map { message ->
                if (message.id == messageId) {
                    message.copy(status = AgentMessageStatus.Sent).also {
                        completedMessage = it
                    }
                } else {
                    message
                }
            }
            val updatedConversations = current.conversations.updateConversation(
                conversationId = conversationId,
                messages = updatedMessages,
                updatedAt = now
            )
            val updatedTitle = updatedConversations
                .firstOrNull { it.id == conversationId }
                ?.title
                ?: targetConversation.title
            snapshot = MessagePersistenceSnapshot(
                conversationId = conversationId,
                conversationTitle = updatedTitle,
                updatedAt = now,
                message = completedMessage
            )
            current.copy(
                messages = if (current.currentConversationId == conversationId) {
                    updatedMessages
                } else {
                    current.messages
                },
                conversations = updatedConversations,
                isSending = false,
                errorMessage = null
            )
        }
        return snapshot
    }

    private fun failAssistantMessage(
        conversationId: String,
        messageId: String,
        errorMessage: String?
    ): MessagePersistenceSnapshot? {
        val now = clock()
        var snapshot: MessagePersistenceSnapshot? = null
        _uiState.update { current ->
            val targetConversation = current.conversations.firstOrNull { it.id == conversationId }
            if (targetConversation == null) {
                return@update current.copy(
                    isSending = false,
                    errorMessage = errorMessage ?: AGENT_LLM_REQUEST_FAILED_MESSAGE
                )
            }
            var failedMessage: AgentMessage? = null
            val updatedMessages = targetConversation.messages.mapNotNull { message ->
                if (message.id != messageId) {
                    message
                } else if (message.content.isBlank()) {
                    null
                } else {
                    message.copy(status = AgentMessageStatus.Failed).also {
                        failedMessage = it
                    }
                }
            }
            val updatedConversations = current.conversations.updateConversation(
                conversationId = conversationId,
                messages = updatedMessages,
                updatedAt = now
            )
            val updatedTitle = updatedConversations
                .firstOrNull { it.id == conversationId }
                ?.title
                ?: targetConversation.title
            snapshot = MessagePersistenceSnapshot(
                conversationId = conversationId,
                conversationTitle = updatedTitle,
                updatedAt = now,
                message = failedMessage
            )
            current.copy(
                messages = if (current.currentConversationId == conversationId) {
                    updatedMessages
                } else {
                    current.messages
                },
                conversations = updatedConversations,
                isSending = false,
                errorMessage = errorMessage ?: AGENT_LLM_REQUEST_FAILED_MESSAGE
            )
        }
        return snapshot
    }

    private fun List<AgentMessage>.toLlmMessages(): List<AgentLlmMessage> {
        return filterNot { it.isThinkingPlaceholder }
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

    private fun List<AgentConversation>.updateConversation(
        conversationId: String,
        messages: List<AgentMessage>,
        updatedAt: Long
    ): List<AgentConversation> {
        return map { conversation ->
            if (conversation.id == conversationId) {
                conversation.copy(
                    title = messages.firstUserMessageTitle() ?: conversation.title,
                    messages = messages,
                    updatedAt = updatedAt
                )
            } else {
                conversation
            }
        }.sortedByDescending { it.updatedAt }
    }

    private fun List<AgentMessage>.firstUserMessageTitle(): String? {
        return firstOrNull { it.role == AgentRole.User }
            ?.content
            ?.take(MAX_AGENT_CONVERSATION_TITLE_LENGTH)
    }
}

private const val DEFAULT_AGENT_CONVERSATION_ID = "agent-conversation-initial"
private const val DEFAULT_AGENT_CONVERSATION_TITLE = "New Conversation"
private const val DEFAULT_AGENT_MODEL_ID = "balanced"
private const val AGENT_LLM_API_KEY = ""
private const val AGENT_LLM_BASE_URL = ""
private const val AGENT_LLM_REQUEST_FAILED_MESSAGE = "LLM request failed."
private const val MAX_AGENT_CONVERSATION_TITLE_LENGTH = 48
internal const val STREAM_DRAFT_PERSIST_INTERVAL_MS = 1500L
