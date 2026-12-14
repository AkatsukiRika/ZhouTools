package helper

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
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
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

enum class AgentLlmRole(val apiValue: String) {
    System("system"),
    User("user"),
    Assistant("assistant")
}

enum class AgentLlmErrorType {
    Unauthorized,
    NotQualified,
    PayloadTooLarge,
    RateLimited,
    ServiceUnavailable,
    InvalidRequest,
    UpstreamError,
    Network,
    ParseError,
    Unknown
}

data class AgentLlmConfig(
    val token: String,
    val modelId: String,
    val baseUrl: String = NetworkHelper.DEFAULT_SERVER_BASE_URL,
    val maxTokens: Int? = null
)

data class AgentLlmMessage(
    val role: AgentLlmRole,
    val content: String
)

data class AgentRemoteModel(
    val id: String,
    val displayName: String,
    val description: String = ""
)

sealed interface AgentModelsResult {
    data class Success(
        val isAiQualified: Boolean,
        val models: List<AgentRemoteModel>
    ) : AgentModelsResult

    data class Failure(
        val message: String?,
        val type: AgentLlmErrorType = AgentLlmErrorType.Unknown
    ) : AgentModelsResult
}

sealed interface AgentLlmResult {
    data class Success(val content: String) : AgentLlmResult
    data class Failure(
        val message: String?,
        val type: AgentLlmErrorType = AgentLlmErrorType.Unknown
    ) : AgentLlmResult
}

sealed interface AgentLlmStreamEvent {
    data class TextDelta(val delta: String) : AgentLlmStreamEvent
    data object Completed : AgentLlmStreamEvent
    data class Failure(
        val message: String?,
        val type: AgentLlmErrorType = AgentLlmErrorType.Unknown
    ) : AgentLlmStreamEvent
}

internal data class AgentLlmRequest(
    val url: String,
    val headers: Map<String, String>,
    val body: JsonObject
)

object AgentLlmNetworkHelper {
    private const val MODELS_ENDPOINT = "/api/agent/models"
    private const val CHAT_ENDPOINT = "/api/agent/chat"

    private const val KEY_CODE = "code"
    private const val KEY_MESSAGE = "message"
    private const val KEY_DATA = "data"
    private const val KEY_IS_AI_QUALIFIED = "is_ai_qualified"
    private const val KEY_MODELS = "models"
    private const val KEY_ID = "id"
    private const val KEY_DISPLAY_NAME = "display_name"
    private const val KEY_DESCRIPTION = "description"
    private const val KEY_CONTENT = "content"
    private const val KEY_TEXT = "text"

    private const val CODE_SUCCESS = 0
    private const val CODE_UNQUALIFIED = 2
    private const val CODE_UNAUTHORIZED = 401
    private const val CODE_TOO_MANY_REQUESTS = 429

    private const val EVENT_DELTA = "delta"
    private const val EVENT_DONE = "done"
    private const val EVENT_ERROR = "error"

    internal const val LOGIN_REQUIRED_MESSAGE = "Please log in to use Agent."
    internal const val SESSION_EXPIRED_MESSAGE = "Session expired. Please log in again."
    internal const val NOT_QUALIFIED_MESSAGE = "Your account is not qualified to use AI features."
    internal const val PAYLOAD_TOO_LARGE_MESSAGE = "Conversation is too long. Please start a new chat."
    internal const val RATE_LIMITED_MESSAGE = "Too many requests. Please try again later."
    internal const val SERVICE_UNAVAILABLE_MESSAGE = "AI service is not configured on the server."
    internal const val INVALID_REQUEST_MESSAGE = "Invalid request."
    internal const val UPSTREAM_ERROR_MESSAGE = "Upstream AI service error. Please try again later."
    internal const val REQUEST_FAILURE_MESSAGE = "LLM request failed."
    internal const val PARSE_FAILURE_MESSAGE = "Failed to parse LLM response."

