# Agent LLM Network Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a Kotlin Multiplatform Agent LLM network helper that supports configurable OpenAI and Anthropic compatible APIs.

**Architecture:** Add one focused helper file under `commonMain/kotlin/helper` containing public config/message/result types plus the Ktor-backed network call. Keep request construction and response parsing in internal pure functions so common tests can validate protocol behavior without real network calls or API keys.

**Tech Stack:** Kotlin Multiplatform, Ktor client, kotlinx.serialization JSON, kotlin.test.

---

## File Structure

- Create: `composeApp/src/commonMain/kotlin/helper/AgentLlmNetworkHelper.kt`
  - Responsibility: public LLM config/message/result API, OpenAI/Anthropic request building, Ktor request execution, response parsing, and error normalization.
- Create: `composeApp/src/commonTest/kotlin/helper/AgentLlmNetworkHelperTest.kt`
  - Responsibility: common tests for validation, request URL/header/body mapping, and response parsing.
- No UI files change in this plan.
- No settings persistence files change in this plan.

---

### Task 1: Add Failing Common Tests

**Files:**
- Create: `composeApp/src/commonTest/kotlin/helper/AgentLlmNetworkHelperTest.kt`

- [ ] **Step 1: Write the failing test file**

Create `composeApp/src/commonTest/kotlin/helper/AgentLlmNetworkHelperTest.kt` with:

