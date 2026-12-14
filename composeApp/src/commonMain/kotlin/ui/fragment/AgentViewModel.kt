package ui.fragment

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import helper.AgentLlmConfig
import helper.AgentLlmErrorType
import helper.AgentLlmMessage
import helper.AgentLlmNetworkHelper
import helper.AgentLlmStreamEvent
import helper.AgentModelsResult
import helper.NetworkHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import logger
import repository.AgentConversationRepository
import repository.AgentPersistence
import repository.AgentPreferencesStore
import store.AppStore
import ui.fragment.agent.AgentEvent
import ui.fragment.agent.AgentHistory
import ui.fragment.agent.AgentReplyStream
import ui.fragment.agent.initialAgentState
import ui.fragment.agent.reduce
import util.TimeUtil
import kotlin.random.Random

class AgentViewModel(
    llmStreamer: (
        AgentLlmConfig,
        List<AgentLlmMessage>
    ) -> Flow<AgentLlmStreamEvent> = AgentLlmNetworkHelper::streamChatCompletion,
    private val modelsFetcher: suspend (
        token: String,
        baseUrl: String
    ) -> AgentModelsResult = AgentLlmNetworkHelper::fetchModels,
    private val tokenProvider: () -> String = { AppStore.loginToken },
    private val baseUrlProvider: () -> String = NetworkHelper::getBaseUrl,
    private val repository: AgentConversationRepository = AgentPersistence.repository,
    private val preferencesStore: AgentPreferencesStore = AgentPersistence.preferencesStore,
    private val clock: () -> Long = TimeUtil::currentTimeMillis,
    coroutineScope: CoroutineScope? = null
) : ViewModel() {

    private val scope = coroutineScope ?: viewModelScope
    private var nextMessageId = 1L
    private var nextConversationId = 1L
    private var pendingSendJob: Job? = null
    private val deletingIds = mutableSetOf<String>()
    private var modelsLoadJob: Job? = null
    private var lastLoadedServerKey: Pair<String, String>? = null

    private val state = MutableStateFlow(initialAgentState(createDraft(), savedModelId()))
    val uiState: StateFlow<AgentState> = state.asStateFlow()
    private val _conversationDeleted = MutableSharedFlow<Unit>()
    val conversationDeleted = _conversationDeleted.asSharedFlow()

    private val history = AgentHistory(scope, repository) { commit(it) }
    private val replies = AgentReplyStream(repository, llmStreamer, clock, ::commit)

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            repository.clearVersion.drop(1).collect { resetAfterClear() }
        }
        history.restore(state.value.currentConversationId)
        refreshModels(force = true)
    }

    private fun commit(event: AgentEvent): AgentState = state.updateAndGet { it.reduce(event) }

    fun dispatch(action: AgentAction) {
        when (action) {
            is AgentAction.InputChanged -> commit(AgentEvent.InputChanged(action.text))
            AgentAction.DismissError -> commit(AgentEvent.ErrorDismissed)
            is AgentAction.RefreshModels -> refreshModels(action.force)
            is AgentAction.SelectModel -> selectModel(action.modelId)
            AgentAction.CreateConversation -> {
                val draft = createDraft(updatedAt = clock())
                history.markEdited(draft.id)
                commit(AgentEvent.ConversationCreated(draft))
            }
            is AgentAction.OpenConversation -> {
                if (state.value.conversations.any { it.id == action.conversationId }) {
                    history.open(action.conversationId)
                }
            }
            is AgentAction.DeleteConversation -> deleteConversation(action.conversationId)
            AgentAction.SendMessage -> sendMessage()
            is AgentAction.RetryMessage -> {
                val failed = state.value.messages.firstOrNull {
                    it.id == action.messageId && it.role == AgentRole.User && it.status == AgentMessageStatus.Failed
                } ?: return
                commit(AgentEvent.RetryRequested(failed.content))
                sendMessage()
            }
        }
    }

    private fun deleteConversation(id: String) {
        val conversation = state.value.conversations.firstOrNull { it.id == id } ?: return
        if (!deletingIds.add(id)) return

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val sending = conversation.messages.lastOrNull { it.status == AgentMessageStatus.Sending }
            try {
                // A background reply can still write to this chat after the user switches chats.
                if (sending != null) pendingSendJob?.cancelAndJoin()
                history.delete(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to delete agent conversation id=$id" }
                commit(AgentEvent.ConversationDeleteFailed(id, sending?.id))
                return@launch
            } finally {
                deletingIds.remove(id)
            }

            val current = state.value
            if (current.conversations.none { it.id == id }) return@launch
            val draft = if (current.conversations.size == 1) {
                createDraft().also { history.markEdited(it.id) }
            } else null
            val updated = commit(AgentEvent.ConversationDeleted(id, draft, sending != null))
            if (current.currentConversationId == id) history.loadIfNeeded(updated.currentConversationId)
            _conversationDeleted.emit(Unit)
        }
    }

    private fun resetAfterClear() {
        pendingSendJob?.cancel()
        pendingSendJob = null
        modelsLoadJob?.cancel()
        modelsLoadJob = null
        lastLoadedServerKey = null
        val draft = createDraft()
        history.reset(draft.id)
        commit(AgentEvent.Reset(draft))
    }

    private fun savedModelId(): String? = runCatching { preferencesStore.getSelectedModelId() }.getOrNull()

    private fun selectModel(modelId: String) {
        if (state.value.availableModels.none { it.id == modelId }) return
        commit(AgentEvent.ModelSelected(modelId))
        runCatching { preferencesStore.setSelectedModelId(modelId) }
            .onFailure { logger.e(it) { "Failed to persist selected model id=$modelId" } }
    }

    private fun refreshModels(force: Boolean) {
        if (modelsLoadJob?.isActive == true) return
        val token = tokenProvider().trim()
        if (token.isEmpty()) {
            lastLoadedServerKey = null
            commit(AgentEvent.LoggedOut)
            return
        }
        val baseUrl = baseUrlProvider()
        val serverKey = baseUrl to token
        val current = state.value
        if (!force && lastLoadedServerKey == serverKey && current.isAiQualified == true && !current.requiresLogin) {
            return
        }

        modelsLoadJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            commit(AgentEvent.ModelsLoading)
            val result = try {
                modelsFetcher(token, baseUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to fetch agent models" }
                AgentModelsResult.Failure(null, AgentLlmErrorType.Network)
            }
            when (result) {
                is AgentModelsResult.Success -> {
                    lastLoadedServerKey = serverKey
                    commit(AgentEvent.ModelsLoaded(result, savedModelId()))
                }
                is AgentModelsResult.Failure -> commit(AgentEvent.ModelsFailed(result))
            }
        }
    }

    private fun sendMessage() {
        val current = state.value
        val prompt = current.inputText.trim()
        if (current.isSending || current.currentConversationId in deletingIds || prompt.isEmpty()) return

        val token = tokenProvider().trim()
        if (token.isEmpty()) {
            commit(AgentEvent.SendBlocked(AgentLlmErrorType.Unauthorized))
            return
        }
        if (current.isAiQualified == false) {
            commit(AgentEvent.SendBlocked(AgentLlmErrorType.NotQualified))
            return
        }

        val config = AgentLlmConfig(token, current.selectedModel.id, baseUrlProvider())
        val send = AgentEvent.SendStarted(
            conversationId = current.currentConversationId,
            user = createMessage(AgentRole.User, prompt, AgentMessageStatus.Sent),
            assistant = createMessage(AgentRole.Assistant, "", AgentMessageStatus.Sending)
        )
        history.markEdited(send.conversationId)
        pendingSendJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            replies.send(config, send)
        }
    }

    private fun createDraft(updatedAt: Long = 0L): AgentConversation {
        val id = "agent-conversation-${clock()}-${nextConversationId++}-${Random.nextInt(100000, 999999)}"
        return AgentConversation.initial(id).copy(updatedAt = updatedAt)
    }

    private fun createMessage(role: AgentRole, content: String, status: AgentMessageStatus): AgentMessage {
        val id = "agent-message-${clock()}-${nextMessageId++}-${Random.nextInt(100000, 999999)}"
        return AgentMessage(id, role, content, clock(), status)
    }

    internal suspend fun awaitInitialLoad() = history.awaitRestore()

    internal suspend fun awaitConversationLoad() = history.awaitLoad()

    internal suspend fun awaitPendingSend() {
        pendingSendJob?.join()
    }

    internal suspend fun awaitModelsLoad() {
        modelsLoadJob?.join()
    }
}
