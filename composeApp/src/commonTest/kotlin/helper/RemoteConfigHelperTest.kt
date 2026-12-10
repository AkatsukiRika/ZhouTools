package helper

import constant.TabConstants
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class RemoteConfigHelperTest {

    private class InMemoryRemoteConfigStorage(
        override var etag: String = "",
        override var version: String = "",
        override var configsJson: String = "{}",
        override var lastFetchTime: Long = 0L,
        override var baseUrl: String = "",
        var homeTabListValue: String = TabConstants.DEFAULT_HOME_TAB_LIST
    ) : RemoteConfigStorage {
        var setHomeTabListCalls: Int = 0

        override suspend fun getHomeTabList(): String = homeTabListValue

        override suspend fun setHomeTabList(value: String) {
            homeTabListValue = value
            setHomeTabListCalls++
        }
    }

    private fun createMockClient(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData
    ): HttpClient {
        return HttpClient(MockEngine { request -> handler(request) })
    }

    @Test
    fun buildRemoteConfigUrlNormalizesBaseUrlAndFallsBackToDefault() {
        assertEquals(
            "https://www.tang-ping.top/api/remote-config",
            RemoteConfigHelper.buildRemoteConfigUrl("")
        )
        assertEquals(
            "https://www.tang-ping.top/api/remote-config",
            RemoteConfigHelper.buildRemoteConfigUrl("   ")
        )
        assertEquals(
            "http://localhost:2096/api/remote-config",
            RemoteConfigHelper.buildRemoteConfigUrl("http://localhost:2096/")
        )
        assertEquals(
            "https://custom.example.com/api/remote-config",
            RemoteConfigHelper.buildRemoteConfigUrl("https://custom.example.com///")
        )
    }

    @Test
    fun fetchAndActivatePersistsConfigsAndUpdatesHomeTabListOn200() = runBlocking {
        var capturedRequest: HttpRequestData? = null
        val storage = InMemoryRemoteConfigStorage()
        val client = createMockClient { request ->
            capturedRequest = request
            respond(
                content = """
                    {
                      "code": 0,
                      "message": "success",
                      "data": {
                        "version": "9438f9f1a6f756a8f147c07b157a9942",
                        "updated_at": "2026-12-10T13:55:00.000Z",
                        "configs": {
                          "home_tab_list": [
                            "tab_schedule",
                            "tab_memo",
                            "tab_agent",
                            "tab_deposit",
                            "tab_settings"
                          ],
                          "example_feature_enabled": true
                        }
                      }
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString()),
                    HttpHeaders.ETag to listOf("\"9438f9f1a6f756a8f147c07b157a9942\"")
                )
            )
        }

        val result = RemoteConfigHelper.fetchAndActivateInternal(
            baseUrl = "https://www.tang-ping.top",
            client = client,
            nowProvider = { 1_000_000L },
            storage = storage
        )

        val updated = assertIs<RemoteConfigFetchResult.Updated>(result)
        assertEquals(HttpMethod.Get, capturedRequest?.method)
        assertEquals("https://www.tang-ping.top/api/remote-config", capturedRequest?.url.toString())
        assertNull(capturedRequest?.headers?.get(HttpHeaders.Authorization))
        assertNull(capturedRequest?.headers?.get(HttpHeaders.IfNoneMatch))

        assertEquals("9438f9f1a6f756a8f147c07b157a9942", updated.version)
        assertEquals("\"9438f9f1a6f756a8f147c07b157a9942\"", updated.etag)
        assertEquals("\"9438f9f1a6f756a8f147c07b157a9942\"", storage.etag)
        assertEquals("9438f9f1a6f756a8f147c07b157a9942", storage.version)
        assertEquals(1_000_000L, storage.lastFetchTime)
        assertEquals("https://www.tang-ping.top", storage.baseUrl)
        assertEquals(
            "[\"tab_schedule\",\"tab_memo\",\"tab_agent\",\"tab_deposit\",\"tab_settings\"]",
            storage.homeTabListValue
        )
        assertEquals(1, storage.setHomeTabListCalls)
        assertEquals(
            true,
            RemoteConfigHelper.getCachedConfigs(storage)["example_feature_enabled"]?.jsonPrimitive?.booleanOrNull
        )
    }

    @Test
    fun fetchAndActivateSendsIfNoneMatchAndKeepsCacheOn304() = runBlocking {
        var capturedRequest: HttpRequestData? = null
        val cachedTabs = "[\"tab_schedule\",\"tab_settings\"]"
        val storage = InMemoryRemoteConfigStorage(
            etag = "\"v1-hash\"",
            version = "v1-hash",
            configsJson = """{"home_tab_list":["tab_schedule","tab_settings"]}""",
            lastFetchTime = 1_000L,
            baseUrl = "https://www.tang-ping.top",
            homeTabListValue = cachedTabs
        )
        val client = createMockClient { request ->
            capturedRequest = request
            respond(
                content = "",
                status = HttpStatusCode.NotModified,
                headers = headersOf(HttpHeaders.ETag, "\"v1-hash\"")
            )
        }

        val result = RemoteConfigHelper.fetchAndActivateInternal(
            baseUrl = "https://www.tang-ping.top",
            minFetchIntervalMs = 60_000L,
            client = client,
            nowProvider = { 100_000L },
            storage = storage
        )

        val notModified = assertIs<RemoteConfigFetchResult.NotModified>(result)
        assertEquals("\"v1-hash\"", capturedRequest?.headers?.get(HttpHeaders.IfNoneMatch))
        assertEquals("\"v1-hash\"", notModified.etag)
        assertEquals(100_000L, storage.lastFetchTime)
        assertEquals(cachedTabs, storage.homeTabListValue)
        assertEquals(0, storage.setHomeTabListCalls)
    }

    @Test
    fun fetchAndActivateRespectsCooldownUnlessForced() = runBlocking {
        var requestCount = 0
        val storage = InMemoryRemoteConfigStorage(
            etag = "\"v1\"",
            lastFetchTime = 10_000L,
            baseUrl = "https://www.tang-ping.top"
        )
        val client = createMockClient {
            requestCount++
            respond(
                content = "",
                status = HttpStatusCode.NotModified,
                headers = headersOf(HttpHeaders.ETag, "\"v1\"")
            )
        }

        val skipped = RemoteConfigHelper.fetchAndActivateInternal(
            force = false,
            baseUrl = "https://www.tang-ping.top",
            minFetchIntervalMs = 300_000L,
            client = client,
            nowProvider = { 50_000L },
            storage = storage
        )
        assertIs<RemoteConfigFetchResult.SkippedByCooldown>(skipped)
        assertEquals(0, requestCount)

        val forced = RemoteConfigHelper.fetchAndActivateInternal(
            force = true,
            baseUrl = "https://www.tang-ping.top",
            minFetchIntervalMs = 300_000L,
            client = client,
            nowProvider = { 50_000L },
            storage = storage
        )
        assertIs<RemoteConfigFetchResult.NotModified>(forced)
        assertEquals(1, requestCount)
        assertEquals(50_000L, storage.lastFetchTime)
    }

    @Test
    fun switchingBaseUrlBypassesCooldownAndDropsPreviousEtag() = runBlocking {
        var capturedRequest: HttpRequestData? = null
        val storage = InMemoryRemoteConfigStorage(
            etag = "\"old-server-etag\"",
            version = "old-server-etag",
            lastFetchTime = 10_000L,
            baseUrl = "https://www.tang-ping.top"
        )
        val client = createMockClient { request ->
            capturedRequest = request
            respond(
                content = """
                    {
                      "code": 0,
                      "message": "success",
                      "data": {
                        "version": "local-v2",
                        "configs": {
                          "home_tab_list": ["tab_agent", "tab_settings"]
                        }
                      }
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }

        val result = RemoteConfigHelper.fetchAndActivateInternal(
            force = false,
            baseUrl = "http://localhost:2096/",
            minFetchIntervalMs = 300_000L,
            client = client,
            nowProvider = { 12_000L },
            storage = storage
        )

        val updated = assertIs<RemoteConfigFetchResult.Updated>(result)
        assertEquals("http://localhost:2096/api/remote-config", capturedRequest?.url.toString())
        assertNull(capturedRequest?.headers?.get(HttpHeaders.IfNoneMatch))
        assertEquals("\"local-v2\"", updated.etag)
        assertEquals("http://localhost:2096", storage.baseUrl)
        assertEquals("[\"tab_agent\",\"tab_settings\"]", storage.homeTabListValue)
    }

    @Test
    fun failurePreservesExistingCachedConfigAndTimestamp() = runBlocking {
        val cachedTabs = "[\"tab_memo\",\"tab_settings\"]"
        val storage = InMemoryRemoteConfigStorage(
            etag = "\"v1\"",
            version = "v1",
            configsJson = """{"home_tab_list":["tab_memo","tab_settings"]}""",
            lastFetchTime = 5_000L,
            baseUrl = "https://www.tang-ping.top",
            homeTabListValue = cachedTabs
        )
        val client = createMockClient {
            respond(
                content = """{"code":1,"message":"internal error"}""",
                status = HttpStatusCode.InternalServerError
            )
        }

        val result = RemoteConfigHelper.fetchAndActivateInternal(
            force = true,
            baseUrl = "https://www.tang-ping.top",
            client = client,
            nowProvider = { 99_000L },
            storage = storage
        )

        assertIs<RemoteConfigFetchResult.Failure>(result)
        assertEquals("\"v1\"", storage.etag)
        assertEquals("v1", storage.version)
        assertEquals(5_000L, storage.lastFetchTime)
        assertEquals(cachedTabs, storage.homeTabListValue)
        assertEquals(0, storage.setHomeTabListCalls)
    }

    @Test
    fun extractHomeTabListFallsBackToDefaultWhenMissingOrInvalidAndSupportsStringifiedArray() {
        val missing = Json.parseToJsonElement("""{}""").jsonObject
        assertEquals(TabConstants.DEFAULT_HOME_TAB_LIST, RemoteConfigHelper.extractHomeTabListJson(missing))

        val invalidType = Json.parseToJsonElement("""{"home_tab_list": {"a": 1}}""").jsonObject
        assertEquals(TabConstants.DEFAULT_HOME_TAB_LIST, RemoteConfigHelper.extractHomeTabListJson(invalidType))

        val emptyArray = Json.parseToJsonElement("""{"home_tab_list": []}""").jsonObject
        assertEquals(TabConstants.DEFAULT_HOME_TAB_LIST, RemoteConfigHelper.extractHomeTabListJson(emptyArray))

        val stringifiedArray = Json.parseToJsonElement(
            """{"home_tab_list": "[\"tab_schedule\",\"tab_settings\"]"}"""
        ).jsonObject
        assertEquals(
            "[\"tab_schedule\",\"tab_settings\"]",
            RemoteConfigHelper.extractHomeTabListJson(stringifiedArray)
        )
    }
}
