package helper

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

enum class AgentLlmProtocol { OpenAI, Anthropic }

enum class AgentLlmRole(val apiValue: String) {
    System("system"),
    User("user"),
    Assistant("assistant")
}

data class AgentLlmConfig(
    val protocol: AgentLlmProtocol,
    val apiKey: String,
    val baseUrl: String = "",
    val model: String,
    val maxTokens: Int = DEFAULT_MAX_TOKENS
)

data class AgentLlmMessage(
    val role: AgentLlmRole,
    val content: String
)

sealed interface AgentLlmResult {
    data class Success(val content: String) : AgentLlmResult
    data class Failure(val message: String?) : AgentLlmResult
}

sealed interface AgentLlmStreamEvent {
    data class TextDelta(val delta: String) : AgentLlmStreamEvent
    data object Completed : AgentLlmStreamEvent
    data class Failure(val message: String?) : AgentLlmStreamEvent
}

internal data class AgentLlmRequest(
    val url: String,
    val headers: Map<String, String>,
    val body: JsonObject
)

internal sealed interface SseChunkOutcome {
    data object MessageStart : SseChunkOutcome
    data class BlockStart(
        val index: Int,
        val isTextBlock: Boolean,
        val initialText: String?
    ) : SseChunkOutcome
    data class Delta(val index: Int?, val text: String) : SseChunkOutcome
    data class BlockStop(val index: Int?) : SseChunkOutcome
    data class Snapshot(val text: String) : SseChunkOutcome
    data object Ignore : SseChunkOutcome
    data object Done : SseChunkOutcome
    data class Error(val message: String) : SseChunkOutcome
}

/**
 * Stateful SSE text stream assembler that preserves zero-latency token streaming for
 * standard incremental SSE while deduplicating cumulative snapshot replays (e.g. proxy
 * gateways that repeatedly emit `message_start` + full-prefix `content_block_delta`s).
 */
internal class SseStreamAssembler {
    private enum class BlockMode { Direct, Probe, Replay }

    private class BlockState(
        var mode: BlockMode
    ) {
        val buffer = StringBuilder()
        var verifiedPrefixLength: Int = 0
        var diverged: Boolean = false
        var contended: Boolean = false
        var stopped: Boolean = false
    }

    private val accumulated = StringBuilder()
    private val blocks = mutableMapOf<Int, BlockState>()
    private var messageStartCount = 0
    private var inReplayMode = false
    private var firstTextBlockIndex: Int? = null
    private var currentBlockIndex = 0

    val accumulatedText: String
        get() = accumulated.toString()

    fun onOutcome(outcome: SseChunkOutcome, out: MutableList<String>) {
        when (outcome) {
            SseChunkOutcome.MessageStart -> {
                messageStartCount++
                if (messageStartCount > 1 && accumulated.isNotEmpty()) {
                    enterReplayMode(interruptedExceptIndex = null, out = out)
                }
            }

            is SseChunkOutcome.BlockStart -> {
                currentBlockIndex = outcome.index
                if (inReplayMode) {
                    sealActiveBlocksOnInterruption(exceptIndex = outcome.index, out = out)
                    if (outcome.isTextBlock) {
                        blocks[outcome.index] = BlockState(mode = BlockMode.Replay)
                    } else {
                        blocks.remove(outcome.index)
                    }
                } else if (outcome.isTextBlock) {
                    getOrCreateBlock(outcome.index)
                }
                if (outcome.isTextBlock && !outcome.initialText.isNullOrEmpty()) {
                    feedBlock(outcome.index, outcome.initialText, out)
                }
            }

            is SseChunkOutcome.Delta -> {
                val targetIndex = outcome.index ?: currentBlockIndex
                feedBlock(targetIndex, outcome.text, out)
            }

            is SseChunkOutcome.BlockStop -> {
                val targetIndex = outcome.index ?: currentBlockIndex
                blocks[targetIndex]?.let { block ->
                    block.stopped = true
                    recoverTailFromDivergedBlock(block, out)
                }
            }

            is SseChunkOutcome.Snapshot -> {
                applySnapshot(outcome.text, out)
            }

            SseChunkOutcome.Done -> {
                finish(out)
            }

            SseChunkOutcome.Ignore,
            is SseChunkOutcome.Error -> Unit
        }
    }

