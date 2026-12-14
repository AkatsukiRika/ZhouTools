package ui.fragment.agent

import helper.AgentLlmConfig
import helper.AgentLlmErrorType
import helper.AgentLlmMessage
import helper.AgentLlmRole
import helper.AgentLlmStreamEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.onEach
import logger
import repository.AgentConversationRepository
import ui.fragment.AgentConversation
import ui.fragment.AgentMessage
import ui.fragment.AgentRole
import ui.fragment.AgentState

internal const val STREAM_DRAFT_PERSIST_INTERVAL_MS = 1500L

internal class AgentReplyStream(
    private val repository: AgentConversationRepository,
    private val stream: (AgentLlmConfig, List<AgentLlmMessage>) -> Flow<AgentLlmStreamEvent>,
    private val clock: () -> Long,
    private val commit: (AgentEvent) -> AgentState
) {
    suspend fun send(config: AgentLlmConfig, send: AgentEvent.SendStarted) {
        val version = repository.clearVersion.value
        val conversation = commit(send).conversations.firstOrNull { it.id == send.conversationId } ?: return
        var lastDraftAt = clock()
        persist(conversation, send.user, version)

        // Always persist the same committed revision that the UI received, even after switching chats.
        suspend fun applyReply(event: AgentLlmStreamEvent) {
            val now = clock()
            val state = commit(AgentEvent.ReplyUpdated(conversation.id, send.assistant.id, event, now))
            val isDraft = event is AgentLlmStreamEvent.TextDelta
            if (isDraft && now - lastDraftAt < STREAM_DRAFT_PERSIST_INTERVAL_MS) return

            val updated = state.conversations.firstOrNull { it.id == conversation.id } ?: return
            val reply = updated.messages.lastOrNull { it.id == send.assistant.id } ?: return
            if (isDraft && reply.content.isBlank()) return
            persist(updated, reply, version)
            lastDraftAt = now
        }

        var hasText = false
        val terminal = try {
            stream(config, conversation.messages.toLlmMessages())
                .onEach { event ->
                    if (event is AgentLlmStreamEvent.TextDelta && event.delta.isNotEmpty()) {
                        hasText = hasText || event.delta.isNotBlank()
                        applyReply(event)
                    }
                }
                .firstOrNull { it !is AgentLlmStreamEvent.TextDelta }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AgentLlmStreamEvent.Failure(null, AgentLlmErrorType.Network)
        }
        val outcome = when {
            terminal != null -> terminal
            hasText -> AgentLlmStreamEvent.Completed
            else -> AgentLlmStreamEvent.Failure(null)
        }
        applyReply(outcome)
    }

    private suspend fun persist(conversation: AgentConversation, message: AgentMessage, version: Long) {
        if (repository.clearVersion.value != version) return
        try {
            repository.saveMessage(
                conversationId = conversation.id,
                conversationTitle = conversation.title,
                conversationUpdatedAt = conversation.updatedAt,
                message = message,
                expectedClearVersion = version
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.e(e) { "Failed to persist agent message id=${message.id}" }
        }
    }
}

private fun List<AgentMessage>.toLlmMessages(): List<AgentLlmMessage> = mapNotNull { message ->
    if (message.content.isBlank()) return@mapNotNull null
    val role = when (message.role) {
        AgentRole.User -> AgentLlmRole.User
        AgentRole.Assistant -> AgentLlmRole.Assistant
        AgentRole.System -> AgentLlmRole.System
    }
    AgentLlmMessage(role = role, content = message.content)
}
