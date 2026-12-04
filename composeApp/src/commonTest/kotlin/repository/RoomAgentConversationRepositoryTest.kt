package repository

import database.agent.AgentConversationEntity
import database.agent.AgentDao
import database.agent.AgentMessageEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import ui.fragment.AgentMessage
import ui.fragment.AgentMessageStatus
import ui.fragment.AgentRole

class RoomAgentConversationRepositoryTest {

    private class FakeAgentDao : AgentDao {
        val conversations = linkedMapOf<String, AgentConversationEntity>()
        val messages = linkedMapOf<String, AgentMessageEntity>()

        override suspend fun getAllConversations(): List<AgentConversationEntity> {
            return conversations.values.sortedWith(
                compareByDescending<AgentConversationEntity> { it.updatedAt }
                    .thenByDescending { it.createdAt }
            )
        }

        override suspend fun getConversationById(conversationId: String): AgentConversationEntity? {
            return conversations[conversationId]
        }

        override suspend fun getMessagesByConversationId(conversationId: String): List<AgentMessageEntity> {
            return messages.values
                .filter { it.conversationId == conversationId }
                .sortedWith(
                    compareBy<AgentMessageEntity> { it.sortOrder }
                        .thenBy { it.createdAt }
                )
        }

        override suspend fun getMessageById(messageId: String): AgentMessageEntity? {
            return messages[messageId]
        }

        override suspend fun getMaxSortOrder(conversationId: String): Long? {
            return messages.values
                .filter { it.conversationId == conversationId }
                .maxOfOrNull { it.sortOrder }
        }

        override suspend fun upsertConversation(conversation: AgentConversationEntity) {
            conversations[conversation.id] = conversation
        }

        override suspend fun upsertMessage(message: AgentMessageEntity) {
            messages[message.id] = message
        }

        override suspend fun deleteMessageById(messageId: String) {
            messages.remove(messageId)
        }

        override suspend fun deleteConversationById(conversationId: String) {
            conversations.remove(conversationId)
            messages.entries.removeAll { it.value.conversationId == conversationId }
        }

        override suspend fun deleteBlankSendingMessages(sendingStatus: String) {
            messages.entries.removeAll {
                it.value.status == sendingStatus && it.value.content.trim().isEmpty()
            }
        }

        override suspend fun markSendingMessagesAsFailed(sendingStatus: String, failedStatus: String) {
            messages.keys.toList().forEach { key ->
                val entity = messages[key] ?: return@forEach
                if (entity.status == sendingStatus) {
                    messages[key] = entity.copy(status = failedStatus)
                }
            }
        }

        override suspend fun deleteAllMessages() {
            messages.clear()
        }

        override suspend fun deleteAllConversations() {
            conversations.clear()
        }
    }

    @Test
    fun saveMessageCreatesConversationAssignsStableSortOrderAndUpdatesExistingMessageInPlace() = runBlocking {
        val dao = FakeAgentDao()
        val repository = RoomAgentConversationRepository(daoProvider = { dao })

        val userMessage = AgentMessage(
            id = "m-1",
            role = AgentRole.User,
            content = "Hello",
            createdAt = 1000L,
            status = AgentMessageStatus.Sent
        )
        val assistantDraft = AgentMessage(
            id = "m-2",
            role = AgentRole.Assistant,
            content = "Hi",
            createdAt = 1000L,
            status = AgentMessageStatus.Sending
        )

        repository.saveMessage(
            conversationId = "c-1",
            conversationTitle = "Hello",
            conversationUpdatedAt = 1000L,
            message = userMessage
        )
        repository.saveMessage(
            conversationId = "c-1",
            conversationTitle = "Hello",
            conversationUpdatedAt = 1200L,
            message = assistantDraft
        )
        repository.saveMessage(
            conversationId = "c-1",
            conversationTitle = "Hello",
            conversationUpdatedAt = 1500L,
            message = assistantDraft.copy(content = "Hi there!", status = AgentMessageStatus.Sent)
        )

        val conversations = repository.getConversations()
        assertEquals(1, conversations.size)
        assertEquals(1000L, conversations.first().createdAt)
        assertEquals(1500L, conversations.first().updatedAt)

        val messages = repository.getMessages("c-1")
        assertEquals(2, messages.size)
        assertEquals("m-1", messages[0].id)
        assertEquals("m-2", messages[1].id)
        assertEquals("Hi there!", messages[1].content)
        assertEquals(AgentMessageStatus.Sent, messages[1].status)
        assertEquals(1L, dao.messages["m-1"]?.sortOrder)
        assertEquals(2L, dao.messages["m-2"]?.sortOrder)
    }