    private const val CONNECT_TIMEOUT_MILLIS = 30_000L
    private const val MODELS_TIMEOUT_MILLIS = 30_000L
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

    suspend fun fetchModels(
        token: String,
        baseUrl: String = NetworkHelper.getBaseUrl()
    ): AgentModelsResult = fetchModels(token = token, baseUrl = baseUrl, client = httpClient)

    internal suspend fun fetchModels(
        token: String,
        baseUrl: String,
        client: HttpClient
    ): AgentModelsResult {
        val trimmedToken = token.trim()
        if (trimmedToken.isEmpty()) {
            return AgentModelsResult.Failure(
                message = LOGIN_REQUIRED_MESSAGE,
                type = AgentLlmErrorType.Unauthorized
            )
        }

        return withContext(Dispatchers.IO) {
            try {
                val response = client.get(buildModelsUrl(baseUrl)) {
                    header(HttpHeaders.Authorization, trimmedToken)
                    timeout {
                        requestTimeoutMillis = MODELS_TIMEOUT_MILLIS
                        socketTimeoutMillis = MODELS_TIMEOUT_MILLIS
                    }
                }
                parseModelsResponse(response.status.value, response.bodyAsText())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AgentModelsResult.Failure(
                    message = REQUEST_FAILURE_MESSAGE,
                    type = AgentLlmErrorType.Network
                )
            }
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

        return withContext(Dispatchers.IO) {
            try {
                val request = buildChatRequest(config, messages, stream = false)
                val response = client.post(request.url) {
                    contentType(ContentType.Application.Json)
                    request.headers.forEach { (key, value) -> header(key, value) }
                    setBody(request.body)
                }
                parseChatResponse(response.status.value, response.bodyAsText())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AgentLlmResult.Failure(
                    message = REQUEST_FAILURE_MESSAGE,
                    type = AgentLlmErrorType.Network
                )
            }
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
            emit(AgentLlmStreamEvent.Failure(failure.message, failure.type))
            return@flow
        }

        val request = buildChatRequest(config, messages, stream = true)
        try {
            client.preparePost(request.url) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, ContentType.Text.EventStream.toString())
                request.headers.forEach { (key, value) -> header(key, value) }
                setBody(request.body)
            }.execute { response ->
                if (!response.status.isSuccess()) {
                    val failure = parseErrorResponse(response.status.value, response.bodyAsText())
                    emit(AgentLlmStreamEvent.Failure(failure.message, failure.type))
                    return@execute
                }

                val responseContentType = response.contentType()?.withoutParameters()
                if (responseContentType == ContentType.Application.Json) {
                    when (val parsed = parseChatResponse(response.status.value, response.bodyAsText())) {
                        is AgentLlmResult.Success -> {
                            emit(AgentLlmStreamEvent.TextDelta(parsed.content))
                            emit(AgentLlmStreamEvent.Completed)
                        }

                        is AgentLlmResult.Failure -> {
                            emit(AgentLlmStreamEvent.Failure(parsed.message, parsed.type))
                        }
                    }
                    return@execute
                }

                val channel = response.bodyAsChannel()
                var currentEvent: String? = null
                val dataLines = mutableListOf<String>()
                var sawSseField = false
                var hasVisibleText = false
                var streamFailed = false
                var streamCompleted = false
                val fallbackLines = mutableListOf<String>()

                suspend fun dispatchBufferedEvent() {
                    if (currentEvent == null && dataLines.isEmpty()) return
                    val eventName = currentEvent
                    val payload = dataLines.joinToString("\n")
                    currentEvent = null
                    dataLines.clear()

                    if (eventName != EVENT_DONE && eventName != EVENT_ERROR && payload.isBlank()) {
                        return
                    }

                    when (val event = parseSseEvent(eventName, payload)) {
                        is AgentLlmStreamEvent.TextDelta -> {
                            if (event.delta.isNotEmpty()) {
                                if (event.delta.isNotBlank()) {
                                    hasVisibleText = true
                                }
                                emit(event)
                            }
                        }

                        AgentLlmStreamEvent.Completed -> {
                            streamCompleted = true
                        }

                        is AgentLlmStreamEvent.Failure -> {
                            streamFailed = true
                            emit(event)
                        }

                        null -> Unit
                    }
                }

                while (!channel.isClosedForRead && !streamFailed && !streamCompleted) {
                    val rawLine = channel.readUTF8Line() ?: break
                    val line = rawLine.trimEnd('\r')

                    when {
                        line.isEmpty() -> {
                            dispatchBufferedEvent()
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
                            dataLines.add(data)
                        }

                        else -> {
                            if (!sawSseField) {
                                fallbackLines.add(line)
                            }
                        }
                    }
                }

                if (!streamFailed && !streamCompleted) {
                    dispatchBufferedEvent()
                }

                if (streamFailed) {
                    return@execute
                }

                if (!sawSseField && fallbackLines.isNotEmpty()) {
                    when (val parsed = parseChatResponse(response.status.value, fallbackLines.joinToString("\n"))) {
                        is AgentLlmResult.Success -> {
                            emit(AgentLlmStreamEvent.TextDelta(parsed.content))
                            emit(AgentLlmStreamEvent.Completed)
                        }

                        is AgentLlmResult.Failure -> {
                            emit(AgentLlmStreamEvent.Failure(parsed.message, parsed.type))
                        }
                    }
                    return@execute
                }

                if (hasVisibleText) {
                    emit(AgentLlmStreamEvent.Completed)
                } else {
                    emit(AgentLlmStreamEvent.Failure(PARSE_FAILURE_MESSAGE, AgentLlmErrorType.ParseError))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(AgentLlmStreamEvent.Failure(REQUEST_FAILURE_MESSAGE, AgentLlmErrorType.Network))
        }
    }.flowOn(Dispatchers.IO)

    internal fun validateRequest(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>
    ): AgentLlmResult.Failure? = when {
        config.token.isBlank() -> AgentLlmResult.Failure(
            message = LOGIN_REQUIRED_MESSAGE,
            type = AgentLlmErrorType.Unauthorized
        )

        config.modelId.isBlank() -> AgentLlmResult.Failure(
            message = "Model is required.",
            type = AgentLlmErrorType.InvalidRequest
        )

        messages.isEmpty() -> AgentLlmResult.Failure(
            message = "Messages are required.",
            type = AgentLlmErrorType.InvalidRequest
        )

        messages.any { it.content.isBlank() } -> AgentLlmResult.Failure(
            message = "Message content must not be blank.",
            type = AgentLlmErrorType.InvalidRequest
        )

        messages.none { it.role != AgentLlmRole.System } -> AgentLlmResult.Failure(
            message = "At least one user or assistant message is required.",
            type = AgentLlmErrorType.InvalidRequest
        )

        config.maxTokens != null && config.maxTokens <= 0 -> AgentLlmResult.Failure(
            message = "Max tokens must be greater than 0.",
            type = AgentLlmErrorType.InvalidRequest
        )

        else -> null
    }

    internal fun buildModelsUrl(baseUrl: String): String =
        normalizeBaseUrl(baseUrl) + MODELS_ENDPOINT

    internal fun buildChatRequest(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>,
        stream: Boolean = true
    ): AgentLlmRequest = AgentLlmRequest(
        url = normalizeBaseUrl(config.baseUrl) + CHAT_ENDPOINT,
        headers = mapOf(HttpHeaders.Authorization to config.token.trim()),
        body = buildJsonObject {
            put("model_id", config.modelId.trim())
            put("stream", stream)
            config.maxTokens?.let { put("max_tokens", it) }
            put("messages", buildMessagesArray(messages))
        }
    )

    internal fun parseModelsResponse(
        httpStatusCode: Int,
        responseText: String
    ): AgentModelsResult {
        if (httpStatusCode !in 200..299) {
            val error = parseErrorResponse(httpStatusCode, responseText)
            return AgentModelsResult.Failure(error.message, error.type)
        }

        return try {
            val response = Json.parseToJsonElement(responseText).jsonObject
            val code = response[KEY_CODE]?.jsonPrimitive?.intOrNull
            if (code != CODE_SUCCESS) {
                val error = mapServerError(
                    httpStatusCode = httpStatusCode,
                    businessCode = code,
                    serverMessage = response[KEY_MESSAGE]?.jsonPrimitive?.contentOrNull
                )
                return AgentModelsResult.Failure(error.message, error.type)
            }

            val data = response[KEY_DATA]?.jsonObject
                ?: return AgentModelsResult.Failure(PARSE_FAILURE_MESSAGE, AgentLlmErrorType.ParseError)
            val isAiQualified = data[KEY_IS_AI_QUALIFIED]?.jsonPrimitive?.booleanOrNull
                ?: return AgentModelsResult.Failure(PARSE_FAILURE_MESSAGE, AgentLlmErrorType.ParseError)
            val modelsArray = data[KEY_MODELS]?.jsonArray
                ?: return AgentModelsResult.Failure(PARSE_FAILURE_MESSAGE, AgentLlmErrorType.ParseError)

            val models = modelsArray.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val id = obj[KEY_ID]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val displayName = obj[KEY_DISPLAY_NAME]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (id.isNotEmpty() && displayName.isNotEmpty()) {
                    val description = (obj[KEY_DESCRIPTION] as? JsonPrimitive)
                        ?.takeIf { it.isString }?.content?.trim().orEmpty()
                    AgentRemoteModel(id = id, displayName = displayName, description = description)
                } else {
                    null
                }
            }

            if (models.isEmpty()) {
                AgentModelsResult.Failure(PARSE_FAILURE_MESSAGE, AgentLlmErrorType.ParseError)
            } else {
                AgentModelsResult.Success(
                    isAiQualified = isAiQualified,
                    models = models
                )
            }
        } catch (e: Exception) {
            AgentModelsResult.Failure(PARSE_FAILURE_MESSAGE, AgentLlmErrorType.ParseError)
        }
    }

