package ui.fragment.agent

import helper.AgentLlmErrorType
import helper.AgentLlmNetworkHelper
import helper.AgentLlmStreamEvent
import helper.AgentModelsResult
import ui.fragment.AgentConversation
import ui.fragment.AgentMessage
import ui.fragment.AgentMessageStatus
import ui.fragment.AgentModel
import ui.fragment.AgentRole
import ui.fragment.AgentState
import ui.fragment.DEFAULT_AGENT_MODEL_ID

internal sealed interface AgentEvent {
    data class Reset(val draft: AgentConversation) : AgentEvent
    data class InputChanged(val text: String) : AgentEvent
    data object ErrorDismissed : AgentEvent
    data class RetryRequested(val text: String) : AgentEvent

    data class ModelSelected(val id: String) : AgentEvent
    data object ModelsLoading : AgentEvent
    data class ModelsLoaded(val result: AgentModelsResult.Success, val savedId: String?) : AgentEvent
    data class ModelsFailed(val failure: AgentModelsResult.Failure) : AgentEvent
    data object LoggedOut : AgentEvent

    data class HistoryRestored(val conversations: List<AgentConversation>, val keepCurrent: Boolean) : AgentEvent
    data class ConversationCreated(val draft: AgentConversation) : AgentEvent
    data class ConversationOpened(val id: String) : AgentEvent
    data class ConversationDeleted(val id: String, val draft: AgentConversation?, val cancelledSend: Boolean) : AgentEvent
    data class ConversationDeleteFailed(val id: String, val cancelledMessageId: String?) : AgentEvent
    data class MessagesLoaded(val id: String, val messages: List<AgentMessage>) : AgentEvent

    data class SendBlocked(val type: AgentLlmErrorType) : AgentEvent
    data class SendStarted(
        val conversationId: String,
        val user: AgentMessage,
        val assistant: AgentMessage
    ) : AgentEvent

    data class ReplyUpdated(
        val conversationId: String,
        val messageId: String,
        val event: AgentLlmStreamEvent,
        val updatedAt: Long
    ) : AgentEvent
}

internal fun initialAgentState(draft: AgentConversation, savedId: String? = null): AgentState {
    val models = AgentModel.defaults()
    return AgentState(
        conversations = listOf(draft),
        currentConversationId = draft.id,
        availableModels = models,
        selectedModelId = models.resolveModelId(savedId)
    )
}

internal fun AgentState.reduce(event: AgentEvent): AgentState = when (event) {
    is AgentEvent.Reset -> initialAgentState(event.draft)
    is AgentEvent.InputChanged -> copy(inputText = event.text)
    AgentEvent.ErrorDismissed -> copy(errorMessage = null, errorType = null)
    is AgentEvent.RetryRequested -> copy(inputText = event.text, errorMessage = null, errorType = null)

    is AgentEvent.ModelSelected -> copy(selectedModelId = event.id)
    AgentEvent.ModelsLoading -> copy(isLoadingModels = true)
    is AgentEvent.ModelsLoaded -> withModels(event.result, event.savedId)
    is AgentEvent.ModelsFailed -> {
        val stopped = copy(isLoadingModels = false)
        if (event.failure.type == AgentLlmErrorType.Unauthorized) {
            stopped.withError(event.failure.type, event.failure.message)
        } else {
            stopped
        }
    }
    AgentEvent.LoggedOut -> copy(isLoadingModels = false, isAiQualified = null).loginRequired()

    is AgentEvent.HistoryRestored -> {
        if (event.keepCurrent) {
            val merged = (conversations + event.conversations).distinctBy { it.id }
            copy(conversations = merged.sortedByDescending { it.updatedAt })
        } else {
            copy(conversations = event.conversations, currentConversationId = event.conversations.first().id)
        }
    }
    is AgentEvent.ConversationCreated -> copy(conversations = listOf(event.draft) + conversations)
        .openConversation(event.draft.id)
    is AgentEvent.ConversationOpened -> openConversation(event.id)
    is AgentEvent.ConversationDeleted -> {
        val remaining = event.draft?.let { listOf(it) } ?: conversations.filterNot { it.id == event.id }
        val updated = copy(conversations = remaining, isSending = isSending && !event.cancelledSend)
        if (currentConversationId == event.id) updated.openConversation(remaining.first().id) else updated
    }
    is AgentEvent.ConversationDeleteFailed -> onDeleteFailed(event)
    is AgentEvent.MessagesLoaded -> mergeMessages(event)

    is AgentEvent.SendBlocked -> if (event.type == AgentLlmErrorType.Unauthorized) {
        loginRequired()
    } else {
        withError(event.type, null)
    }
    is AgentEvent.SendStarted -> startSend(event)
    is AgentEvent.ReplyUpdated -> updateReply(event)
}

private fun List<AgentModel>.resolveModelId(savedId: String?): String =
    firstOrNull { it.id == savedId }?.id
        ?: firstOrNull { it.id == DEFAULT_AGENT_MODEL_ID }?.id
        ?: first().id

private fun AgentState.withModels(result: AgentModelsResult.Success, savedId: String?): AgentState {
    val models = result.models.map {
        AgentModel(id = it.id, displayName = it.displayName, description = it.description)
    }.ifEmpty { availableModels }
    val clearError = errorType == AgentLlmErrorType.Unauthorized ||
        (result.isAiQualified && errorType == AgentLlmErrorType.NotQualified)
    return copy(
        availableModels = models,
        selectedModelId = models.firstOrNull { it.id == selectedModelId }?.id ?: models.resolveModelId(savedId),
        isAiQualified = result.isAiQualified,
        isLoadingModels = false,
        requiresLogin = false,
        errorMessage = if (clearError) null else errorMessage,
        errorType = if (clearError) null else errorType
    )
}

