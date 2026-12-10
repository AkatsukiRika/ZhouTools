package helper

import constant.TabConstants
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.lighthousegames.logging.logging
import store.AppFlowStore
import store.AppStore
import util.TimeUtil

data class RemoteConfigSnapshot(
    val version: String = "",
    val etag: String = "",
    val lastFetchTime: Long = 0L,
    val baseUrl: String = ""
)

sealed interface RemoteConfigFetchResult {
    data class Updated(
        val version: String,
        val etag: String,
        val updatedAt: String?,
        val configs: JsonObject
    ) : RemoteConfigFetchResult

    data class NotModified(
        val etag: String
    ) : RemoteConfigFetchResult

    data object SkippedByCooldown : RemoteConfigFetchResult

    data class Failure(
        val reason: String,
        val cause: Throwable? = null
    ) : RemoteConfigFetchResult
}

internal interface RemoteConfigStorage {
    var etag: String
    var version: String
    var configsJson: String
    var lastFetchTime: Long
    var baseUrl: String

    suspend fun getHomeTabList(): String
    suspend fun setHomeTabList(value: String)
}

internal object AppRemoteConfigStorage : RemoteConfigStorage {
    override var etag: String
        get() = AppStore.remoteConfigEtag
        set(value) {
            AppStore.remoteConfigEtag = value
        }

    override var version: String
        get() = AppStore.remoteConfigVersion
        set(value) {
            AppStore.remoteConfigVersion = value
        }

    override var configsJson: String
        get() = AppStore.remoteConfigJson
        set(value) {
            AppStore.remoteConfigJson = value
        }

    override var lastFetchTime: Long
        get() = AppStore.remoteConfigLastFetchTime
        set(value) {
            AppStore.remoteConfigLastFetchTime = value
        }

    override var baseUrl: String
        get() = AppStore.remoteConfigBaseUrl
        set(value) {
            AppStore.remoteConfigBaseUrl = value
        }

    override suspend fun getHomeTabList(): String = AppFlowStore.homeTabList.first()

    override suspend fun setHomeTabList(value: String) {
        AppFlowStore.setHomeTabList(value)
    }
}

object RemoteConfigHelper {
    private const val REMOTE_CONFIG_ENDPOINT = "/api/remote-config"
    private const val KEY_CODE = "code"
    private const val KEY_MESSAGE = "message"
    private const val KEY_DATA = "data"
    private const val KEY_VERSION = "version"
    private const val KEY_UPDATED_AT = "updated_at"
    private const val KEY_CONFIGS = "configs"
    private const val KEY_HOME_TAB_LIST = "home_tab_list"
    private const val CODE_SUCCESS = 0

    const val DEFAULT_MIN_FETCH_INTERVAL_MS = 5 * 60 * 1000L

    private const val CONNECT_TIMEOUT_MS = 8_000L
    private const val REQUEST_TIMEOUT_MS = 10_000L
    private const val SOCKET_TIMEOUT_MS = 8_000L

    private val logger = logging("RemoteConfig")
    private val json = Json { ignoreUnknownKeys = true }
    private val stringListSerializer = ListSerializer(String.serializer())
    private val fetchMutex = Mutex()

    private fun logDebug(message: () -> String) {
        runCatching { logger.d { message() } }
    }

    private fun logInfo(message: () -> String) {
        runCatching { logger.i { message() } }
    }

    private fun logWarn(cause: Throwable? = null, message: () -> String) {
        runCatching {
            if (cause != null) {
                logger.w(cause) { message() }
            } else {
                logger.w { message() }
            }
        }
    }

    private val defaultHttpClient by lazy {
        HttpClient {
            install(HttpTimeout) {
                connectTimeoutMillis = CONNECT_TIMEOUT_MS
                requestTimeoutMillis = REQUEST_TIMEOUT_MS
                socketTimeoutMillis = SOCKET_TIMEOUT_MS
            }
        }
    }