```kotlin
package helper

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class AgentLlmNetworkHelperTest {

    @Test
    fun openAiRequestUsesChatCompletionsEndpointAndBearerAuth() {
        val request = AgentLlmNetworkHelper.buildRequest(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.OpenAI,
                apiKey = "openai-key",
                baseUrl = "https://example.com/",
                model = "gpt-test"
            ),
            messages = listOf(
                AgentLlmMessage(role = AgentLlmRole.System, content = "Be concise."),
                AgentLlmMessage(role = AgentLlmRole.User, content = "Hello")
            )
        )

        assertEquals("https://example.com/v1/chat/completions", request.url)
        assertEquals("Bearer openai-key", request.headers["Authorization"])
        assertEquals("gpt-test", request.body["model"]?.jsonPrimitive?.content)
        assertEquals("system", request.body["messages"]?.jsonArray?.get(0)?.jsonObject?.get("role")?.jsonPrimitive?.content)
        assertEquals("Hello", request.body["messages"]?.jsonArray?.get(1)?.jsonObject?.get("content")?.jsonPrimitive?.content)
    }

    @Test
    fun anthropicRequestUsesMessagesEndpointApiKeyHeaderAndTopLevelSystem() {
        val request = AgentLlmNetworkHelper.buildRequest(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.Anthropic,
                apiKey = "anthropic-key",
                baseUrl = "https://anthropic.example",
                model = "claude-test",
                maxTokens = 512
            ),
            messages = listOf(
                AgentLlmMessage(role = AgentLlmRole.System, content = "Use short answers."),
                AgentLlmMessage(role = AgentLlmRole.User, content = "Hello"),
                AgentLlmMessage(role = AgentLlmRole.Assistant, content = "Hi")
            )
        )

        assertEquals("https://anthropic.example/v1/messages", request.url)
        assertEquals("anthropic-key", request.headers["x-api-key"])
        assertEquals("2023-06-01", request.headers["anthropic-version"])
        assertEquals("claude-test", request.body["model"]?.jsonPrimitive?.content)
        assertEquals("512", request.body["max_tokens"]?.jsonPrimitive?.content)
        assertEquals("Use short answers.", request.body["system"]?.jsonPrimitive?.content)
        assertEquals(2, request.body["messages"]?.jsonArray?.size)
        assertEquals("user", request.body["messages"]?.jsonArray?.get(0)?.jsonObject?.get("role")?.jsonPrimitive?.content)
    }

    @Test
    fun parseOpenAiResponseReturnsFirstChoiceMessageContent() {
        val response = """
            {
              "choices": [
                {
                  "message": {
                    "role": "assistant",
                    "content": "OpenAI answer"
                  }
                }
              ]
            }
        """.trimIndent()

        val result = AgentLlmNetworkHelper.parseResponse(AgentLlmProtocol.OpenAI, response)

        assertIs<AgentLlmResult.Success>(result)
        assertEquals("OpenAI answer", result.content)
    }

    @Test
    fun parseAnthropicResponseReturnsFirstTextContent() {
        val response = """
            {
              "content": [
                {
                  "type": "text",
                  "text": "Anthropic answer"
                }
              ]
            }
        """.trimIndent()

        val result = AgentLlmNetworkHelper.parseResponse(AgentLlmProtocol.Anthropic, response)

        assertIs<AgentLlmResult.Success>(result)
        assertEquals("Anthropic answer", result.content)
    }

    @Test
    fun vendorErrorMessageBecomesFailure() {
        val response = """
            {
              "error": {
                "message": "Invalid API key"
              }
            }
        """.trimIndent()

        val result = AgentLlmNetworkHelper.parseResponse(AgentLlmProtocol.OpenAI, response)

        assertIs<AgentLlmResult.Failure>(result)
        assertEquals("Invalid API key", result.message)
    }

    @Test
    fun validationFailsBeforeBuildingRequest() {
        val result = AgentLlmNetworkHelper.validateRequest(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.OpenAI,
                apiKey = "",
                model = "gpt-test"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hello"))
        )

        assertIs<AgentLlmResult.Failure>(result)
        assertEquals("API Key is required.", result.message)
    }

    @Test
    fun malformedResponseBecomesFailure() {
        val result = AgentLlmNetworkHelper.parseResponse(AgentLlmProtocol.OpenAI, """{"choices":[]}""")

        assertIs<AgentLlmResult.Failure>(result)
        assertEquals("Failed to parse LLM response.", result.message)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run:

```bash
./gradlew :composeApp:testDebugUnitTest --tests helper.AgentLlmNetworkHelperTest
```

Expected: FAIL with unresolved references such as `AgentLlmNetworkHelper`, `AgentLlmConfig`, and `AgentLlmProtocol`.

---

### Task 2: Implement Agent LLM Network Helper

**Files:**
- Create: `composeApp/src/commonMain/kotlin/helper/AgentLlmNetworkHelper.kt`
- Test: `composeApp/src/commonTest/kotlin/helper/AgentLlmNetworkHelperTest.kt`

- [ ] **Step 1: Add the helper implementation**

Create `composeApp/src/commonMain/kotlin/helper/AgentLlmNetworkHelper.kt` with:

```kotlin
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