    fun finish(out: MutableList<String>) {
        for (block in blocks.values) {
            if (block.mode == BlockMode.Probe && !inReplayMode && messageStartCount <= 1) {
                // Short legitimate second text block that happened to match the opening chars
                val pending = block.buffer.toString()
                block.mode = BlockMode.Direct
                emitText(pending, out)
            } else {
                recoverTailFromDivergedBlock(block, out)
            }
        }
    }

    private fun enterReplayMode(interruptedExceptIndex: Int?, out: MutableList<String>) {
        inReplayMode = true
        for (block in blocks.values) {
            if (block.mode == BlockMode.Probe) {
                block.mode = BlockMode.Replay
            }
        }
        sealActiveBlocksOnInterruption(exceptIndex = interruptedExceptIndex, out = out)
    }

    private fun sealActiveBlocksOnInterruption(exceptIndex: Int?, out: MutableList<String>) {
        for ((index, block) in blocks) {
            if (index != exceptIndex && !block.stopped) {
                recoverTailFromDivergedBlock(block, out)
                block.contended = true
                block.diverged = true
            }
        }
    }

    private fun getOrCreateBlock(index: Int): BlockState {
        blocks[index]?.let { return it }
        val mode = when {
            firstTextBlockIndex == null && accumulated.isEmpty() -> {
                firstTextBlockIndex = index
                BlockMode.Direct
            }
            inReplayMode -> BlockMode.Replay
            accumulated.length >= REPLAY_PROBE_THRESHOLD -> BlockMode.Probe
            else -> BlockMode.Direct
        }
        return BlockState(mode = mode).also { blocks[index] = it }
    }

    private fun feedBlock(index: Int, text: String, out: MutableList<String>) {
        if (text.isEmpty()) return
        val block = getOrCreateBlock(index)
        if (block.contended) return

        when (block.mode) {
            BlockMode.Direct -> {
                block.buffer.append(text)
                emitText(text, out)
                block.verifiedPrefixLength = block.buffer.length.coerceAtMost(accumulated.length)
            }

            BlockMode.Probe -> {
                block.buffer.append(text)
                val buf = block.buffer
                if (matchesAccumulatedPrefix(block)) {
                    if (buf.length <= accumulated.length) {
                        if (buf.length >= REPLAY_PROBE_THRESHOLD || messageStartCount > 1) {
                            enterReplayMode(interruptedExceptIndex = index, out = out)
                            block.mode = BlockMode.Replay
                        }
                    } else if (accumulated.length >= REPLAY_PROBE_THRESHOLD) {
                        val suffix = buf.substring(accumulated.length)
                        enterReplayMode(interruptedExceptIndex = index, out = out)
                        block.mode = BlockMode.Replay
                        emitText(suffix, out)
                        block.verifiedPrefixLength = buf.length
                    }
                } else {
                    // Genuine distinct text block: flush buffered text immediately and stream directly
                    val buffered = buf.toString()
                    block.mode = BlockMode.Direct
                    emitText(buffered, out)
                }
            }

            BlockMode.Replay -> {
                block.buffer.append(text)
                if (block.diverged) return
                if (!matchesAccumulatedPrefix(block)) {
                    block.diverged = true
                    return
                }
                val bufLen = block.buffer.length
                val accLen = accumulated.length
                if (bufLen > accLen) {
                    val suffix = block.buffer.substring(accLen)
                    emitText(suffix, out)
                    block.verifiedPrefixLength = bufLen
                }
            }
        }
    }

