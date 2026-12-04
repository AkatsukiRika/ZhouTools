package repository

import database.agent.AgentConversationEntity
import database.agent.AgentDao
import database.agent.AgentDatabaseProvider
import database.agent.AgentMessageEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logger
import store.AppStore
import ui.fragment.AgentMessage
import ui.fragment.AgentMessageStatus
import ui.fragment.AgentRole
import kotlin.concurrent.Volatile

data class AgentConversationSummary(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long
)

interface AgentConversationRepository {
    val clearVersion: StateFlow<Long>

    suspend fun recoverStaleMessages()

    suspend fun getConversations(): List<AgentConversationSummary>

    suspend fun getMessages(conversationId: String): List<AgentMessage>

    suspend fun saveMessage(
        conversationId: String,
        conversationTitle: String,
        conversationUpdatedAt: Long,
        message: AgentMessage,
        expectedClearVersion: Long? = null
    )

    suspend fun deleteMessage(
        conversationId: String,
        messageId: String,
        conversationTitle: String,
        conversationUpdatedAt: Long,
        expectedClearVersion: Long? = null
    )

    suspend fun deleteConversation(conversationId: String)

    suspend fun clearAll()
}

interface AgentPreferencesStore {
    fun getSelectedModelId(): String?
    fun setSelectedModelId(modelId: String)
    fun clear()
}

class RoomAgentConversationRepository(
    private val daoProvider: () -> AgentDao,
    private val awaitPendingClear: suspend () -> Unit = {}
) : AgentConversationRepository {

    private val mutex = Mutex()
    private val _clearVersion = MutableStateFlow(0L)
    override val clearVersion: StateFlow<Long> = _clearVersion.asStateFlow()

    override suspend fun recoverStaleMessages() {
        awaitPendingClear()
        mutex.withLock {
            daoProvider().recoverStaleSendingMessages(
                sendingStatus = AgentMessageStatus.Sending.name,
                failedStatus = AgentMessageStatus.Failed.name
            )
        }
    }

    override suspend fun getConversations(): List<AgentConversationSummary> {
        awaitPendingClear()
        return mutex.withLock {
            daoProvider().getAllConversations().map { it.toSummary() }
        }
    }

    override suspend fun getMessages(conversationId: String): List<AgentMessage> {
        awaitPendingClear()
        return mutex.withLock {
            daoProvider().getMessagesByConversationId(conversationId).map { it.toDomain() }
        }
    }

    override suspend fun saveMessage(
        conversationId: String,
        conversationTitle: String,
        conversationUpdatedAt: Long,
        message: AgentMessage,
        expectedClearVersion: Long?
    ) {
        awaitPendingClear()
        mutex.withLock {
            if (expectedClearVersion != null && _clearVersion.value != expectedClearVersion) {
                return
            }
            daoProvider().saveMessageWithConversation(
                conversationId = conversationId,
                conversationTitle = conversationTitle,
                conversationUpdatedAt = conversationUpdatedAt,
                messageId = message.id,
                role = message.role.name,
                content = message.content,
                createdAt = message.createdAt,
                status = message.status.name
            )
        }
    }

    override suspend fun deleteMessage(
        conversationId: String,
        messageId: String,
        conversationTitle: String,
        conversationUpdatedAt: Long,
        expectedClearVersion: Long?
    ) {
        awaitPendingClear()
        mutex.withLock {
            if (expectedClearVersion != null && _clearVersion.value != expectedClearVersion) {
                return
            }
            daoProvider().deleteMessageAndUpdateConversation(
                conversationId = conversationId,
                messageId = messageId,
                conversationTitle = conversationTitle,
                conversationUpdatedAt = conversationUpdatedAt
            )
        }
    }

    override suspend fun deleteConversation(conversationId: String) {
        awaitPendingClear()
        mutex.withLock {
            daoProvider().deleteConversationById(conversationId)
        }
    }

    override suspend fun clearAll() {
        mutex.withLock {
            daoProvider().clearAll()
            _clearVersion.value += 1L
        }
    }
}

object AppStoreAgentPreferencesStore : AgentPreferencesStore {
    override fun getSelectedModelId(): String? {
        return AppStore.agentSelectedModelId.takeIf { it.isNotBlank() }
    }

    override fun setSelectedModelId(modelId: String) {
        AppStore.agentSelectedModelId = modelId
    }

    override fun clear() {
        AppStore.agentSelectedModelId = ""
    }
}

object AgentPersistence {
    private val clearScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var pendingClearJob: Job? = null

    val repository: RoomAgentConversationRepository by lazy {
        RoomAgentConversationRepository(
            daoProvider = { AgentDatabaseProvider.database.agentDao() },
            awaitPendingClear = { pendingClearJob?.join() }
        )
    }

    val preferencesStore: AgentPreferencesStore = AppStoreAgentPreferencesStore

    fun clearAllAsync(): Job {
        preferencesStore.clear()
        val previousJob = pendingClearJob
        val job = clearScope.launch {
            previousJob?.join()
            try {
                repository.clearAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to clear agent database" }
            }
        }
        pendingClearJob = job
        return job
    }
}

private fun AgentConversationEntity.toSummary(): AgentConversationSummary {
    return AgentConversationSummary(
        id = id,
        title = title,
        createdAt = createdAt,
        updatedAt = updatedAt
    )
}

private fun AgentMessageEntity.toDomain(): AgentMessage {
    return AgentMessage(
        id = id,
        role = AgentRole.entries.firstOrNull { it.name == role } ?: AgentRole.Assistant,
        content = content,
        createdAt = createdAt,
        status = AgentMessageStatus.entries.firstOrNull { it.name == status } ?: AgentMessageStatus.Sent
    )
}
