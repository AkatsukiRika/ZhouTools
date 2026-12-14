package helper

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpRequestPipeline
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgentLlmNetworkHelperTest {

    @Test
    fun buildModelsUrlNormalizesBaseUrlAndFallsBackToDefault() {
        assertEquals(
            "https://www.tang-ping.top/api/agent/models",
            AgentLlmNetworkHelper.buildModelsUrl("")
        )
        assertEquals(
            "https://www.tang-ping.top/api/agent/models",
            AgentLlmNetworkHelper.buildModelsUrl("  ")
        )
        assertEquals(
            "http://localhost:2096/api/agent/models",
            AgentLlmNetworkHelper.buildModelsUrl("http://localhost:2096/")
        )
        assertEquals(
            "https://custom.example.com/api/agent/models",
            AgentLlmNetworkHelper.buildModelsUrl("https://custom.example.com///")
        )
    }

    @Test
    fun buildChatRequestUsesServerProxyEndpointJwtHeaderAndTierModelId() {
        val request = AgentLlmNetworkHelper.buildChatRequest(
            config = AgentLlmConfig(
                token = "  jwt-token-123  ",
                modelId = "balanced",
                baseUrl = "http://localhost:2096/",
                maxTokens = 4096
            ),
            messages = listOf(
                AgentLlmMessage(role = AgentLlmRole.System, content = "Be concise."),
                AgentLlmMessage(role = AgentLlmRole.User, content = "Hello"),
                AgentLlmMessage(role = AgentLlmRole.Assistant, content = "Hi there!")
            ),
            stream = true
        )

        assertEquals("http://localhost:2096/api/agent/chat", request.url)
        assertEquals("jwt-token-123", request.headers[HttpHeaders.Authorization])
        assertEquals("balanced", request.body["model_id"]?.jsonPrimitive?.content)
        assertEquals(true, request.body["stream"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(4096, request.body["max_tokens"]?.jsonPrimitive?.intOrNull)
        val bodyMessages = request.body["messages"]?.jsonArray
        assertEquals(3, bodyMessages?.size)
        assertEquals("system", bodyMessages?.get(0)?.jsonObject?.get("role")?.jsonPrimitive?.content)
        assertEquals("Be concise.", bodyMessages?.get(0)?.jsonObject?.get("content")?.jsonPrimitive?.content)
        assertEquals("user", bodyMessages?.get(1)?.jsonObject?.get("role")?.jsonPrimitive?.content)
        assertEquals("Hello", bodyMessages?.get(1)?.jsonObject?.get("content")?.jsonPrimitive?.content)
        assertEquals("assistant", bodyMessages?.get(2)?.jsonObject?.get("role")?.jsonPrimitive?.content)
        assertEquals("Hi there!", bodyMessages?.get(2)?.jsonObject?.get("content")?.jsonPrimitive?.content)
    }

    @Test
    fun buildChatRequestOmitsMaxTokensWhenNullAndSetsStreamFalse() {
        val request = AgentLlmNetworkHelper.buildChatRequest(
            config = AgentLlmConfig(
                token = "jwt-token",
                modelId = "fast"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "1+1")),
            stream = false
        )

        assertEquals("https://www.tang-ping.top/api/agent/chat", request.url)
        assertEquals("fast", request.body["model_id"]?.jsonPrimitive?.content)
        assertEquals(false, request.body["stream"]?.jsonPrimitive?.booleanOrNull)
        assertNull(request.body["max_tokens"])
    }

    @Test
    fun validationChecksTokenModelMessagesAndMaxTokensBeforeRequest() {
        val missingToken = AgentLlmNetworkHelper.validateRequest(
            config = AgentLlmConfig(token = "   ", modelId = "balanced"),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi"))
        )
        assertIs<AgentLlmResult.Failure>(missingToken)
        assertEquals(AgentLlmErrorType.Unauthorized, missingToken.type)

        val missingModel = AgentLlmNetworkHelper.validateRequest(
            config = AgentLlmConfig(token = "jwt", modelId = ""),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi"))
        )
        assertIs<AgentLlmResult.Failure>(missingModel)
        assertEquals(AgentLlmErrorType.InvalidRequest, missingModel.type)

        val emptyMessages = AgentLlmNetworkHelper.validateRequest(
            config = AgentLlmConfig(token = "jwt", modelId = "balanced"),
            messages = emptyList()
        )
        assertIs<AgentLlmResult.Failure>(emptyMessages)
        assertEquals(AgentLlmErrorType.InvalidRequest, emptyMessages.type)

        val blankContent = AgentLlmNetworkHelper.validateRequest(
            config = AgentLlmConfig(token = "jwt", modelId = "balanced"),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "  "))
        )
        assertIs<AgentLlmResult.Failure>(blankContent)
        assertEquals(AgentLlmErrorType.InvalidRequest, blankContent.type)

        val systemOnly = AgentLlmNetworkHelper.validateRequest(
            config = AgentLlmConfig(token = "jwt", modelId = "balanced"),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.System, content = "System prompt"))
        )
        assertIs<AgentLlmResult.Failure>(systemOnly)
        assertEquals(AgentLlmErrorType.InvalidRequest, systemOnly.type)

        val invalidMaxTokens = AgentLlmNetworkHelper.validateRequest(
            config = AgentLlmConfig(token = "jwt", modelId = "balanced", maxTokens = 0),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi"))
        )
        assertIs<AgentLlmResult.Failure>(invalidMaxTokens)
        assertEquals(AgentLlmErrorType.InvalidRequest, invalidMaxTokens.type)
    }

    @Test
    fun fetchModelsReturnsQualifiedModelsAndSendsJwtHeader() = runBlocking {
        var capturedRequest: HttpRequestData? = null
        val client = mockJsonClient { request ->
            capturedRequest = request
            respond(
                content = """
                    {
                      "code": 0,
                      "message": "success",
                      "data": {
                        "is_ai_qualified": true,
                        "models": [
                          {"id": "mikan", "display_name": "Mikan", "description": "  Optimized for speed.  "},
                          {"id": "rinari", "display_name": "Rinari", "description": ""},
                          {"id": "nori", "display_name": "Nori", "description": "适合复杂推理。"}
                        ]
                      }
                    }
                """.trimIndent(),
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }

        val result = AgentLlmNetworkHelper.fetchModels(
            token = "my-jwt",
            baseUrl = "https://www.tang-ping.top",
            client = client
        )

        assertIs<AgentModelsResult.Success>(result)
        assertTrue(result.isAiQualified)
        assertEquals(
            listOf(
                AgentRemoteModel("mikan", "Mikan", "Optimized for speed."),
                AgentRemoteModel("rinari", "Rinari", ""),
                AgentRemoteModel("nori", "Nori", "适合复杂推理。")
            ),
            result.models
        )
        assertEquals(HttpMethod.Get, capturedRequest?.method)
        assertEquals("https://www.tang-ping.top/api/agent/models", capturedRequest?.url.toString())
        assertEquals("my-jwt", capturedRequest?.headers?.get(HttpHeaders.Authorization))
    }

    @Test
    fun missingOrInvalidDescriptionsKeepModelsAvailable() {
        val result = AgentLlmNetworkHelper.parseModelsResponse(
            httpStatusCode = 200,
            responseText = """
                {"code": 0, "data": {"is_ai_qualified": true, "models": [
                    {"id": "mikan", "display_name": "Mikan"},
                    {"id": "rinari", "display_name": "Rinari", "description": null},
                    {"id": "nori", "display_name": "Nori", "description": 42},
                    {"id": "kurii", "display_name": "Kurii", "description": {}}
                ]}}
            """.trimIndent()
        )

        assertIs<AgentModelsResult.Success>(result)
        assertEquals(listOf("mikan", "rinari", "nori", "kurii"), result.models.map { it.id })
        assertTrue(result.models.all { it.description.isEmpty() })
    }

    @Test
    fun fetchModelsReturnsUnqualifiedStatusWhenNotQualified() = runBlocking {
        val client = mockJsonClient {
            respond(
                content = """
                    {
                      "code": 0,
                      "message": "success",
                      "data": {
                        "is_ai_qualified": false,
                        "models": [
                          {"id": "fast", "display_name": "Fast"}
                        ]
                      }
                    }
                """.trimIndent(),
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }

        val result = AgentLlmNetworkHelper.fetchModels(
            token = "my-jwt",
            baseUrl = "https://www.tang-ping.top",
            client = client
        )

        assertIs<AgentModelsResult.Success>(result)
        assertFalse(result.isAiQualified)
        assertEquals(listOf(AgentRemoteModel("fast", "Fast")), result.models)
    }

    @Test
    fun fetchModelsWithBlankTokenFailsWithoutSendingHttpRequest() = runBlocking {
        var called = false
        val client = mockJsonClient {
            called = true
            respond("{}", HttpStatusCode.OK)
        }

        val result = AgentLlmNetworkHelper.fetchModels(
            token = "   ",
            baseUrl = "https://www.tang-ping.top",
            client = client
        )

        assertFalse(called)
        assertIs<AgentModelsResult.Failure>(result)
        assertEquals(AgentLlmErrorType.Unauthorized, result.type)
        assertEquals(AgentLlmNetworkHelper.LOGIN_REQUIRED_MESSAGE, result.message)
    }

    @Test
    fun fetchModelsMaps401ToUnauthorized() = runBlocking {
        val client = mockJsonClient {
            respond(
                content = """{"code":401,"message":"invalid or expired token","data":{}}""",
                status = HttpStatusCode.Unauthorized,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }

        val result = AgentLlmNetworkHelper.fetchModels(
            token = "expired-jwt",
            baseUrl = "https://www.tang-ping.top",
            client = client
        )

        assertIs<AgentModelsResult.Failure>(result)
        assertEquals(AgentLlmErrorType.Unauthorized, result.type)
        assertEquals("invalid or expired token", result.message)
    }

    @Test
    fun fetchModelsRethrowsCancellation() {
        val client = mockJsonClient { respond("{}") }
        client.requestPipeline.intercept(HttpRequestPipeline.Phases.Before) {
            throw CancellationException("models cancelled")
        }

        runBlocking {
            assertFailsWith<CancellationException> {
                AgentLlmNetworkHelper.fetchModels(
                    token = "my-jwt",
                    baseUrl = "https://www.tang-ping.top",
                    client = client
                )
            }
        }
    }

    @Test
    fun sendChatCompletionParsesServerNonStreamingResponse() = runBlocking {
        var capturedRequest: HttpRequestData? = null
        val client = mockJsonClient { request ->
            capturedRequest = request
            respond(
                content = """
                    {
                      "code": 0,
                      "message": "success",
                      "data": {
                        "model_id": "fast",
                        "content": "1+1等于2。"
                      }
                    }
                """.trimIndent(),
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }

        val result = AgentLlmNetworkHelper.sendChatCompletion(
            config = AgentLlmConfig(
                token = "jwt-abc",
                modelId = "fast",
                baseUrl = "http://localhost:2096"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "1+1等于几？")),
            client = client
        )

        assertIs<AgentLlmResult.Success>(result)
        assertEquals("1+1等于2。", result.content)
        assertEquals("http://localhost:2096/api/agent/chat", capturedRequest?.url.toString())
        assertEquals("jwt-abc", capturedRequest?.headers?.get(HttpHeaders.Authorization))
    }

    @Test
    fun parseErrorResponseMapsAllDocumentedHttpAndBusinessCodes() {
        val cases = listOf(
            Triple(400, """{"code":1,"message":"unsupported model_id: foo","data":{}}""", AgentLlmErrorType.InvalidRequest),
            Triple(401, """{"code":401,"message":"invalid or expired token","data":{}}""", AgentLlmErrorType.Unauthorized),
            Triple(403, """{"code":2,"message":"user not qualified to use ai function","data":{}}""", AgentLlmErrorType.NotQualified),
            Triple(405, """{"code":1,"message":"only post method is supported by this api","data":{}}""", AgentLlmErrorType.InvalidRequest),
            Triple(413, """{"code":1,"message":"request body exceeds size limit","data":{}}""", AgentLlmErrorType.PayloadTooLarge),
            Triple(429, """{"code":429,"message":"too many concurrent agent requests","data":{}}""", AgentLlmErrorType.RateLimited),
            Triple(502, """{"code":1,"message":"upstream llm request failed","data":{}}""", AgentLlmErrorType.UpstreamError),
            Triple(503, """{"code":1,"message":"agent llm service is not configured on server","data":{}}""", AgentLlmErrorType.ServiceUnavailable),
            Triple(504, """{"code":1,"message":"upstream llm request timed out","data":{}}""", AgentLlmErrorType.UpstreamError)
        )

        cases.forEach { (status, body, expectedType) ->
            val failure = AgentLlmNetworkHelper.parseErrorResponse(status, body)
            assertEquals(expectedType, failure.type, "Expected $expectedType for HTTP $status")
        }
    }

    @Test
    fun sendChatCompletionReturnsNetworkFailureWhenRequestThrows() = runBlocking {
        val client = HttpClient(MockEngine) {
            engine {
                addHandler {
                    throw IllegalStateException("socket reset")
                }
            }
        }

        val result = AgentLlmNetworkHelper.sendChatCompletion(
            config = AgentLlmConfig(token = "jwt-abc", modelId = "balanced"),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hello")),
            client = client
        )

        assertIs<AgentLlmResult.Failure>(result)
        assertEquals(AgentLlmErrorType.Network, result.type)
        assertEquals(AgentLlmNetworkHelper.REQUEST_FAILURE_MESSAGE, result.message)
    }

    @Test
    fun sendChatCompletionRethrowsCancellation() {
        val client = mockJsonClient { respond("{}") }
        client.requestPipeline.intercept(HttpRequestPipeline.Phases.Before) {
            throw CancellationException("caller cancelled")
        }

        runBlocking {
            assertFailsWith<CancellationException> {
                AgentLlmNetworkHelper.sendChatCompletion(
                    config = AgentLlmConfig(token = "jwt-abc", modelId = "balanced"),
                    messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hello")),
                    client = client
                )
            }
        }
    }

    @Test
    fun streamChatCompletionParsesUnifiedServerSseEventsAndIgnoresHeartbeats() = runBlocking {
        var capturedRequest: HttpRequestData? = null
        val ssePayload = """
            : connected

            event: delta
            data: {"text":"你好！"}

            : keepalive

            event: delta
            data: {"text":"\n"}

            event: delta
            data: {"text":"我是你的智能助手。"}

            event: unknown_future_event
            data: {"ignored":true}

            event: done
            data: {}

        """.trimIndent()

        val client = mockJsonClient { request ->
            capturedRequest = request
            respond(
                content = ssePayload,
                headers = headersOf(HttpHeaders.ContentType, "text/event-stream; charset=utf-8")
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(
                token = "jwt-stream",
                modelId = "balanced",
                baseUrl = "https://www.tang-ping.top"
            ),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "你好")),
            client = client
        ).toList()

        assertEquals("https://www.tang-ping.top/api/agent/chat", capturedRequest?.url.toString())
        assertEquals("jwt-stream", capturedRequest?.headers?.get(HttpHeaders.Authorization))
        assertEquals(ContentType.Text.EventStream.toString(), capturedRequest?.headers?.get(HttpHeaders.Accept))
        assertEquals(
            listOf(
                AgentLlmStreamEvent.TextDelta("你好！"),
                AgentLlmStreamEvent.TextDelta("\n"),
                AgentLlmStreamEvent.TextDelta("我是你的智能助手。"),
                AgentLlmStreamEvent.Completed
            ),
            events
        )
    }

    @Test
    fun streamChatCompletionEmitsMidStreamErrorEvent() = runBlocking {
        val ssePayload = """
            : connected

            event: delta
            data: {"text":"Partial"}

            event: error
            data: {"message":"upstream llm request timed out"}

        """.trimIndent()

        val client = mockJsonClient {
            respond(
                content = ssePayload,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString())
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(token = "jwt-stream", modelId = "deep"),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi")),
            client = client
        ).toList()

        assertEquals(
            listOf(
                AgentLlmStreamEvent.TextDelta("Partial"),
                AgentLlmStreamEvent.Failure(
                    message = "upstream llm request timed out",
                    type = AgentLlmErrorType.UpstreamError
                )
            ),
            events
        )
    }

    @Test
    fun streamChatCompletionMapsHttpErrorsBeforeStreaming() = runBlocking {
        val client = mockJsonClient {
            respond(
                content = """{"code":2,"message":"user not qualified to use ai function","data":{}}""",
                status = HttpStatusCode.Forbidden,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(token = "jwt-stream", modelId = "balanced"),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi")),
            client = client
        ).toList()

        assertEquals(
            listOf(
                AgentLlmStreamEvent.Failure(
                    message = "user not qualified to use ai function",
                    type = AgentLlmErrorType.NotQualified
                )
            ),
            events
        )
    }

    @Test
    fun streamChatCompletionHandlesJsonFallbackResponse() = runBlocking {
        val client = mockJsonClient {
            respond(
                content = """{"code":0,"message":"success","data":{"model_id":"fast","content":"JSON reply"}}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(token = "jwt-stream", modelId = "fast"),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi")),
            client = client
        ).toList()

        assertEquals(
            listOf(
                AgentLlmStreamEvent.TextDelta("JSON reply"),
                AgentLlmStreamEvent.Completed
            ),
            events
        )
    }

    @Test
    fun streamChatCompletionWithoutVisibleTextEmitsParseFailure() = runBlocking {
        val ssePayload = """
            : connected

            event: done
            data: {}

        """.trimIndent()

        val client = mockJsonClient {
            respond(
                content = ssePayload,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString())
            )
        }

        val events = AgentLlmNetworkHelper.streamChatCompletion(
            config = AgentLlmConfig(token = "jwt-stream", modelId = "balanced"),
            messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi")),
            client = client
        ).toList()

        assertEquals(
            listOf(
                AgentLlmStreamEvent.Failure(
                    message = AgentLlmNetworkHelper.PARSE_FAILURE_MESSAGE,
                    type = AgentLlmErrorType.ParseError
                )
            ),
            events
        )
    }

    @Test
    fun streamChatCompletionRethrowsCancellation() {
        val client = mockJsonClient {
            respond(
                content = "event: done\ndata: {}\n\n",
                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString())
            )
        }
        client.requestPipeline.intercept(HttpRequestPipeline.Phases.Before) {
            throw CancellationException("stream cancelled")
        }

        runBlocking {
            assertFailsWith<CancellationException> {
                AgentLlmNetworkHelper.streamChatCompletion(
                    config = AgentLlmConfig(token = "jwt-stream", modelId = "balanced"),
                    messages = listOf(AgentLlmMessage(role = AgentLlmRole.User, content = "Hi")),
                    client = client
                ).toList()
            }
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun mockJsonClient(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData
    ): HttpClient = HttpClient(MockEngine) {
        install(HttpTimeout)
        install(ContentNegotiation) {
            json(Json {
                encodeDefaults = true
                ignoreUnknownKeys = true
            })
        }
        engine {
            addHandler(handler)
        }
    }
}