    private fun matchesAccumulatedPrefix(block: BlockState): Boolean {
        val limit = minOf(block.buffer.length, accumulated.length)
        var i = block.verifiedPrefixLength
        while (i < limit) {
            if (block.buffer[i] != accumulated[i]) {
                return false
            }
            i++
        }
        block.verifiedPrefixLength = limit
        return true
    }

    private fun recoverTailFromDivergedBlock(block: BlockState, out: MutableList<String>) {
        if (!block.diverged || block.contended || block.buffer.isEmpty()) return
        if (accumulated.length < TAIL_RECOVERY_ANCHOR_LENGTH) return

        val anchor = accumulated.substring(accumulated.length - TAIL_RECOVERY_ANCHOR_LENGTH)
        val matchIndex = block.buffer.lastIndexOf(anchor)
        if (matchIndex >= 0) {
            val tailStart = matchIndex + TAIL_RECOVERY_ANCHOR_LENGTH
            if (tailStart < block.buffer.length) {
                val extra = block.buffer.substring(tailStart)
                emitText(extra, out)
            }
            block.diverged = false
        }
    }

    private fun applySnapshot(snapshot: String, out: MutableList<String>) {
        if (snapshot.isEmpty()) return
        if (accumulated.isEmpty()) {
            emitText(snapshot, out)
            return
        }
        if (snapshot.length > accumulated.length && snapshot.startsWith(accumulated)) {
            emitText(snapshot.substring(accumulated.length), out)
        } else if (accumulated.startsWith(snapshot)) {
            // Duplicate/shorter snapshot; ignore
        } else {
            // Non-overlapping fallback message
            emitText(snapshot, out)
        }
    }

    private fun emitText(text: String, out: MutableList<String>) {
        if (text.isNotEmpty()) {
            accumulated.append(text)
            out.add(text)
        }
    }

    companion object {
        private const val REPLAY_PROBE_THRESHOLD = 24
        private const val TAIL_RECOVERY_ANCHOR_LENGTH = 20
    }
}

object AgentLlmNetworkHelper {
    private const val OPENAI_BASE_URL = "https://api.openai.com"
    private const val OPENAI_ENDPOINT = "/v1/chat/completions"
    private const val ANTHROPIC_BASE_URL = "https://api.anthropic.com"
    private const val ANTHROPIC_ENDPOINT = "/v1/messages"
    private const val ANTHROPIC_VERSION = "2023-06-01"
    private const val REQUEST_FAILURE_MESSAGE = "LLM request failed."
    private const val PARSE_FAILURE_MESSAGE = "Failed to parse LLM response."
    private const val CONNECT_TIMEOUT_MILLIS = 30_000L
    private const val SOCKET_TIMEOUT_MILLIS = 180_000L

    @OptIn(ExperimentalSerializationApi::class)
    private val httpClient = HttpClient {
        install(HttpTimeout) {
            requestTimeoutMillis = HttpTimeout.INFINITE_TIMEOUT_MS
            connectTimeoutMillis = CONNECT_TIMEOUT_MILLIS
            socketTimeoutMillis = SOCKET_TIMEOUT_MILLIS
        }
        install(ContentNegotiation) {
            json(Json {
                encodeDefaults = true
                ignoreUnknownKeys = true
                namingStrategy = JsonNamingStrategy.SnakeCase
            })
        }
    }

    suspend fun sendChatCompletion(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>
    ): AgentLlmResult = sendChatCompletion(config, messages, httpClient)

    internal suspend fun sendChatCompletion(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>,
        client: HttpClient
    ): AgentLlmResult {
        validateRequest(config, messages)?.let { return it }

        return try {
            val request = buildRequest(config, messages, stream = false)
            val responseText = client.post(request.url) {
                contentType(ContentType.Application.Json)
                request.headers.forEach { (key, value) -> header(key, value) }
                setBody(request.body)
            }.bodyAsText()

            parseResponse(config.protocol, responseText)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AgentLlmResult.Failure(REQUEST_FAILURE_MESSAGE)
        }
    }

