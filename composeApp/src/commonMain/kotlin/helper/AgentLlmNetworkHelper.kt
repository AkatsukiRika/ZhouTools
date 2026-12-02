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

private sealed interface SseChunkOutcome {
    data class Delta(val text: String) : SseChunkOutcome
    data object Ignore : SseChunkOutcome
    data object Done : SseChunkOutcome
    data class Error(val message: String) : SseChunkOutcome
}

object AgentLlmNetworkHelper {
    private const val OPENAI_BASE_URL = "https://api.openai.com"
    private const val OPENAI_ENDPOINT = "/v1/chat/completions"
    private const val ANTHROPIC_BASE_URL = "https://api.anthropic.com"
    private const val ANTHROPIC_ENDPOINT = "/v1/messages"
    private const val ANTHROPIC_VERSION = "2023-06-01"
    private const val REQUEST_FAILURE_MESSAGE = "LLM request failed."
    private const val PARSE_FAILURE_MESSAGE = "Failed to parse LLM response."
    private const val REQUEST_TIMEOUT_MILLIS = 300_000L
    private const val CONNECT_TIMEOUT_MILLIS = 30_000L
    private const val SOCKET_TIMEOUT_MILLIS = 120_000L

    @OptIn(ExperimentalSerializationApi::class)
    private val httpClient = HttpClient {
        install(HttpTimeout) {
            requestTimeoutMillis = REQUEST_TIMEOUT_MILLIS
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
                val accumulatedText = StringBuilder()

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
                                break
                            }
                            if (data.isBlank()) {
                                continue
                            }

                            when (val outcome = parseSseData(config.protocol, currentEvent, data)) {
                                is SseChunkOutcome.Delta -> {
                                    accumulatedText.append(outcome.text)
                                    emit(AgentLlmStreamEvent.TextDelta(outcome.text))
                                }

                                SseChunkOutcome.Ignore -> Unit

                                SseChunkOutcome.Done -> {
                                    break
                                }

                                is SseChunkOutcome.Error -> {
                                    emit(AgentLlmStreamEvent.Failure(outcome.message))
                                    return@execute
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

                if (accumulatedText.toString().isBlank()) {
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
        is SseChunkOutcome.Delta -> AgentLlmStreamEvent.TextDelta(outcome.text)
        SseChunkOutcome.Ignore -> null
        SseChunkOutcome.Done -> AgentLlmStreamEvent.Completed
        is SseChunkOutcome.Error -> AgentLlmStreamEvent.Failure(outcome.message)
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

        val deltaObject = firstChoice["delta"]?.jsonObject
        if (deltaObject != null) {
            val deltaText = deltaObject["content"]?.jsonPrimitive?.contentOrNull
            return if (!deltaText.isNullOrEmpty()) {
                SseChunkOutcome.Delta(deltaText)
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
            SseChunkOutcome.Delta(fallbackContent)
        } else {
            SseChunkOutcome.Ignore
        }
    }

    private fun parseAnthropicSseJson(eventName: String?, json: JsonObject): SseChunkOutcome {
        val type = json["type"]?.jsonPrimitive?.contentOrNull ?: eventName
        return when (type) {
            "content_block_delta" -> {
                val delta = json["delta"]?.jsonObject ?: return SseChunkOutcome.Ignore
                val deltaType = delta["type"]?.jsonPrimitive?.contentOrNull
                if (deltaType == null || deltaType == "text_delta") {
                    val text = delta["text"]?.jsonPrimitive?.contentOrNull
                    if (!text.isNullOrEmpty()) SseChunkOutcome.Delta(text) else SseChunkOutcome.Ignore
                } else {
                    SseChunkOutcome.Ignore
                }
            }

            "content_block_start" -> {
                val block = json["content_block"]?.jsonObject ?: return SseChunkOutcome.Ignore
                if (block["type"]?.jsonPrimitive?.contentOrNull == "text") {
                    val initialText = block["text"]?.jsonPrimitive?.contentOrNull
                    if (!initialText.isNullOrEmpty()) SseChunkOutcome.Delta(initialText) else SseChunkOutcome.Ignore
                } else {
                    SseChunkOutcome.Ignore
                }
            }

            "message_stop" -> SseChunkOutcome.Done

            "message" -> {
                val fullText = json["content"]?.jsonArray?.firstTextContent()
                if (!fullText.isNullOrEmpty()) SseChunkOutcome.Delta(fullText) else SseChunkOutcome.Ignore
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
            ?.firstTextContent()

        return if (content.isNullOrBlank()) {
            AgentLlmResult.Failure(PARSE_FAILURE_MESSAGE)
        } else {
            AgentLlmResult.Success(content)
        }
    }

    private fun JsonArray.firstTextContent(): String? {
        firstOrNull { item ->
            item.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "text"
        }?.let { item ->
            return item.jsonObject["text"]?.jsonPrimitive?.contentOrNull
        }

        return null
    }
}

private const val DEFAULT_MAX_TOKENS = 1024