private fun AgentState.openConversation(id: String) =
    copy(currentConversationId = id, inputText = "", errorMessage = null, errorType = null)

private fun AgentState.onDeleteFailed(event: AgentEvent.ConversationDeleteFailed): AgentState {
    val conversation = conversations.firstOrNull { it.id == event.id } ?: return this
    val message = "Unable to delete chat. Please try again."
    val replyId = event.cancelledMessageId ?: return copy(errorMessage = message, errorType = null)
    return updateReply(
        AgentEvent.ReplyUpdated(event.id, replyId, AgentLlmStreamEvent.Failure(message), conversation.updatedAt)
    )
}

private fun AgentState.mergeMessages(loaded: AgentEvent.MessagesLoaded): AgentState {
    val updated = conversations.map { conversation ->
        if (conversation.id != loaded.id) return@map conversation
        // A message may have been sent while the older messages were loading.
        val messages = if (conversation.messages.isEmpty()) {
            loaded.messages
        } else {
            (loaded.messages + conversation.messages).distinctBy { it.id }
        }
        conversation.copy(messages = messages)
    }
    return copy(conversations = updated)
}

private fun AgentState.startSend(send: AgentEvent.SendStarted): AgentState {
    val conversation = conversations.firstOrNull { it.id == send.conversationId } ?: return this
    val messages = conversation.messages + send.user + send.assistant
    return copy(
        conversations = replaceConversation(conversation, messages, send.user.createdAt),
        inputText = "",
        isSending = true,
        requiresLogin = false,
        errorMessage = null,
        errorType = null
    )
}

private fun AgentState.updateReply(reply: AgentEvent.ReplyUpdated): AgentState {
    val conversation = conversations.firstOrNull { it.id == reply.conversationId } ?: return this
    val index = conversation.messages.indexOfLast { it.id == reply.messageId }
    if (index < 0) return this

    fun replaceReply(replacement: AgentMessage?): AgentState {
        val messages = conversation.messages.toMutableList()
        if (replacement == null) messages.removeAt(index) else messages[index] = replacement
        return copy(conversations = replaceConversation(conversation, messages, reply.updatedAt))
    }

    val message = conversation.messages[index]
    return when (val event = reply.event) {
        is AgentLlmStreamEvent.TextDelta -> replaceReply(message.copy(content = message.content + event.delta))
        AgentLlmStreamEvent.Completed -> replaceReply(message.copy(status = AgentMessageStatus.Sent))
            .copy(isSending = false, errorMessage = null, errorType = null)
        is AgentLlmStreamEvent.Failure -> {
            val partial = message.takeIf { it.content.isNotBlank() }?.copy(status = AgentMessageStatus.Failed)
            replaceReply(partial).copy(isSending = false).withError(event.type, event.message)
        }
    }
}

private fun AgentState.replaceConversation(
    conversation: AgentConversation,
    messages: List<AgentMessage>,
    updatedAt: Long
): List<AgentConversation> {
    val title = messages.firstOrNull { it.role == AgentRole.User }?.content?.take(MAX_TITLE_LENGTH)
    val updated = conversation.copy(title = title ?: conversation.title, messages = messages, updatedAt = updatedAt)
    val items = conversations.toMutableList()
    val index = items.indexOfFirst { it.id == conversation.id }
    items[index] = updated
    // A streaming reply usually stays at the top. Only sort if it changed position.
    if ((index > 0 && items[index - 1].updatedAt < updatedAt) ||
        (index < items.lastIndex && items[index + 1].updatedAt > updatedAt)
    ) {
        items.sortByDescending { it.updatedAt }
    }
    return items
}

private fun AgentState.loginRequired() =
    withError(AgentLlmErrorType.Unauthorized, AgentLlmNetworkHelper.LOGIN_REQUIRED_MESSAGE)

private fun AgentState.withError(type: AgentLlmErrorType, rawMessage: String?): AgentState = copy(
    requiresLogin = requiresLogin || type == AgentLlmErrorType.Unauthorized,
    isAiQualified = if (type == AgentLlmErrorType.NotQualified) false else isAiQualified,
    errorType = type,
    errorMessage = formatErrorMessage(type, rawMessage)
)

private fun formatErrorMessage(type: AgentLlmErrorType, rawMessage: String?): String = when (type) {
    AgentLlmErrorType.Unauthorized -> if (rawMessage == AgentLlmNetworkHelper.LOGIN_REQUIRED_MESSAGE) {
        rawMessage
    } else {
        AgentLlmNetworkHelper.SESSION_EXPIRED_MESSAGE
    }
    AgentLlmErrorType.RateLimited -> if (rawMessage?.contains("concurrent", ignoreCase = true) == true) {
        "Too many concurrent requests. Please wait for the current response to finish."
    } else {
        AgentLlmNetworkHelper.RATE_LIMITED_MESSAGE
    }
    AgentLlmErrorType.NotQualified -> AgentLlmNetworkHelper.NOT_QUALIFIED_MESSAGE
    AgentLlmErrorType.PayloadTooLarge -> AgentLlmNetworkHelper.PAYLOAD_TOO_LARGE_MESSAGE
    AgentLlmErrorType.ServiceUnavailable -> AgentLlmNetworkHelper.SERVICE_UNAVAILABLE_MESSAGE
    else -> rawMessage?.trim()?.takeIf { it.isNotEmpty() }
        ?: AgentLlmNetworkHelper.defaultMessageForErrorType(type)
}

private const val MAX_TITLE_LENGTH = 48
