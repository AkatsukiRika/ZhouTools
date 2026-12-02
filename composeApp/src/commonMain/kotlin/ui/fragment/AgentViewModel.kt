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
import util.TimeUtil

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
        fun initial(): AgentConversation {
            return AgentConversation(
                id = DEFAULT_AGENT_CONVERSATION_ID,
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

class AgentViewModel(
    private val llmStreamer: (
        AgentLlmConfig,
        List<AgentLlmMessage>
    ) -> Flow<AgentLlmStreamEvent> = AgentLlmNetworkHelper::streamChatCompletion,
    private val coroutineScope: CoroutineScope? = null
) : ViewModel() {

    private val activeScope: CoroutineScope
        get() = coroutineScope ?: viewModelScope

    private val _uiState = MutableStateFlow(AgentState())
    val uiState: StateFlow<AgentState> = _uiState.asStateFlow()

    private var nextMessageId = 1L
    private var nextConversationId = 1L
    private var pendingSendJob: Job? = null

    internal suspend fun awaitPendingSend() {
        pendingSendJob?.join()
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

    private fun createConversation() {
        val conversation = AgentConversation(
            id = "agent-conversation-${nextConversationId++}",
            title = DEFAULT_AGENT_CONVERSATION_TITLE,
            messages = emptyList(),
            updatedAt = TimeUtil.currentTimeMillis()
        )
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
        _uiState.update {
            it.copy(
                currentConversationId = conversation.id,
                messages = conversation.messages,
                inputText = "",
                errorMessage = null
            )
        }
    }

    private fun selectModel(modelId: String) {
        if (_uiState.value.availableModels.none { it.id == modelId }) {
            return
        }
        _uiState.update { it.copy(selectedModelId = modelId) }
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

        val targetConversationId = state.currentConversationId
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
            try {
                llmStreamer(config, llmMessages).collect { event ->
                    when (event) {
                        is AgentLlmStreamEvent.TextDelta -> {
                            if (event.delta.isNotEmpty()) {
                                appendAssistantDelta(
                                    conversationId = targetConversationId,
                                    messageId = assistantPlaceholder.id,
                                    delta = event.delta
                                )
                            }
                        }

                        AgentLlmStreamEvent.Completed -> {
                            terminated = true
                            completeAssistantMessage(
                                conversationId = targetConversationId,
                                messageId = assistantPlaceholder.id
                            )
                        }

                        is AgentLlmStreamEvent.Failure -> {
                            terminated = true
                            failAssistantMessage(
                                conversationId = targetConversationId,
                                messageId = assistantPlaceholder.id,
                                errorMessage = event.message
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
                        completeAssistantMessage(
                            conversationId = targetConversationId,
                            messageId = assistantPlaceholder.id
                        )
                    } else {
                        failAssistantMessage(
                            conversationId = targetConversationId,
                            messageId = assistantPlaceholder.id,
                            errorMessage = null
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failAssistantMessage(
                    conversationId = targetConversationId,
                    messageId = assistantPlaceholder.id,
                    errorMessage = null
                )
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

    private fun createMessage(
        role: AgentRole,
        content: String,
        status: AgentMessageStatus
    ): AgentMessage {
        return AgentMessage(
            id = "agent-message-${nextMessageId++}",
            role = role,
            content = content,
            createdAt = TimeUtil.currentTimeMillis(),
            status = status
        )
    }

    private fun appendAssistantDelta(
        conversationId: String,
        messageId: String,
        delta: String
    ) {
        val now = TimeUtil.currentTimeMillis()
        _uiState.update { current ->
            val targetConversation = current.conversations.firstOrNull { it.id == conversationId }
                ?: return@update current
            val updatedMessages = targetConversation.messages.map { message ->
                if (message.id == messageId) {
                    message.copy(content = message.content + delta)
                } else {
                    message
                }
            }
            val updatedConversations = current.conversations.updateConversation(
                conversationId = conversationId,
                messages = updatedMessages,
                updatedAt = now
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
    }

    private fun completeAssistantMessage(
        conversationId: String,
        messageId: String
    ) {
        val now = TimeUtil.currentTimeMillis()
        _uiState.update { current ->
            val targetConversation = current.conversations.firstOrNull { it.id == conversationId }
            if (targetConversation == null) {
                return@update current.copy(isSending = false, errorMessage = null)
            }
            val updatedMessages = targetConversation.messages.map { message ->
                if (message.id == messageId) {
                    message.copy(status = AgentMessageStatus.Sent)
                } else {
                    message
                }
            }
            val updatedConversations = current.conversations.updateConversation(
                conversationId = conversationId,
                messages = updatedMessages,
                updatedAt = now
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
    }

    private fun failAssistantMessage(
        conversationId: String,
        messageId: String,
        errorMessage: String?
    ) {
        val now = TimeUtil.currentTimeMillis()
        _uiState.update { current ->
            val targetConversation = current.conversations.firstOrNull { it.id == conversationId }
            if (targetConversation == null) {
                return@update current.copy(
                    isSending = false,
                    errorMessage = errorMessage ?: AGENT_LLM_REQUEST_FAILED_MESSAGE
                )
            }
            val updatedMessages = targetConversation.messages.mapNotNull { message ->
                if (message.id != messageId) {
                    message
                } else if (message.content.isBlank()) {
                    null
                } else {
                    message.copy(status = AgentMessageStatus.Failed)
                }
            }
            val updatedConversations = current.conversations.updateConversation(
                conversationId = conversationId,
                messages = updatedMessages,
                updatedAt = now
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
