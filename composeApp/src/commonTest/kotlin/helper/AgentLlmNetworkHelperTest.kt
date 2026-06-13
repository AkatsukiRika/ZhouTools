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
        assertEquals(2, request.body["messages"]?.jsonArray?.size)
        assertEquals("system", request.body["messages"]?.jsonArray?.get(0)?.jsonObject?.get("role")?.jsonPrimitive?.content)
        assertEquals("Be concise.", request.body["messages"]?.jsonArray?.get(0)?.jsonObject?.get("content")?.jsonPrimitive?.content)
        assertEquals("user", request.body["messages"]?.jsonArray?.get(1)?.jsonObject?.get("role")?.jsonPrimitive?.content)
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
        assertEquals("Hello", request.body["messages"]?.jsonArray?.get(0)?.jsonObject?.get("content")?.jsonPrimitive?.content)
        assertEquals("assistant", request.body["messages"]?.jsonArray?.get(1)?.jsonObject?.get("role")?.jsonPrimitive?.content)
        assertEquals("Hi", request.body["messages"]?.jsonArray?.get(1)?.jsonObject?.get("content")?.jsonPrimitive?.content)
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
                  "type": "image",
                  "source": {
                    "type": "base64",
                    "media_type": "image/png",
                    "data": "abc"
                  }
                },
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
    fun emptyChoicesResponseBecomesFailure() {
        val result = AgentLlmNetworkHelper.parseResponse(AgentLlmProtocol.OpenAI, """{"choices":[]}""")

        assertIs<AgentLlmResult.Failure>(result)
        assertEquals("Failed to parse LLM response.", result.message)
    }

    @Test
    fun malformedResponseBecomesFailure() {
        val result = AgentLlmNetworkHelper.parseResponse(AgentLlmProtocol.OpenAI, """{"choices":""")

        assertIs<AgentLlmResult.Failure>(result)
        assertEquals("Failed to parse LLM response.", result.message)
    }
}