    fun streamChatCompletion(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>
    ): Flow<AgentLlmStreamEvent> = streamChatCompletion(config, messages, httpClient)

    internal fun streamChatCompletion(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>,
        client: HttpClient
    ): Flow<AgentLlmStreamEvent> = flow {
        validateRequest(config, messages)?.let { failure ->
            emit(AgentLlmStreamEvent.Failure(failure.message))
            return@flow
        }

        val request = buildRequest(config, messages, stream = true)
        try {
            client.preparePost(request.url) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, ContentType.Text.EventStream.toString())
                request.headers.forEach { (key, value) -> header(key, value) }
                setBody(request.body)
            }.execute { response ->
                if (!response.status.isSuccess()) {
                    val errorBody = response.bodyAsText()
                    val vendorMessage = parseVendorErrorText(errorBody)
                    emit(AgentLlmStreamEvent.Failure(vendorMessage ?: REQUEST_FAILURE_MESSAGE))
                    return@execute
                }

                val responseContentType = response.contentType()?.withoutParameters()
                if (responseContentType == ContentType.Application.Json) {
                    when (val parsed = parseResponse(config.protocol, response.bodyAsText())) {
                        is AgentLlmResult.Success -> {
                            emit(AgentLlmStreamEvent.TextDelta(parsed.content))
                            emit(AgentLlmStreamEvent.Completed)
                        }

                        is AgentLlmResult.Failure -> {
                            emit(AgentLlmStreamEvent.Failure(parsed.message))
                        }
                    }
                    return@execute
                }

                val channel = response.bodyAsChannel()
                var currentEvent: String? = null
                var sawSseField = false
                val fallbackLines = mutableListOf<String>()
                val assembler = SseStreamAssembler()
                val pendingDeltas = mutableListOf<String>()

                while (!channel.isClosedForRead) {
                    val rawLine = channel.readUTF8Line() ?: break
                    val line = rawLine.trimEnd('\r')

                    when {
                        line.isEmpty() -> {
                            currentEvent = null
                        }

                        line.startsWith(":") -> {
                            sawSseField = true
                        }

                        line.startsWith("id:") || line.startsWith("retry:") -> {
                            sawSseField = true
                        }

                        line.startsWith("event:") -> {
                            sawSseField = true
                            currentEvent = line.removePrefix("event:").trim()
                        }

                        line.startsWith("data:") -> {
                            sawSseField = true
                            val data = line.removePrefix("data:")
                                .let { if (it.startsWith(" ")) it.substring(1) else it }

                            if (data.trim() == "[DONE]") {
                                assembler.finish(pendingDeltas)
                                for (delta in pendingDeltas) {
                                    emit(AgentLlmStreamEvent.TextDelta(delta))
                                }
                                pendingDeltas.clear()
                                break
                            }
                            if (data.isBlank()) {
                                continue
                            }

                            when (val outcome = parseSseData(config.protocol, currentEvent, data)) {
                                is SseChunkOutcome.Error -> {
                                    emit(AgentLlmStreamEvent.Failure(outcome.message))
                                    return@execute
                                }

                                SseChunkOutcome.Done -> {
                                    assembler.onOutcome(outcome, pendingDeltas)
                                    for (delta in pendingDeltas) {
                                        emit(AgentLlmStreamEvent.TextDelta(delta))
                                    }
                                    pendingDeltas.clear()
                                    break
                                }

                                else -> {
                                    assembler.onOutcome(outcome, pendingDeltas)
                                    for (delta in pendingDeltas) {
                                        emit(AgentLlmStreamEvent.TextDelta(delta))
                                    }
                                    pendingDeltas.clear()
                                }
                            }
                        }

                        else -> {
                            if (!sawSseField) {
                                fallbackLines.add(line)
                            }
                        }
                    }
                }

                if (!sawSseField && fallbackLines.isNotEmpty()) {
                    when (val parsed = parseResponse(config.protocol, fallbackLines.joinToString("\n"))) {
                        is AgentLlmResult.Success -> {
                            emit(AgentLlmStreamEvent.TextDelta(parsed.content))
                            emit(AgentLlmStreamEvent.Completed)
                        }

                        is AgentLlmResult.Failure -> {
                            emit(AgentLlmStreamEvent.Failure(parsed.message))
                        }
                    }
                    return@execute
                }

                assembler.finish(pendingDeltas)
                for (delta in pendingDeltas) {
                    emit(AgentLlmStreamEvent.TextDelta(delta))
                }
                pendingDeltas.clear()

                if (assembler.accumulatedText.isBlank()) {
                    emit(AgentLlmStreamEvent.Failure(PARSE_FAILURE_MESSAGE))
                } else {
                    emit(AgentLlmStreamEvent.Completed)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(AgentLlmStreamEvent.Failure(REQUEST_FAILURE_MESSAGE))
        }
    }.flowOn(Dispatchers.IO)

