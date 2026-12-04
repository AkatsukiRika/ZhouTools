package database.agent

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

@Dao
interface AgentDao {
    @Query("SELECT * FROM agent_conversations ORDER BY updated_at DESC, created_at DESC")
    suspend fun getAllConversations(): List<AgentConversationEntity>

    @Query("SELECT * FROM agent_conversations WHERE id = :conversationId LIMIT 1")
    suspend fun getConversationById(conversationId: String): AgentConversationEntity?

    @Query("SELECT * FROM agent_messages WHERE conversation_id = :conversationId ORDER BY sort_order ASC, created_at ASC")
    suspend fun getMessagesByConversationId(conversationId: String): List<AgentMessageEntity>

    @Query("SELECT * FROM agent_messages WHERE id = :messageId LIMIT 1")
    suspend fun getMessageById(messageId: String): AgentMessageEntity?

    @Query("SELECT MAX(sort_order) FROM agent_messages WHERE conversation_id = :conversationId")
    suspend fun getMaxSortOrder(conversationId: String): Long?

    @Upsert
    suspend fun upsertConversation(conversation: AgentConversationEntity)

    @Upsert
    suspend fun upsertMessage(message: AgentMessageEntity)

    @Query("DELETE FROM agent_messages WHERE id = :messageId")
    suspend fun deleteMessageById(messageId: String)

    @Query("DELETE FROM agent_conversations WHERE id = :conversationId")
    suspend fun deleteConversationById(conversationId: String)

    @Query("DELETE FROM agent_messages WHERE status = :sendingStatus AND trim(content) = ''")
    suspend fun deleteBlankSendingMessages(sendingStatus: String)

    @Query("UPDATE agent_messages SET status = :failedStatus WHERE status = :sendingStatus")
    suspend fun markSendingMessagesAsFailed(sendingStatus: String, failedStatus: String)

    @Query("DELETE FROM agent_messages")
    suspend fun deleteAllMessages()

    @Query("DELETE FROM agent_conversations")
    suspend fun deleteAllConversations()

    @Transaction
    suspend fun saveMessageWithConversation(
        conversationId: String,
        conversationTitle: String,
        conversationUpdatedAt: Long,
        messageId: String,
        role: String,
        content: String,
        createdAt: Long,
        status: String
    ) {
        val existingConversation = getConversationById(conversationId)
        val conversationEntity = AgentConversationEntity(
            id = conversationId,
            title = conversationTitle,
            createdAt = existingConversation?.createdAt ?: conversationUpdatedAt,
            updatedAt = conversationUpdatedAt
        )
        upsertConversation(conversationEntity)

        val existingMessage = getMessageById(messageId)
        val sortOrder = existingMessage?.sortOrder ?: ((getMaxSortOrder(conversationId) ?: 0L) + 1L)
        val messageEntity = AgentMessageEntity(
            id = messageId,
            conversationId = conversationId,
            role = role,
            content = content,
            createdAt = existingMessage?.createdAt ?: createdAt,
            sortOrder = sortOrder,
            status = status
        )
        upsertMessage(messageEntity)
    }

    @Transaction
    suspend fun deleteMessageAndUpdateConversation(
        conversationId: String,
        messageId: String,
        conversationTitle: String,
        conversationUpdatedAt: Long
    ) {
        deleteMessageById(messageId)
        val existingConversation = getConversationById(conversationId)
        if (existingConversation != null) {
            upsertConversation(
                existingConversation.copy(
                    title = conversationTitle,
                    updatedAt = conversationUpdatedAt
                )
            )
        }
    }

    @Transaction
    suspend fun recoverStaleSendingMessages(
        sendingStatus: String,
        failedStatus: String
    ) {
        deleteBlankSendingMessages(sendingStatus)
        markSendingMessagesAsFailed(
            sendingStatus = sendingStatus,
            failedStatus = failedStatus
        )
    }

    @Transaction
    suspend fun clearAll() {
        deleteAllMessages()
        deleteAllConversations()
    }
}