    internal fun normalizeBaseUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return trimmed.ifEmpty { NetworkHelper.DEFAULT_SERVER_BASE_URL }
    }

    internal fun buildRemoteConfigUrl(baseUrl: String): String {
        return "${normalizeBaseUrl(baseUrl)}$REMOTE_CONFIG_ENDPOINT"
    }

    fun getSnapshot(): RemoteConfigSnapshot = getSnapshot(AppRemoteConfigStorage)

    internal fun getSnapshot(storage: RemoteConfigStorage): RemoteConfigSnapshot {
        return RemoteConfigSnapshot(
            version = storage.version,
            etag = storage.etag,
            lastFetchTime = storage.lastFetchTime,
            baseUrl = storage.baseUrl
        )
    }

    fun getCachedConfigs(): JsonObject = getCachedConfigs(AppRemoteConfigStorage)

    internal fun getCachedConfigs(storage: RemoteConfigStorage): JsonObject {
        return runCatching {
            json.parseToJsonElement(storage.configsJson).jsonObject
        }.getOrElse {
            JsonObject(emptyMap())
        }
    }

    suspend fun fetchAndActivate(
        force: Boolean = false,
        baseUrl: String = NetworkHelper.getBaseUrl(),
        minFetchIntervalMs: Long = DEFAULT_MIN_FETCH_INTERVAL_MS
    ): RemoteConfigFetchResult {
        return fetchAndActivateInternal(
            force = force,
            baseUrl = baseUrl,
            minFetchIntervalMs = minFetchIntervalMs,
            client = defaultHttpClient,
            nowProvider = TimeUtil::currentTimeMillis,
            storage = AppRemoteConfigStorage
        )
    }

    internal suspend fun fetchAndActivateInternal(
        force: Boolean = false,
        baseUrl: String = NetworkHelper.DEFAULT_SERVER_BASE_URL,
        minFetchIntervalMs: Long = DEFAULT_MIN_FETCH_INTERVAL_MS,
        client: HttpClient = defaultHttpClient,
        nowProvider: () -> Long = TimeUtil::currentTimeMillis,
        storage: RemoteConfigStorage = AppRemoteConfigStorage
    ): RemoteConfigFetchResult = fetchMutex.withLock {
        val normalizedBaseUrl = normalizeBaseUrl(baseUrl)
        val now = nowProvider()
        val isSameServer = storage.baseUrl == normalizedBaseUrl

        if (!force && isSameServer && minFetchIntervalMs > 0L && storage.lastFetchTime > 0L) {
            val elapsed = now - storage.lastFetchTime
            if (elapsed in 0 until minFetchIntervalMs) {
                logDebug { "Skip remote config fetch within cooldown (${elapsed}ms < ${minFetchIntervalMs}ms)" }
                return@withLock RemoteConfigFetchResult.SkippedByCooldown
            }
        }

        val url = "$normalizedBaseUrl$REMOTE_CONFIG_ENDPOINT"
        val cachedEtag = if (isSameServer) storage.etag.trim() else ""

        return@withLock try {
            val response = withContext(Dispatchers.IO) {
                client.get(url) {
                    if (cachedEtag.isNotEmpty()) {
                        header(HttpHeaders.IfNoneMatch, cachedEtag)
                    }
                }
            }

            when (response.status) {
                HttpStatusCode.NotModified -> {
                    val latestEtag = response.headers[HttpHeaders.ETag]
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: cachedEtag
                    storage.etag = latestEtag
                    storage.lastFetchTime = now
                    storage.baseUrl = normalizedBaseUrl
                    logInfo { "Remote config not modified (304), etag=$latestEtag" }
                    RemoteConfigFetchResult.NotModified(latestEtag)
                }

                HttpStatusCode.OK -> {
                    val bodyText = withContext(Dispatchers.IO) { response.bodyAsText() }
                    val root = json.parseToJsonElement(bodyText) as? JsonObject
                        ?: return@withLock RemoteConfigFetchResult.Failure("Invalid JSON root")

                    val code = root[KEY_CODE]?.jsonPrimitive?.intOrNull
                    if (code != CODE_SUCCESS) {
                        val message = root[KEY_MESSAGE]?.jsonPrimitive?.contentOrNull ?: "Unknown error"
                        logWarn { "Remote config fetch returned business error: code=$code, message=$message" }
                        return@withLock RemoteConfigFetchResult.Failure("Business error($code): $message")
                    }

                    val data = root[KEY_DATA] as? JsonObject
                        ?: return@withLock RemoteConfigFetchResult.Failure("Missing data object")
                    val configs = data[KEY_CONFIGS] as? JsonObject
                        ?: return@withLock RemoteConfigFetchResult.Failure("Missing configs object")

                    val version = data[KEY_VERSION]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val updatedAt = data[KEY_UPDATED_AT]?.jsonPrimitive?.contentOrNull
                    val etag = response.headers[HttpHeaders.ETag]
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: version.takeIf { it.isNotBlank() }?.let { "\"$it\"" }
                        ?: ""

                    storage.etag = etag
                    storage.version = version
                    storage.configsJson = configs.toString()
                    storage.lastFetchTime = now
                    storage.baseUrl = normalizedBaseUrl

                    val latestHomeTabList = extractHomeTabListJson(configs)
                    val currentHomeTabList = storage.getHomeTabList()
                    if (latestHomeTabList != currentHomeTabList) {
                        storage.setHomeTabList(latestHomeTabList)
                    }

                    logInfo { "Remote config updated: version=$version, etag=$etag" }
                    RemoteConfigFetchResult.Updated(
                        version = version,
                        etag = etag,
                        updatedAt = updatedAt,
                        configs = configs
                    )
                }

                else -> {
                    val statusDesc = "HTTP ${response.status.value} ${response.status.description}"
                    logWarn { "Remote config fetch failed: $statusDesc" }
                    RemoteConfigFetchResult.Failure(statusDesc)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarn(e) { "Remote config fetch exception: ${e.message}" }
            RemoteConfigFetchResult.Failure(e.message ?: "Network error", e)
        }
    }

    internal fun extractHomeTabListJson(configs: JsonObject): String {
        val rawElement = configs[KEY_HOME_TAB_LIST]
        if (rawElement == null || rawElement is JsonNull) {
            return TabConstants.DEFAULT_HOME_TAB_LIST
        }

        val keys: List<String>? = when (rawElement) {
            is JsonArray -> {
                rawElement
                    .mapNotNull { item ->
                        (item as? JsonPrimitive)?.takeIf { it.isString }?.content
                    }
                    .takeIf { it.isNotEmpty() }
            }

            is JsonPrimitive -> {
                if (rawElement.isString) {
                    runCatching {
                        json.decodeFromString(stringListSerializer, rawElement.content)
                    }.getOrNull()?.takeIf { it.isNotEmpty() }
                } else {
                    null
                }
            }

            else -> null
        }

        return if (keys.isNullOrEmpty()) {
            TabConstants.DEFAULT_HOME_TAB_LIST
        } else {
            json.encodeToString(stringListSerializer, keys)
        }
    }
}