    @Test
    fun recoverStaleMessagesDeletesBlankPlaceholdersAndMarksPartialAsFailed() = runBlocking {
        val dao = FakeAgentDao()
        dao.conversations["c-1"] = AgentConversationEntity("c-1", "Test", 100L, 200L)
        dao.messages["m-1"] = AgentMessageEntity("m-1", "c-1", "User", "Prompt", 100L, 1L, "Sent")
        dao.messages["m-2"] = AgentMessageEntity("m-2", "c-1", "Assistant", "Partial", 150L, 2L, "Sending")
        dao.messages["m-3"] = AgentMessageEntity("m-3", "c-1", "Assistant", "   ", 160L, 3L, "Sending")

        val repository = RoomAgentConversationRepository(daoProvider = { dao })
        repository.recoverStaleMessages()

        val messages = repository.getMessages("c-1")
        assertEquals(2, messages.size)
        assertEquals(AgentMessageStatus.Sent, messages[0].status)
        assertEquals("Partial", messages[1].content)
        assertEquals(AgentMessageStatus.Failed, messages[1].status)
    }

    @Test
    fun unknownEnumValuesFallbackSafelyDuringMapping() = runBlocking {
        val dao = FakeAgentDao()
        dao.conversations["c-1"] = AgentConversationEntity("c-1", "Legacy", 100L, 200L)
        dao.messages["m-1"] = AgentMessageEntity("m-1", "c-1", "FutureRole", "Body", 100L, 1L, "FutureStatus")

        val repository = RoomAgentConversationRepository(daoProvider = { dao })
        val messages = repository.getMessages("c-1")

        assertEquals(1, messages.size)
        assertEquals(AgentRole.Assistant, messages[0].role)
        assertEquals(AgentMessageStatus.Sent, messages[0].status)
    }

    @Test
    fun clearAllRemovesAllDataIncrementsClearVersionAndBlocksSubsequentReadsUntilComplete() = runBlocking {
        val dao = FakeAgentDao()
        val clearGate = CompletableDeferred<Unit>()
        val repository = RoomAgentConversationRepository(
            daoProvider = { dao },
            awaitPendingClear = { clearGate.await() }
        )

        dao.conversations["c-1"] = AgentConversationEntity("c-1", "Title", 100L, 200L)
        dao.messages["m-1"] = AgentMessageEntity("m-1", "c-1", "User", "Hi", 100L, 1L, "Sent")

        val readDeferred = async { repository.getConversations() }
        repository.clearAll()
        assertEquals(1L, repository.clearVersion.value)
        clearGate.complete(Unit)

        assertTrue(readDeferred.await().isEmpty())
        assertTrue(dao.messages.isEmpty())
    }

    @Test
    fun staleWriteQueuedDuringClearAllIsDiscardedAfterClearCompletes() = runBlocking {
        val dao = FakeAgentDao()
        val clearGate = CompletableDeferred<Unit>()
        val repository = RoomAgentConversationRepository(
            daoProvider = { dao },
            awaitPendingClear = { clearGate.await() }
        )

        val preClearVersion = repository.clearVersion.value
        val staleWriteDeferred = async {
            repository.saveMessage(
                conversationId = "c-stale",
                conversationTitle = "Stale",
                conversationUpdatedAt = 500L,
                message = AgentMessage("m-stale", AgentRole.User, "Should not persist", 500L, AgentMessageStatus.Sent),
                expectedClearVersion = preClearVersion
            )
        }

        repository.clearAll()
        clearGate.complete(Unit)
        staleWriteDeferred.await()

        assertTrue(dao.conversations.isEmpty())
        assertTrue(dao.messages.isEmpty())
    }
}