    internal fun parseChatResponse(
        httpStatusCode: Int,
        responseText: String
    ): AgentLlmResult {
        if (httpStatusCode !in 200..299) {
            return parseErrorResponse(httpStatusCode, responseText)
        }

        return try {
            val response = Json.parseToJsonElement(responseText).jsonObject
            val code = response[KEY_CODE]?.jsonPrimitive?.intOrNull
            if (code != CODE_SUCCESS) {
                return mapServerError(
                    httpStatusCode = httpStatusCode,
                    businessCode = code,
                    serverMessage = response[KEY_MESSAGE]?.jsonPrimitive?.contentOrNull
                )
            }

            val content = response[KEY_DATA]
                ?.jsonObject
                ?.get(KEY_CONTENT)
                ?.jsonPrimitive
                ?.contentOrNull

            if (content.isNullOrBlank()) {
                AgentLlmResult.Failure(PARSE_FAILURE_MESSAGE, AgentLlmErrorType.ParseError)
            } else {
                AgentLlmResult.Success(content)
            }
        } catch (e: Exception) {
            AgentLlmResult.Failure(PARSE_FAILURE_MESSAGE, AgentLlmErrorType.ParseError)
        }
    }

    internal fun parseErrorResponse(
        httpStatusCode: Int,
        responseText: String
    ): AgentLlmResult.Failure {
        val parsed = runCatching {
            Json.parseToJsonElement(responseText).jsonObject
        }.getOrNull()

        val businessCode = parsed?.get(KEY_CODE)?.jsonPrimitive?.intOrNull
        val serverMessage = parsed?.get(KEY_MESSAGE)?.jsonPrimitive?.contentOrNull
        return mapServerError(
            httpStatusCode = httpStatusCode,
            businessCode = businessCode,
            serverMessage = serverMessage
        )
    }

