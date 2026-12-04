package helper

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpRequestPipeline
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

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
        assertNull(request.body["stream"])
        assertEquals(2, request.body["messages"]?.jsonArray?.size)
        assertEquals("system", request.body["messages"]?.jsonArray?.get(0)?.jsonObject?.get("role")?.jsonPrimitive?.content)
        assertEquals("Be concise.", request.body["messages"]?.jsonArray?.get(0)?.jsonObject?.get("content")?.jsonPrimitive?.content)
        assertEquals("user", request.body["messages"]?.jsonArray?.get(1)?.jsonObject?.get("role")?.jsonPrimitive?.content)
        assertEquals("Hello", request.body["messages"]?.jsonArray?.get(1)?.jsonObject?.get("content")?.jsonPrimitive?.content)
    }

    @Test
    fun buildRequestAddsStreamFlagWhenStreamingEnabled() {
        val openAiRequest = AgentLlmNetworkHelper.buildRequest(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.OpenAI,
                apiKey = "openai-key",
                model = "gpt-test"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hello")),
            stream = true
        )
        val anthropicRequest = AgentLlmNetworkHelper.buildRequest(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.Anthropic,
                apiKey = "anthropic-key",
                model = "claude-test"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hello")),
            stream = true
        )

        assertEquals(true, openAiRequest.body["stream"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(true, anthropicRequest.body["stream"]?.jsonPrimitive?.booleanOrNull)
    }

    @Test
    fun openAiVersionedBaseUrlDoesNotDuplicateVersionPrefix() {
        val request = AgentLlmNetworkHelper.buildRequest(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.OpenAI,
                apiKey = "openai-key",
                baseUrl = "https://example.com/v1",
                model = "gpt-test"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hello"))
        )

        assertEquals("https://example.com/v1/chat/completions", request.url)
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
    fun anthropicVersionedBaseUrlDoesNotDuplicateVersionPrefix() {
        val request = AgentLlmNetworkHelper.buildRequest(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.Anthropic,
                apiKey = "anthropic-key",
                baseUrl = "https://anthropic.example/v1",
                model = "claude-test"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hello"))
        )

        assertEquals("https://anthropic.example/v1/messages", request.url)
        assertEquals("32000", request.body["max_tokens"]?.jsonPrimitive?.content)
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
    fun parseOpenAiBlankMessageContentBecomesFailure() {
        val response = """
            {
              "choices": [
                {
                  "message": {
                    "role": "assistant",
                    "content": "   "
                  }
                }
              ]
            }
        """.trimIndent()

        val result = AgentLlmNetworkHelper.parseResponse(AgentLlmProtocol.OpenAI, response)

        assertIs<AgentLlmResult.Failure>(result)
        assertEquals("Failed to parse LLM response.", result.message)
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
    fun parseAnthropicWhitespaceTextContentBecomesFailure() {
        val response = """
            {
              "content": [
                {
                  "type": "text",
                  "text": "   "
                }
              ]
            }
        """.trimIndent()

        val result = AgentLlmNetworkHelper.parseResponse(AgentLlmProtocol.Anthropic, response)

        assertIs<AgentLlmResult.Failure>(result)
        assertEquals("Failed to parse LLM response.", result.message)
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
    fun primitiveVendorErrorBecomesFailure() {
        val response = """
            {
              "error": "Invalid API key"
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
    fun anthropicMaxTokensMustBeGreaterThanZero() {
        val result = AgentLlmNetworkHelper.validateRequest(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.Anthropic,
                apiKey = "anthropic-key",
                model = "claude-test",
                maxTokens = 0
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hello"))
        )

        assertIs<AgentLlmResult.Failure>(result)
        assertEquals("Max tokens must be greater than 0.", result.message)
    }

    @Test
    fun anthropicSystemMessagesAreTrimmedAndBlankOnlySystemMessagesAreOmitted() {
        val request = AgentLlmNetworkHelper.buildRequest(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.Anthropic,
                apiKey = "anthropic-key",
                baseUrl = "https://anthropic.example",
                model = "claude-test"
            ),
            messages = listOf(
                AgentLlmMessage(role = AgentLlmRole.System, content = "  First instruction.  "),
                AgentLlmMessage(role = AgentLlmRole.System, content = " \n "),
                AgentLlmMessage(role = AgentLlmRole.System, content = "\nSecond instruction.\n"),
                AgentLlmMessage(role = AgentLlmRole.User, content = "Hello")
            )
        )

        assertEquals("First instruction.\n\nSecond instruction.", request.body["system"]?.jsonPrimitive?.content)
        assertEquals(1, request.body["messages"]?.jsonArray?.size)

        val blankOnlyRequest = AgentLlmNetworkHelper.buildRequest(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.Anthropic,
                apiKey = "anthropic-key",
                baseUrl = "https://anthropic.example",
                model = "claude-test"
            ),
            messages = listOf(
                AgentLlmMessage(role = AgentLlmRole.System, content = " \n "),
                AgentLlmMessage(role = AgentLlmRole.User, content = "Hello")
            )
        )

        assertEquals(null, blankOnlyRequest.body["system"])
    }

    @Test
    fun sendChatCompletionWithInjectedClientSendsRequestAndParsesSuccessfulResponse() = runBlocking {
        var capturedRequest: HttpRequestData? = null
        val client = mockJsonClient { request ->
            capturedRequest = request
            respond(
                content = """
                    {
                      "choices": [
                        {
                          "message": {
                            "role": "assistant",
                            "content": "Injected client answer"
                          }
                        }
                      ]
                    }
                """.trimIndent(),
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }

        val result = AgentLlmNetworkHelper.sendChatCompletion(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.OpenAI,
                apiKey = "openai-key",
                baseUrl = "https://example.com",
                model = "gpt-test"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hello")),
            client = client
        )

        assertIs<AgentLlmResult.Success>(result)
        assertEquals("Injected client answer", result.content)
        assertEquals("https://example.com/v1/chat/completions", capturedRequest?.url.toString())
        assertEquals("Bearer openai-key", capturedRequest?.headers?.get("Authorization"))
    }

    @Test
    fun sendChatCompletionWithInjectedClientReturnsStableFailureWhenRequestThrows() = runBlocking {
        val client = HttpClient(MockEngine) {
            engine {
                addHandler {
                    throw IllegalStateException("unstable network details")
                }
            }
        }

        val result = AgentLlmNetworkHelper.sendChatCompletion(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.OpenAI,
                apiKey = "openai-key",
                baseUrl = "https://example.com",
                model = "gpt-test"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hello")),
            client = client
        )

        assertIs<AgentLlmResult.Failure>(result)
        assertEquals("LLM request failed.", result.message)
    }

    @Test
    fun sendChatCompletionWithInjectedClientRethrowsCancellation() {
        val client = HttpClient(MockEngine) {
            engine {
                addHandler {
                    respond("""{"choices":[]}""")
                }
            }
        }
        client.requestPipeline.intercept(HttpRequestPipeline.Phases.Before) {
            throw CancellationException("caller cancelled")
        }

        runBlocking {
            assertFailsWith<CancellationException> {
                AgentLlmNetworkHelper.sendChatCompletion(
                    config = AgentLlmConfig(
                        protocol = AgentLlmProtocol.OpenAI,
                        apiKey = "openai-key",
                        baseUrl = "https://example.com",
                        model = "gpt-test"
                    ),
                    messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hello")),
                    client = client
                )
            }
        }
    }

    @Test
    fun emptyChoicesResponseBecomesFailure() {
        val result = AgentLlmNetworkHelper.parseResponse(AgentLlmProtocol.OpenAI, """{"choices":[]}""")

        assertIs<AgentLlmResult.Failure>(result)
        assertEquals("Failed to parse LLM response.", result.message)
    }

    @Test
    fun malformedResponseBecomesFailure() {
        val malformedJson = """{"choices":"""

        val result = AgentLlmNetworkHelper.parseResponse(AgentLlmProtocol.OpenAI, malformedJson)

        assertIs<AgentLlmResult.Failure>(result)
        assertEquals("Failed to parse LLM response.", result.message)
    }

    @Test
    fun streamAnthropicSseEmitsTextDeltasSkipsThinkingAndCompletes() = runBlocking {
        var capturedRequest: HttpRequestData? = null
        val ssePayload = """
            : keep-alive
            event: message_start
            data: {"type":"message_start","message":{"id":"msg_1","role":"assistant","content":[]}}

            event: content_block_start
            data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Reasoning step..."}}

            event: content_block_stop
            data: {"type":"content_block_stop","index":0}

            event: content_block_start
            data: {"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}

            event: ping
            data: {"type":"ping"}

            event: content_block_delta
            data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Hello"}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":" "}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Claude!"}}

            event: message_stop
            data: {"type":"message_stop"}
        """.trimIndent()

        val client = mockJsonClient { request ->
            capturedRequest = request
            respond(
                content = ssePayload,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString())
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.Anthropic,
                apiKey = "anthropic-key",
                baseUrl = "https://anthropic.example",
                model = "claude-sonnet-5-5"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi")),
            client = client
        ).toList()

        assertEquals(ContentType.Text.EventStream.toString(), capturedRequest?.headers?.get(HttpHeaders.Accept))
        assertEquals(
            listOf(
                AgentLlmStreamEvent.TextDelta("Hello"),
                AgentLlmStreamEvent.TextDelta(" "),
                AgentLlmStreamEvent.TextDelta("Claude!"),
                AgentLlmStreamEvent.Completed
            ),
            events
        )
    }

    @Test
    fun streamOpenAiSseEmitsTextDeltasIgnoresNullContentAndStopsAtDone() = runBlocking {
        val ssePayload = """
            data: {"choices":[{"index":0,"delta":{"role":"assistant","content":null}}]}

            data: {"choices":[{"index":0,"delta":{"content":"Streamed"}}]}

            data: {"choices":[{"index":0,"delta":{"content":" reply"}}]}

            data: {"choices":[],"usage":{"total_tokens":10}}

            data: [DONE]
        """.trimIndent()

        val client = mockJsonClient {
            respond(
                content = ssePayload,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString())
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.OpenAI,
                apiKey = "openai-key",
                baseUrl = "https://example.com",
                model = "gpt-test"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi")),
            client = client
        ).toList()

        assertEquals(
            listOf(
                AgentLlmStreamEvent.TextDelta("Streamed"),
                AgentLlmStreamEvent.TextDelta(" reply"),
                AgentLlmStreamEvent.Completed
            ),
            events
        )
    }

    @Test
    fun streamMidStreamErrorEventEmitsFailure() = runBlocking {
        val ssePayload = """
            event: content_block_delta
            data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Partial"}}

            event: error
            data: {"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}
        """.trimIndent()

        val client = mockJsonClient {
            respond(
                content = ssePayload,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString())
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.Anthropic,
                apiKey = "anthropic-key",
                model = "claude-test"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi")),
            client = client
        ).toList()

        assertEquals(
            listOf(
                AgentLlmStreamEvent.TextDelta("Partial"),
                AgentLlmStreamEvent.Failure("Overloaded")
            ),
            events
        )
    }

    @Test
    fun streamHttpErrorJsonEmitsVendorFailureMessage() = runBlocking {
        val client = mockJsonClient {
            respond(
                content = """{"type":"error","error":{"message":"Invalid API key"}}""",
                status = HttpStatusCode.Unauthorized,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.Anthropic,
                apiKey = "bad-key",
                model = "claude-test"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi")),
            client = client
        ).toList()

        assertEquals(listOf(AgentLlmStreamEvent.Failure("Invalid API key")), events)
    }

    @Test
    fun streamWithoutVisibleTextEmitsParseFailure() = runBlocking {
        val ssePayload = """
            event: ping
            data: {"type":"ping"}

            event: message_stop
            data: {"type":"message_stop"}
        """.trimIndent()

        val client = mockJsonClient {
            respond(
                content = ssePayload,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString())
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.Anthropic,
                apiKey = "anthropic-key",
                model = "claude-test"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi")),
            client = client
        ).toList()

        assertEquals(listOf(AgentLlmStreamEvent.Failure("Failed to parse LLM response.")), events)
    }

    @Test
    fun streamRethrowsCancellation() {
        val client = HttpClient(MockEngine) {
            engine {
                addHandler {
                    respond("data: [DONE]\n\n")
                }
            }
        }
        client.requestPipeline.intercept(HttpRequestPipeline.Phases.Before) {
            throw CancellationException("stream cancelled")
        }

        runBlocking {
            assertFailsWith<CancellationException> {
                AgentLlmNetworkHelper.streamChatCompletion(
                    config = AgentLlmConfig(
                        protocol = AgentLlmProtocol.Anthropic,
                        apiKey = "anthropic-key",
                        model = "claude-test"
                    ),
                    messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi")),
                    client = client
                ).toList()
            }
        }
    }

    @Test
    fun streamAnthropicRepeatedMessageStartSnapshotReplaysDeduplicatesAndRecoversTail() = runBlocking {
        // Reproduces the exact proxy gateway bug seen on long Rust linked-list replies:
        // multiple `message_start` + `content_block_start(index=K)` segments replay cumulative
        // prefixes mid-code-fence, include dropped-chunk odd segments, and finish with a tail suffix.
        val intro = "下面是一个用 Rust 实现的**单向链表**，包含常用操作：头插、尾插、头删、反转。\n\n"
        val rustFenceOpen = "```rust\nstruct Node<T> {\n    elem: T,\n    next: Option<Box<Node<T>>>,\n}\n"
        val rustMid = "impl<T> LinkedList<T> {\n    pub fn pop_front(&mut self) -> Option<T> {\n        self."
        val rustClose = "head.take().map(|node| node.elem)\n    }\n}\n```\n\n"
        val notesPrefix = "要点说明：\n1. `Option<Box<Node<T>>>` 是 Rust 表示链表指针的惯用方式。"
        val notesTail = "\n2. 自定义 `Drop` 可避免长链表递归释放导致栈溢出。"

        val seg0 = intro + rustFenceOpen + rustMid // Cuts right inside unclosed ```rust fence at `self.`
        val seg1 = seg0 // Exact duplicate snapshot
        val seg2 = seg0 + rustClose + notesPrefix // Advances past fence close into prose
        // Odd dropped-chunk segment (missing middle code) that carries the final sentence after a >=20-char anchor
        val seg3CorruptedWithTail = intro + "struct Node<T> {}\n" + notesPrefix + notesTail

        fun buildSnapshotSegment(index: Int, fullText: String, includeStop: Boolean = false): String = buildString {
            appendLine("event: message_start")
            appendLine("""data: {"type":"message_start","message":{"id":"msg_rust","type":"message","role":"assistant","content":[]}}""")
            appendLine()
            appendLine("event: content_block_start")
            appendLine("""data: {"type":"content_block_start","index":$index,"content_block":{"type":"text","text":""}}""")
            appendLine()
            for (chunk in fullText.chunked(19)) {
                val escaped = Json.encodeToString(kotlinx.serialization.serializer<String>(), chunk)
                appendLine("event: content_block_delta")
                appendLine("""data: {"type":"content_block_delta","index":$index,"delta":{"type":"text_delta","text":$escaped}}""")
                appendLine()
            }
            if (includeStop) {
                appendLine("event: content_block_stop")
                appendLine("""data: {"type":"content_block_stop","index":$index}""")
                appendLine()
                appendLine("event: message_stop")
                appendLine("""data: {"type":"message_stop"}""")
                appendLine()
            }
        }

        val ssePayload = buildString {
            append(buildSnapshotSegment(0, seg0))
            append(buildSnapshotSegment(1, seg1))
            append(buildSnapshotSegment(2, seg2))
            append(buildSnapshotSegment(3, seg3CorruptedWithTail, includeStop = true))
            // Trailing stray message_start after message_stop (observed in real captures)
            appendLine("event: message_start")
            appendLine("""data: {"type":"message_start","message":{"id":"msg_rust","type":"message","role":"assistant","content":[]}}""")
        }

        val client = mockJsonClient {
            respond(
                content = ssePayload,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString())
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.Anthropic,
                apiKey = "anthropic-key",
                model = "claude-sonnet-5-5"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "请用 Rust 写一个链表程序")),
            client = client
        ).toList()

        assertEquals(AgentLlmStreamEvent.Completed, events.last())
        val assembled = events.filterIsInstance<AgentLlmStreamEvent.TextDelta>().joinToString("") { it.delta }
        val expected = intro + rustFenceOpen + rustMid + rustClose + notesPrefix + notesTail
        assertEquals(expected, assembled)
        assertEquals(1, assembled.split("下面是一个用 Rust 实现的").size - 1)
        assertEquals(2, assembled.split("```").size - 1)
    }

    @Test
    fun streamAnthropicSealsInterruptedContendedBlockDuringReplay() = runBlocking {
        val cleanPart1 = "下面是一个完整的 Rust 单向链表实现，包含头插与头删操作：\n```rust\nfn a() {}\n"
        val cleanPart2 = "fn b() {}\n```\n要点说明：链表节点通过 Box 分配在堆上。"
        val ssePayload = """
            event: message_start
            data: {"type":"message_start","message":{"id":"msg_1","role":"assistant","content":[]}}

            event: content_block_start
            data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":${Json.encodeToString(kotlinx.serialization.serializer<String>(), cleanPart1)}}}

            event: message_start
            data: {"type":"message_start","message":{"id":"msg_1","role":"assistant","content":[]}}

            event: content_block_start
            data: {"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"CORRUPTED_INTERLEAVED_CHUNK"}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":${Json.encodeToString(kotlinx.serialization.serializer<String>(), cleanPart1 + cleanPart2)}}}

            event: content_block_stop
            data: {"type":"content_block_stop","index":1}

            event: message_stop
            data: {"type":"message_stop"}
        """.trimIndent()

        val client = mockJsonClient {
            respond(
                content = ssePayload,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString())
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.Anthropic,
                apiKey = "anthropic-key",
                model = "claude-sonnet-5-5"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Rust")),
            client = client
        ).toList()

        val assembled = events.filterIsInstance<AgentLlmStreamEvent.TextDelta>().joinToString("") { it.delta }
        assertEquals(cleanPart1 + cleanPart2, assembled)
    }

    @Test
    fun streamAnthropicPreservesDistinctMultiTextBlocksInSingleMessage() = runBlocking {
        val part1 = "第一段分析内容足够长，用于触发多文本块前缀探测阈值检查逻辑。"
        val part2 = "\n\n第二段是独立的总结段落，不应被误判为快照重放。"
        val ssePayload = """
            event: message_start
            data: {"type":"message_start","message":{"id":"msg_multi","role":"assistant","content":[]}}

            event: content_block_start
            data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":${Json.encodeToString(kotlinx.serialization.serializer<String>(), part1)}}}

            event: content_block_stop
            data: {"type":"content_block_stop","index":0}

            event: content_block_start
            data: {"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":${Json.encodeToString(kotlinx.serialization.serializer<String>(), part2)}}}

            event: content_block_stop
            data: {"type":"content_block_stop","index":1}

            event: message_stop
            data: {"type":"message_stop"}
        """.trimIndent()

        val client = mockJsonClient {
            respond(
                content = ssePayload,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString())
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.Anthropic,
                apiKey = "anthropic-key",
                model = "claude-sonnet-5-5"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi")),
            client = client
        ).toList()

        val assembled = events.filterIsInstance<AgentLlmStreamEvent.TextDelta>().joinToString("") { it.delta }
        assertEquals(part1 + part2, assembled)
    }

    @Test
    fun streamOpenAiSnapshotMessageFallbackDeduplicatesCumulativeContent() = runBlocking {
        val ssePayload = """
            data: {"choices":[{"index":0,"message":{"role":"assistant","content":"Hello"}}]}

            data: {"choices":[{"index":0,"message":{"role":"assistant","content":"Hello, world!"}}]}

            data: [DONE]
        """.trimIndent()

        val client = mockJsonClient {
            respond(
                content = ssePayload,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString())
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(
                protocol = AgentLlmProtocol.OpenAI,
                apiKey = "openai-key",
                model = "gpt-test"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi")),
            client = client
        ).toList()

        assertEquals(
            listOf(
                AgentLlmStreamEvent.TextDelta("Hello"),
                AgentLlmStreamEvent.TextDelta(", world!"),
                AgentLlmStreamEvent.Completed
            ),
            events
        )
    }

    @Test
    fun parseAnthropicResponseDeduplicatesCumulativeSnapshotTextBlocks() {
        val snap1 = "下面是一个用 Rust 实现的单向链表程序，包含节点定义与基础插入删除方法。"
        val snap2 = snap1 + "\n```rust\npub struct LinkedList<T> { head: Option<Box<Node<T>>> }\n```"
        val response = """
            {
              "content": [
                {"type": "text", "text": ${Json.encodeToString(kotlinx.serialization.serializer<String>(), snap1)}},
                {"type": "text", "text": ${Json.encodeToString(kotlinx.serialization.serializer<String>(), snap1)}},
                {"type": "text", "text": ${Json.encodeToString(kotlinx.serialization.serializer<String>(), snap2)}}
              ]
            }
        """.trimIndent()

        val result = AgentLlmNetworkHelper.parseResponse(AgentLlmProtocol.Anthropic, response)
        assertIs<AgentLlmResult.Success>(result)
        assertEquals(snap2, result.content)
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun mockJsonClient(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): HttpClient =
        HttpClient(MockEngine) {
            engine {
                addHandler(handler)
            }
            install(ContentNegotiation) {
                json(Json {
                    encodeDefaults = true
                    ignoreUnknownKeys = true
                })
            }
        }
}