    internal fun validateRequest(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>
    ): AgentLlmResult.Failure? = when {
        config.apiKey.isBlank() -> AgentLlmResult.Failure("API Key is required.")
        config.model.isBlank() -> AgentLlmResult.Failure("Model is required.")
        messages.isEmpty() -> AgentLlmResult.Failure("Messages are required.")
        config.protocol == AgentLlmProtocol.Anthropic && config.maxTokens <= 0 ->
            AgentLlmResult.Failure("Max tokens must be greater than 0.")
        else -> null
    }

    internal fun buildRequest(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>,
        stream: Boolean = false
    ): AgentLlmRequest = when (config.protocol) {
        AgentLlmProtocol.OpenAI -> buildOpenAiRequest(config, messages, stream)
        AgentLlmProtocol.Anthropic -> buildAnthropicRequest(config, messages, stream)
    }

    internal fun parseResponse(
        protocol: AgentLlmProtocol,
        responseText: String
    ): AgentLlmResult = try {
        val response = Json.parseToJsonElement(responseText).jsonObject
        parseVendorError(response) ?: when (protocol) {
            AgentLlmProtocol.OpenAI -> parseOpenAiResponse(response)
            AgentLlmProtocol.Anthropic -> parseAnthropicResponse(response)
        }
    } catch (e: Exception) {
        AgentLlmResult.Failure(PARSE_FAILURE_MESSAGE)
    }

    internal fun parseSseChunk(
        protocol: AgentLlmProtocol,
        eventName: String?,
        data: String
    ): AgentLlmStreamEvent? = when (val outcome = parseSseData(protocol, eventName, data)) {
        is SseChunkOutcome.BlockStart -> outcome.initialText?.let(AgentLlmStreamEvent::TextDelta)
        is SseChunkOutcome.Delta -> AgentLlmStreamEvent.TextDelta(outcome.text)
        is SseChunkOutcome.Snapshot -> AgentLlmStreamEvent.TextDelta(outcome.text)
        SseChunkOutcome.Done -> AgentLlmStreamEvent.Completed
        is SseChunkOutcome.Error -> AgentLlmStreamEvent.Failure(outcome.message)
        SseChunkOutcome.MessageStart,
        is SseChunkOutcome.BlockStop,
        SseChunkOutcome.Ignore -> null
    }

    private fun parseSseData(
        protocol: AgentLlmProtocol,
        eventName: String?,
        data: String
    ): SseChunkOutcome = try {
        val json = Json.parseToJsonElement(data).jsonObject
        val vendorError = parseVendorError(json)
        if (vendorError != null) {
            SseChunkOutcome.Error(vendorError.message ?: REQUEST_FAILURE_MESSAGE)
        } else if (eventName == "error") {
            SseChunkOutcome.Error(REQUEST_FAILURE_MESSAGE)
        } else {
            when (protocol) {
                AgentLlmProtocol.OpenAI -> parseOpenAiSseJson(json)
                AgentLlmProtocol.Anthropic -> parseAnthropicSseJson(eventName, json)
            }
        }
    } catch (e: Exception) {
        SseChunkOutcome.Error(PARSE_FAILURE_MESSAGE)
    }

