package helper

import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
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

internal data class AgentLlmRequest(
    val url: String,
    val headers: Map<String, String>,
    val body: JsonObject
)

object AgentLlmNetworkHelper {
    private const val OPENAI_BASE_URL = "https://api.openai.com"
    private const val OPENAI_ENDPOINT = "/v1/chat/completions"
    private const val ANTHROPIC_BASE_URL = "https://api.anthropic.com"
    private const val ANTHROPIC_ENDPOINT = "/v1/messages"
    private const val ANTHROPIC_VERSION = "2023-06-01"
    private const val PARSE_FAILURE_MESSAGE = "Failed to parse LLM response."

    @OptIn(ExperimentalSerializationApi::class)
    private val httpClient = HttpClient {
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
            val request = buildRequest(config, messages)
            val responseText = client.post(request.url) {
                contentType(ContentType.Application.Json)
                request.headers.forEach { (key, value) -> header(key, value) }
                setBody(request.body)
            }.bodyAsText()

            parseResponse(config.protocol, responseText)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AgentLlmResult.Failure("LLM request failed.")
        }
    }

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
        messages: List<AgentLlmMessage>
    ): AgentLlmRequest = when (config.protocol) {
        AgentLlmProtocol.OpenAI -> buildOpenAiRequest(config, messages)
        AgentLlmProtocol.Anthropic -> buildAnthropicRequest(config, messages)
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

    private fun buildOpenAiRequest(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>
    ) = AgentLlmRequest(
        url = endpointUrl(config.baseUrl, OPENAI_BASE_URL, OPENAI_ENDPOINT),
        headers = mapOf("Authorization" to "Bearer ${config.apiKey}"),
        body = buildJsonObject {
            put("model", config.model)
            put("messages", buildMessagesArray(messages))
        }
    )

    private fun buildAnthropicRequest(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>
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
            is JsonObject -> error["message"]?.jsonPrimitive?.content
            is JsonPrimitive -> error.content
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
            ?.content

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
            item.jsonObject["type"]?.jsonPrimitive?.content == "text"
        }?.let { item ->
            return item.jsonObject["text"]?.jsonPrimitive?.content
        }

        return null
    }
}

private const val DEFAULT_MAX_TOKENS = 1024
