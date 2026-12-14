package ui.fragment

import helper.AgentLlmErrorType
import helper.AgentLlmStreamEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import ui.fragment.agent.AgentEvent
import ui.fragment.agent.initialAgentState
import ui.fragment.agent.reduce

class AgentReducerTest {
    private val draft = AgentConversation.initial("draft")
    private val user = AgentMessage("user", AgentRole.User, "Question", 10L, AgentMessageStatus.Sent)
    private val reply = AgentMessage("reply", AgentRole.Assistant, "", 11L, AgentMessageStatus.Sending)
    private val send = AgentEvent.SendStarted(draft.id, user, reply)

    @Test
    fun restorePreservesNewMessagesAndMergesConversationsInRecentOrder() {
        val sending = initialAgentState(draft).reduce(send)
        val older = AgentConversation.initial("older").copy(updatedAt = 5L)
        val restored = sending.reduce(AgentEvent.HistoryRestored(listOf(older, draft), keepCurrent = true))

        assertEquals(listOf("draft", "older"), restored.conversations.map { it.id })
        assertEquals("draft", restored.currentConversationId)
        assertEquals(listOf(user, reply), restored.messages)
        assertEquals("Question", restored.conversations.first().title)
        assertTrue(restored.isThinking)
    }

    @Test
    fun backgroundReplyReordersConversationsWithoutChangingTheOpenChatOrPreviousState() {
        val other = AgentConversation.initial("other").copy(updatedAt = 12L)
        val previous = initialAgentState(draft)
            .reduce(send)
            .reduce(AgentEvent.ConversationCreated(other))
            .reduce(AgentEvent.InputChanged("Unsent"))
        val delta = AgentEvent.ReplyUpdated(draft.id, reply.id, AgentLlmStreamEvent.TextDelta("Part"), 13L)
        val failure = AgentLlmStreamEvent.Failure("Interrupted", AgentLlmErrorType.Network)
        val result = previous.reduce(delta).reduce(delta.copy(event = failure, updatedAt = 14L))

        assertEquals(other, previous.conversations.first())
        assertEquals(reply, previous.conversations.last().messages.last())
        assertEquals(draft.id, result.conversations.first().id)
        assertEquals(other.id, result.currentConversationId)
        assertEquals("Unsent", result.inputText)
        assertTrue(result.messages.isEmpty())
        assertFalse(result.isSending)
        val reopened = result.reduce(AgentEvent.ConversationOpened(draft.id))
        assertEquals(reply.copy(content = "Part", status = AgentMessageStatus.Failed), reopened.messages.last())
    }
}