    internal fun parseSseEvent(
        eventName: String?,
        data: String
    ): AgentLlmStreamEvent? = when (eventName) {
        EVENT_DONE -> AgentLlmStreamEvent.Completed

        EVENT_ERROR -> {
            val message = runCatching {
                Json.parseToJsonElement(data)
                    .jsonObject[KEY_MESSAGE]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
            }.getOrNull()
            AgentLlmStreamEvent.Failure(
                message = message ?: REQUEST_FAILURE_MESSAGE,
                type = AgentLlmErrorType.UpstreamError
            )
        }

        EVENT_DELTA, null -> {
            if (data.isBlank()) {
                null
            } else {
                try {
                    val json = Json.parseToJsonElement(data).jsonObject
                    val text = json[KEY_TEXT]?.jsonPrimitive?.contentOrNull
                    if (!text.isNullOrEmpty()) {
                        AgentLlmStreamEvent.TextDelta(text)
                    } else {
                        null
                    }
                } catch (e: Exception) {
                    AgentLlmStreamEvent.Failure(PARSE_FAILURE_MESSAGE, AgentLlmErrorType.ParseError)
                }
            }
        }

        else -> null
    }

    private fun mapServerError(
        httpStatusCode: Int,
        businessCode: Int?,
        serverMessage: String?
    ): AgentLlmResult.Failure {
        val type = when {
            httpStatusCode == 401 || businessCode == CODE_UNAUTHORIZED -> AgentLlmErrorType.Unauthorized
            httpStatusCode == 403 || businessCode == CODE_UNQUALIFIED -> AgentLlmErrorType.NotQualified
            httpStatusCode == 413 -> AgentLlmErrorType.PayloadTooLarge
            httpStatusCode == 429 || businessCode == CODE_TOO_MANY_REQUESTS -> AgentLlmErrorType.RateLimited
            httpStatusCode == 503 -> AgentLlmErrorType.ServiceUnavailable
            httpStatusCode == 400 || httpStatusCode == 405 -> AgentLlmErrorType.InvalidRequest
            httpStatusCode == 502 || httpStatusCode == 504 -> AgentLlmErrorType.UpstreamError
            else -> AgentLlmErrorType.Unknown
        }
        val normalizedMessage = serverMessage?.trim()?.takeIf { it.isNotEmpty() }
            ?: defaultMessageForErrorType(type)
        return AgentLlmResult.Failure(
            message = normalizedMessage,
            type = type
        )
    }

