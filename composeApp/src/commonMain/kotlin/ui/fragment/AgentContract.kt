package ui.fragment

import helper.AgentLlmErrorType

data class AgentState(
    val conversations: List<AgentConversation> = listOf(AgentConversation.initial()),
    val currentConversationId: String = DEFAULT_AGENT_CONVERSATION_ID,
    val availableModels: List<AgentModel> = AgentModel.defaults(),
    val selectedModelId: String = DEFAULT_AGENT_MODEL_ID,
    val isAiQualified: Boolean? = null,
    val isLoadingModels: Boolean = false,
    val requiresLogin: Boolean = false,
    val inputText: String = "",
    val isSending: Boolean = false,
    val errorMessage: String? = null,
    val errorType: AgentLlmErrorType? = null
) {
    val messages: List<AgentMessage>
        get() = conversations.firstOrNull { it.id == currentConversationId }?.messages.orEmpty()

    val selectedModel: AgentModel
        get() = availableModels.firstOrNull { it.id == selectedModelId } ?: availableModels.first()

    val isThinking: Boolean
        get() = messages.any { it.isThinkingPlaceholder }

    val canSend: Boolean
        get() = !isSending && !requiresLogin && isAiQualified != false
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
    val description: String = ""
) {
    companion object {
        fun defaults(): List<AgentModel> {
            return listOf(
                AgentModel(id = "fast", displayName = "Fast"),
                AgentModel(id = DEFAULT_AGENT_MODEL_ID, displayName = "Balanced"),
                AgentModel(id = "deep", displayName = "Deep")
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
    data class RefreshModels(val force: Boolean = true) : AgentAction
    data object CreateConversation : AgentAction
    data class OpenConversation(val conversationId: String) : AgentAction
    data class DeleteConversation(val conversationId: String) : AgentAction
    data class SelectModel(val modelId: String) : AgentAction
}

private const val DEFAULT_AGENT_CONVERSATION_ID = "agent-conversation-initial"
private const val DEFAULT_AGENT_CONVERSATION_TITLE = "New Conversation"
internal const val DEFAULT_AGENT_MODEL_ID = "balanced"