    private fun parseOpenAiSseJson(json: JsonObject): SseChunkOutcome {
        val firstChoice = json["choices"]
            ?.jsonArray
            ?.firstOrNull()
            ?.jsonObject
            ?: return SseChunkOutcome.Ignore

        val choiceIndex = firstChoice["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
        val deltaObject = firstChoice["delta"]?.jsonObject
        if (deltaObject != null) {
            val deltaText = deltaObject["content"]?.jsonPrimitive?.contentOrNull
            return if (!deltaText.isNullOrEmpty()) {
                SseChunkOutcome.Delta(index = choiceIndex, text = deltaText)
            } else {
                SseChunkOutcome.Ignore
            }
        }

        val fallbackContent = firstChoice["message"]
            ?.jsonObject
            ?.get("content")
            ?.jsonPrimitive
            ?.contentOrNull
        return if (!fallbackContent.isNullOrEmpty()) {
            SseChunkOutcome.Snapshot(fallbackContent)
        } else {
            SseChunkOutcome.Ignore
        }
    }

    private fun parseAnthropicSseJson(eventName: String?, json: JsonObject): SseChunkOutcome {
        val type = json["type"]?.jsonPrimitive?.contentOrNull ?: eventName
        return when (type) {
            "message_start" -> SseChunkOutcome.MessageStart

            "content_block_start" -> {
                val index = json["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                val block = json["content_block"]?.jsonObject
                val isTextBlock = block?.get("type")?.jsonPrimitive?.contentOrNull == "text"
                val initialText = if (isTextBlock) {
                    block["text"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
                } else {
                    null
                }
                SseChunkOutcome.BlockStart(
                    index = index,
                    isTextBlock = isTextBlock,
                    initialText = initialText
                )
            }

            "content_block_delta" -> {
                val index = json["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                val delta = json["delta"]?.jsonObject ?: return SseChunkOutcome.Ignore
                val deltaType = delta["type"]?.jsonPrimitive?.contentOrNull
                if (deltaType == null || deltaType == "text_delta") {
                    val text = delta["text"]?.jsonPrimitive?.contentOrNull
                    if (!text.isNullOrEmpty()) {
                        SseChunkOutcome.Delta(index = index, text = text)
                    } else {
                        SseChunkOutcome.Ignore
                    }
                } else {
                    SseChunkOutcome.Ignore
                }
            }

            "content_block_stop" -> {
                val index = json["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                SseChunkOutcome.BlockStop(index = index)
            }

            "message_stop" -> SseChunkOutcome.Done

            "message" -> {
                val fullText = json["content"]?.jsonArray?.mergeAnthropicTextBlocks()
                if (!fullText.isNullOrEmpty()) SseChunkOutcome.Snapshot(fullText) else SseChunkOutcome.Ignore
            }

            else -> SseChunkOutcome.Ignore
        }
    }

    private fun parseVendorErrorText(responseText: String): String? = try {
        val json = Json.parseToJsonElement(responseText).jsonObject
        parseVendorError(json)?.message
    } catch (e: Exception) {
        null
    }

    private fun buildOpenAiRequest(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>,
        stream: Boolean
    ) = AgentLlmRequest(
        url = endpointUrl(config.baseUrl, OPENAI_BASE_URL, OPENAI_ENDPOINT),
        headers = mapOf("Authorization" to "Bearer ${config.apiKey}"),
        body = buildJsonObject {
            put("model", config.model)
            put("messages", buildMessagesArray(messages))
            if (stream) {
                put("stream", true)
            }
        }
    )

    private fun buildAnthropicRequest(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>,
        stream: Boolean
    ): AgentLlmRequest {
        val systemContent = messages
            .filter { it.role == AgentLlmRole.System }
            .map { it.content.trim() }
            .filter { it.isNotBlank() }
            .joinToString(separator = "\n\n")
            .trim()
        val bodyMessages = messages.filterNot { it.role == AgentLlmRole.System }

        return AgentLlmRequest(
            url = endpointUrl(config.baseUrl, ANTHROPIC_BASE_URL, ANTHROPIC_ENDPOINT),
            headers = mapOf(
                "x-api-key" to config.apiKey,
                "anthropic-version" to ANTHROPIC_VERSION
            ),
            body = buildJsonObject {
                put("model", config.model)
                put("max_tokens", config.maxTokens)
                if (systemContent.isNotBlank()) {
                    put("system", systemContent)
                }
                put("messages", buildMessagesArray(bodyMessages))
                if (stream) {
                    put("stream", true)
                }
            }
        )
    }

    private fun buildMessagesArray(messages: List<AgentLlmMessage>): JsonArray = buildJsonArray {
        messages.forEach { message ->
            add(buildJsonObject {
                put("role", message.role.apiValue)
                put("content", message.content)
            })
        }
    }

    private fun endpointUrl(baseUrl: String, defaultBaseUrl: String, endpoint: String): String {
        val root = baseUrl.ifBlank { defaultBaseUrl }.trimEnd('/')
        val endpointPath = if (root.endsWith("/v1") && endpoint.startsWith("/v1/")) {
            endpoint.removePrefix("/v1")
        } else {
            endpoint
        }
        return root + endpointPath
    }

    private fun parseVendorError(response: JsonObject): AgentLlmResult.Failure? {
        val message = when (val error = response["error"]) {
            is JsonObject -> error["message"]?.jsonPrimitive?.contentOrNull
            is JsonPrimitive -> error.contentOrNull
            else -> null
        }
        return message?.let { AgentLlmResult.Failure(it) }
    }

    private fun parseOpenAiResponse(response: JsonObject): AgentLlmResult {
        val content = response["choices"]
            ?.jsonArray
            ?.firstOrNull()
            ?.jsonObject
            ?.get("message")
            ?.jsonObject
            ?.get("content")
            ?.jsonPrimitive
            ?.contentOrNull

        return if (content.isNullOrBlank()) {
            AgentLlmResult.Failure(PARSE_FAILURE_MESSAGE)
        } else {
            AgentLlmResult.Success(content)
        }
    }

    private fun parseAnthropicResponse(response: JsonObject): AgentLlmResult {
        val content = response["content"]
            ?.jsonArray
            ?.mergeAnthropicTextBlocks()

        return if (content.isNullOrBlank()) {
            AgentLlmResult.Failure(PARSE_FAILURE_MESSAGE)
        } else {
            AgentLlmResult.Success(content)
        }
    }

    private fun JsonArray.mergeAnthropicTextBlocks(): String? {
        val textBlocks = mapNotNull { item ->
            val obj = item.jsonObject
            if (obj["type"]?.jsonPrimitive?.contentOrNull == "text") {
                obj["text"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        }
        if (textBlocks.isEmpty()) return null
        if (textBlocks.size == 1) return textBlocks.first()

        val assembler = SseStreamAssembler()
        val sink = mutableListOf<String>()
        textBlocks.forEachIndexed { index, text ->
            assembler.onOutcome(
                SseChunkOutcome.BlockStart(index = index, isTextBlock = true, initialText = text),
                sink
            )
            assembler.onOutcome(SseChunkOutcome.BlockStop(index = index), sink)
        }
        assembler.finish(sink)
        return assembler.accumulatedText.ifEmpty { null }
    }
}

private const val DEFAULT_MAX_TOKENS = 32_000
