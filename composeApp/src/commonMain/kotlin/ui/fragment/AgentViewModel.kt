package ui.fragment

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import helper.AgentLlmConfig
import helper.AgentLlmMessage
import helper.AgentLlmNetworkHelper
import helper.AgentLlmProtocol
import helper.AgentLlmResult
import helper.AgentLlmRole
import kotlinx.coroutines.Job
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
                messages = listOf(AgentMessage.welcome()),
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
                AgentModel(id = "fast", displayName = "Fast", llmModelId = "claude-haiku-4-5"),
                AgentModel(
                    id = DEFAULT_AGENT_MODEL_ID,
                    displayName = "Balanced",
                    llmModelId = "claude-sonnet-4-6"
                ),
                AgentModel(id = "deep", displayName = "Deep", llmModelId = "claude-opus-4-8")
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
    companion object {
        fun welcome(): AgentMessage {
            return AgentMessage(
                id = AGENT_WELCOME_MESSAGE_ID,
                role = AgentRole.Assistant,
                content = "Hi, I can help you organize ideas, answer questions, or draft something together.",
                createdAt = 0L,
                status = AgentMessageStatus.Sent
            )
        }
    }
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
    private val llmSender: suspend (
        AgentLlmConfig,
        List<AgentLlmMessage>
    ) -> AgentLlmResult = AgentLlmNetworkHelper::sendChatCompletion
) : ViewModel() {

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
            messages = listOf(AgentMessage.welcome()),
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

        val userMessage = createMessage(
            role = AgentRole.User,
            content = prompt,
            status = AgentMessageStatus.Sent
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

        val config = AgentLlmConfig(
            protocol = AgentLlmProtocol.Anthropic,
            apiKey = AGENT_LLM_API_KEY,
            baseUrl = AGENT_LLM_BASE_URL,
            model = state.selectedModel.llmModelId
        )
        val llmMessages = (state.messages + userMessage).toLlmMessages()

        pendingSendJob = viewModelScope.launch(
            start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED
        ) {
            when (val result = llmSender(config, llmMessages)) {
                is AgentLlmResult.Success -> {
                    appendAssistantMessage(result.content)
                }

                is AgentLlmResult.Failure -> {
                    showSendError(result.message)
                }
            }
        }
    }

    private fun retryMessage(messageId: String) {
        val failedMessage = _uiState.value.messages.firstOrNull {
            it.id == messageId && it.status == AgentMessageStatus.Failed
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

    private fun List<AgentConversation>.updateCurrentConversation(
        currentConversationId: String,
        messages: List<AgentMessage>,
        updatedAt: Long
    ): List<AgentConversation> {
        return map { conversation ->
            if (conversation.id == currentConversationId) {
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
private const val AGENT_WELCOME_MESSAGE_ID = "welcome"
private const val AGENT_LLM_API_KEY = ""
private const val AGENT_LLM_BASE_URL = ""
private const val AGENT_LLM_REQUEST_FAILED_MESSAGE = "LLM request failed."
private const val MAX_AGENT_CONVERSATION_TITLE_LENGTH = 48