    internal fun defaultMessageForErrorType(type: AgentLlmErrorType): String = when (type) {
        AgentLlmErrorType.Unauthorized -> SESSION_EXPIRED_MESSAGE
        AgentLlmErrorType.NotQualified -> NOT_QUALIFIED_MESSAGE
        AgentLlmErrorType.PayloadTooLarge -> PAYLOAD_TOO_LARGE_MESSAGE
        AgentLlmErrorType.RateLimited -> RATE_LIMITED_MESSAGE
        AgentLlmErrorType.ServiceUnavailable -> SERVICE_UNAVAILABLE_MESSAGE
        AgentLlmErrorType.InvalidRequest -> INVALID_REQUEST_MESSAGE
        AgentLlmErrorType.UpstreamError -> UPSTREAM_ERROR_MESSAGE
        AgentLlmErrorType.Network -> REQUEST_FAILURE_MESSAGE
        AgentLlmErrorType.ParseError -> PARSE_FAILURE_MESSAGE
        AgentLlmErrorType.Unknown -> REQUEST_FAILURE_MESSAGE
    }

    private fun buildMessagesArray(messages: List<AgentLlmMessage>): JsonArray = buildJsonArray {
        messages.forEach { message ->
            add(buildJsonObject {
                put("role", message.role.apiValue)
                put("content", message.content)
            })
        }
    }

    private fun normalizeBaseUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return trimmed.ifEmpty { NetworkHelper.DEFAULT_SERVER_BASE_URL }
    }
}
