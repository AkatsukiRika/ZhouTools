package ui.fragment.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import logger
import repository.AgentConversationRepository
import ui.fragment.AgentConversation

internal class AgentHistory(
    private val scope: CoroutineScope,
    private val repository: AgentConversationRepository,
    private val commit: (AgentEvent) -> Unit
) {
    private val loadedIds = mutableSetOf<String>()
    private var keepCurrent = false
    private var restoreJob: Job? = null
    private var loadJob: Job? = null

    fun restore(draftId: String) {
        loadedIds.add(draftId)
        restoreJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                repository.recoverStaleMessages()
                val summaries = repository.getConversations()
                val recentId = summaries.firstOrNull()?.id ?: return@launch
                val recentMessages = repository.getMessages(recentId)
                val restored = summaries.map { summary ->
                    AgentConversation(
                        id = summary.id,
                        title = summary.title,
                        messages = if (summary.id == recentId) recentMessages else emptyList(),
                        updatedAt = summary.updatedAt
                    )
                }
                loadedIds.add(recentId)
                commit(AgentEvent.HistoryRestored(restored, keepCurrent))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to restore persisted agent conversations" }
            }
        }
    }

    fun markEdited(id: String) {
        keepCurrent = true
        loadedIds.add(id)
    }

    fun open(id: String) {
        keepCurrent = true
        commit(AgentEvent.ConversationOpened(id))
        loadIfNeeded(id)
    }

    suspend fun delete(id: String) {
        // Finish merging any startup snapshot before removing the conversation.
        awaitRestore()
        repository.deleteConversation(id)
        loadedIds.remove(id)
    }

    fun loadIfNeeded(id: String) {
        if (id in loadedIds) return

        loadJob?.cancel()
        loadJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val messages = repository.getMessages(id)
                loadedIds.add(id)
                commit(AgentEvent.MessagesLoaded(id, messages))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to load messages for conversationId=$id" }
            }
        }
    }

    fun reset(draftId: String) {
        restoreJob?.cancel()
        loadJob?.cancel()
        loadedIds.clear()
        loadedIds.add(draftId)
        keepCurrent = false
    }

    suspend fun awaitRestore() {
        restoreJob?.join()
    }

    suspend fun awaitLoad() {
        loadJob?.join()
    }
}