enum class AgentLlmProtocol {
    OpenAI,
    Anthropic
}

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
    private const val HEADER_AUTHORIZATION = "Authorization"
    private const val HEADER_ANTHROPIC_API_KEY = "x-api-key"
    private const val HEADER_ANTHROPIC_VERSION = "anthropic-version"
    private const val ANTHROPIC_VERSION = "2023-06-01"
    private const val OPEN_AI_BASE_URL = "https://api.openai.com"
    private const val ANTHROPIC_BASE_URL = "https://api.anthropic.com"
    private const val OPEN_AI_ENDPOINT = "/v1/chat/completions"
    private const val ANTHROPIC_ENDPOINT = "/v1/messages"
    private const val ERROR_API_KEY_REQUIRED = "API Key is required."
    private const val ERROR_MODEL_REQUIRED = "Model is required."
    private const val ERROR_MESSAGES_REQUIRED = "Messages are required."
    private const val ERROR_PARSE_RESPONSE = "Failed to parse LLM response."
    private const val ERROR_REQUEST_FAILED = "LLM request failed."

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
    ): AgentLlmResult {
        validateRequest(config, messages)?.let {
            return it
        }

        return try {
            val request = buildRequest(config, messages)
            val responseText = httpClient.post(request.url) {
                contentType(ContentType.Application.Json)
                request.headers.forEach { (key, value) ->
                    header(key, value)
                }
                setBody(request.body)
            }.bodyAsText()
            parseResponse(config.protocol, responseText)
        } catch (e: Exception) {
            e.printStackTrace()
            AgentLlmResult.Failure(e.message ?: ERROR_REQUEST_FAILED)
        }
    }

    internal fun validateRequest(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>
    ): AgentLlmResult.Failure? {
        return when {
            config.apiKey.isBlank() -> AgentLlmResult.Failure(ERROR_API_KEY_REQUIRED)
            config.model.isBlank() -> AgentLlmResult.Failure(ERROR_MODEL_REQUIRED)
            messages.isEmpty() -> AgentLlmResult.Failure(ERROR_MESSAGES_REQUIRED)
            else -> null
        }
    }

    internal fun buildRequest(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>
    ): AgentLlmRequest {
        return when (config.protocol) {
            AgentLlmProtocol.OpenAI -> buildOpenAiRequest(config, messages)
            AgentLlmProtocol.Anthropic -> buildAnthropicRequest(config, messages)
        }
    }

    internal fun parseResponse(
        protocol: AgentLlmProtocol,
        responseText: String
    ): AgentLlmResult {
        return try {
            val body = Json.parseToJsonElement(responseText).jsonObject
            extractErrorMessage(body)?.let {
                return AgentLlmResult.Failure(it)
            }

            val content = when (protocol) {
                AgentLlmProtocol.OpenAI -> parseOpenAiContent(body)
                AgentLlmProtocol.Anthropic -> parseAnthropicContent(body)
            }

            if (content.isNullOrBlank()) {
                AgentLlmResult.Failure(ERROR_PARSE_RESPONSE)
            } else {
                AgentLlmResult.Success(content)
            }
        } catch (e: Exception) {
            AgentLlmResult.Failure(e.message ?: ERROR_PARSE_RESPONSE)
        }
    }

    private fun buildOpenAiRequest(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>
    ): AgentLlmRequest {
        return AgentLlmRequest(
            url = buildUrl(config.baseUrl, OPEN_AI_BASE_URL, OPEN_AI_ENDPOINT),
            headers = mapOf(HEADER_AUTHORIZATION to "Bearer ${config.apiKey}"),
            body = buildJsonObject {
                put("model", config.model)
                put("messages", messages.toOpenAiMessagesJson())
            }
        )
    }

    private fun buildAnthropicRequest(
        config: AgentLlmConfig,
        messages: List<AgentLlmMessage>
    ): AgentLlmRequest {
        val systemContent = messages
            .filter { it.role == AgentLlmRole.System }
            .joinToString(separator = "\n\n") { it.content }
            .trim()

        return AgentLlmRequest(
            url = buildUrl(config.baseUrl, ANTHROPIC_BASE_URL, ANTHROPIC_ENDPOINT),
            headers = mapOf(
                HEADER_ANTHROPIC_API_KEY to config.apiKey,
                HEADER_ANTHROPIC_VERSION to ANTHROPIC_VERSION
            ),
            body = buildJsonObject {
                put("model", config.model)
                put("max_tokens", config.maxTokens)
                if (systemContent.isNotBlank()) {
                    put("system", systemContent)
                }
                put(
                    "messages",
                    messages
                        .filter { it.role != AgentLlmRole.System }
                        .toAnthropicMessagesJson()
                )
            }
        )
    }

    private fun buildUrl(
        configuredBaseUrl: String,
        defaultBaseUrl: String,
        endpoint: String
    ): String {
        val baseUrl = configuredBaseUrl.ifBlank { defaultBaseUrl }.trimEnd('/')
        return baseUrl + endpoint
    }

    private fun List<AgentLlmMessage>.toOpenAiMessagesJson(): JsonArray {
        return buildJsonArray {
            this@toOpenAiMessagesJson.forEach { message ->
                add(buildJsonObject {
                    put("role", message.role.apiValue)
                    put("content", message.content)
                })
            }
        }
    }

    private fun List<AgentLlmMessage>.toAnthropicMessagesJson(): JsonArray {
        return buildJsonArray {
            this@toAnthropicMessagesJson.forEach { message ->
                add(buildJsonObject {
                    put("role", message.role.apiValue)
                    put("content", message.content)
                })
            }
        }
    }

    private fun extractErrorMessage(body: JsonObject): String? {
        val error = body["error"] ?: return null
        return when (error) {
            is JsonObject -> error["message"]?.jsonPrimitive?.content
            is JsonPrimitive -> error.content
            else -> null
        }
    }

    private fun parseOpenAiContent(body: JsonObject): String? {
        return body["choices"]
            ?.jsonArray
            ?.firstOrNull()
            ?.jsonObject
            ?.get("message")
            ?.jsonObject
            ?.get("content")
            ?.jsonPrimitive
            ?.content
    }

    private fun parseAnthropicContent(body: JsonObject): String? {
        return body["content"]
            ?.jsonArray
            ?.firstText()
    }

    private fun JsonArray.firstText(): String? {
        return firstNotNullOfOrNull { item ->
            val objectValue = item.jsonObject
            val type = objectValue["type"]?.jsonPrimitive?.content
            if (type == "text") {
                objectValue["text"]?.jsonPrimitive?.content
            } else {
                null
            }
        }
    }
}

private const val DEFAULT_MAX_TOKENS = 1024
```

- [ ] **Step 2: Run helper tests**

Run:

```bash
./gradlew :composeApp:testDebugUnitTest --tests helper.AgentLlmNetworkHelperTest
```

Expected: PASS for all tests in `AgentLlmNetworkHelperTest`.

- [ ] **Step 3: Commit helper and tests**

Run:

```bash
git add composeApp/src/commonMain/kotlin/helper/AgentLlmNetworkHelper.kt composeApp/src/commonTest/kotlin/helper/AgentLlmNetworkHelperTest.kt
git commit -m "feat: add agent llm network helper"
```

Expected: commit succeeds.

---

### Task 3: Final Verification

**Files:**
- Verify: `composeApp/src/commonMain/kotlin/helper/AgentLlmNetworkHelper.kt`
- Verify: `composeApp/src/commonTest/kotlin/helper/AgentLlmNetworkHelperTest.kt`

- [ ] **Step 1: Run existing Agent tests plus new helper tests**

Run:

```bash
./gradlew :composeApp:testDebugUnitTest --tests ui.fragment.AgentViewModelTest --tests helper.AgentLlmNetworkHelperTest
```

Expected: PASS. This is an Android/JVM unit test task and does not run iOS tests.

- [ ] **Step 2: Run a compile check that avoids iOS tests**

Run:

```bash
./gradlew :composeApp:compileDebugKotlinAndroid
```

Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Check git status**

Run:

```bash
git status --short
```

Expected: no uncommitted changes from this feature, or only unrelated user changes.

---

## Self-Review

- Spec coverage: The plan creates the Agent-specific helper, supports OpenAI and Anthropic protocols, configurable API Key/Base URL/model/max tokens, normalized result handling, non-streaming requests, and pure tests for protocol mapping and parsing.
- Scope: The plan intentionally does not modify settings UI, persistence, Agent UI, or ViewModel behavior.
- Test policy: The plan uses `:composeApp:testDebugUnitTest` and `:composeApp:compileDebugKotlinAndroid`; it does not run iOS tests.
- Type consistency: Public types are `AgentLlmProtocol`, `AgentLlmRole`, `AgentLlmConfig`, `AgentLlmMessage`, `AgentLlmResult`, and `AgentLlmNetworkHelper`; tests use the same names.
