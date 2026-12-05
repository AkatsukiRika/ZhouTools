package helper

import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import model.records.DepositMonth
import model.records.Memo
import model.records.Schedule
import model.records.TimeCardRecords
import model.request.DepositSyncRequest
import model.request.LoginRequest
import model.request.MemoSyncRequest
import model.request.RegisterRequest
import model.request.ScheduleSyncRequest
import model.request.TimeCardSyncRequest
import store.AppStore

object NetworkHelper {
    private const val KEY_CODE = "code"
    private const val KEY_MESSAGE = "message"
    private const val KEY_DATA = "data"
    private const val KEY_TOKEN = "token"
    private const val KEY_USERNAME = "username"
    private const val KEY_MEMOS = "memos"
    private const val KEY_SCHEDULES = "schedules"
    private const val KEY_DEPOSIT_MONTHS = "deposit_months"
    private const val KEY_IS_VALID = "is_valid"
    private const val KEY_AUTH = "Authorization"
    private const val KEY_YEAR = "year"
    private const val CODE_SUCCESS = 0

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

    const val DEFAULT_SERVER_BASE_URL = "https://www.tang-ping.top"

    fun getBaseUrl(): String {
        val customUrl = AppStore.customServerUrl.trim().trimEnd('/')
        return customUrl.ifEmpty { DEFAULT_SERVER_BASE_URL }
    }

    /**
     * @return First in pair indicates whether login is performed successfully.
     * Second in pair is error message when login failed; JWT token when login succeeded.
     */
    suspend fun login(request: LoginRequest): Pair<Boolean, String?> {
        try {
            val bodyText = httpClient.post(getBaseUrl() + "/api/login") {
                contentType(ContentType.Application.Json)
                setBody(request)
            }.bodyAsText()
            val jsonObject = Json.parseToJsonElement(bodyText) as JsonObject
            val code = jsonObject[KEY_CODE]?.jsonPrimitive?.intOrNull
            if (code == CODE_SUCCESS) {
                val data = jsonObject[KEY_DATA]?.jsonObject
                val token = data?.get(KEY_TOKEN)?.jsonPrimitive?.content
                return true to token
            } else {
                val message = jsonObject[KEY_MESSAGE]?.jsonPrimitive?.content
                return false to message
            }
        } catch (e: Exception) {
            e.printStackTrace()
            return false to null
        }
    }

    /**
     * @return error message when registration failed; null when registration succeeded.
     */
    suspend fun register(request: RegisterRequest) = try {
        val bodyText = httpClient.post(getBaseUrl() + "/api/signUp") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }.bodyAsText()
        val jsonObject = Json.parseToJsonElement(bodyText) as JsonObject
        val code = jsonObject[KEY_CODE]?.jsonPrimitive?.intOrNull
        if (code == CODE_SUCCESS) {
            null
        } else {
            val message = jsonObject[KEY_MESSAGE]?.jsonPrimitive?.content
            message
        }
    } catch (e: Exception) {
        e.message
    }

    /**
     * @return isSuccess to errorMessage
     */
    suspend fun sync(token: String, request: TimeCardSyncRequest): Pair<Boolean, String?> {
        return try {
            val bodyText = httpClient.post(getBaseUrl() + "/api/timeCard/sync") {
                contentType(ContentType.Application.Json)
                header(KEY_AUTH, token)
                setBody(request)
            }.bodyAsText()
            val jsonObject = Json.parseToJsonElement(bodyText) as JsonObject
            val code = jsonObject[KEY_CODE]?.jsonPrimitive?.intOrNull
            if (code == CODE_SUCCESS) {
                true to null
            } else {
                val message = jsonObject[KEY_MESSAGE]?.jsonPrimitive?.content
                false to message
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false to null
        }
    }

    suspend fun getServerTimeCards(token: String, username: String): TimeCardRecords? {
        return try {
            val bodyText = httpClient.get(getBaseUrl() + "/api/timeCard/get") {
                header(KEY_AUTH, token)
                parameter(KEY_USERNAME, username)
            }.bodyAsText()
            val jsonObject = Json.parseToJsonElement(bodyText) as JsonObject
            val code = jsonObject[KEY_CODE]?.jsonPrimitive?.intOrNull
            if (code == CODE_SUCCESS) {
                val json = Json { ignoreUnknownKeys = true }
                val data = jsonObject[KEY_DATA]?.jsonObject
                if (data != null) {
                    return json.decodeFromJsonElement<TimeCardRecords>(data)
                }
                null
            } else {
                null
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /**
     * @return isSuccess to errorMessage
     */
    suspend fun syncMemo(token: String, request: MemoSyncRequest): Pair<Boolean, String?> {
        return try {
            val bodyText = httpClient.post(getBaseUrl() + "/api/memo/sync") {
                contentType(ContentType.Application.Json)
                header(KEY_AUTH, token)
                setBody(request)
            }.bodyAsText()
            val jsonObject = Json.parseToJsonElement(bodyText) as JsonObject
            val code = jsonObject[KEY_CODE]?.jsonPrimitive?.intOrNull
            if (code == CODE_SUCCESS) {
                true to null
            } else {
                val message = jsonObject[KEY_MESSAGE]?.jsonPrimitive?.content
                false to message
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false to null
        }
    }

    suspend fun getServerMemos(token: String, username: String): List<Memo>? {
        return try {
            val bodyText = httpClient.get(getBaseUrl() + "/api/memo/get") {
                header(KEY_AUTH, token)
                parameter(KEY_USERNAME, username)
            }.bodyAsText()
            val jsonObject = Json.parseToJsonElement(bodyText) as JsonObject
            val code = jsonObject[KEY_CODE]?.jsonPrimitive?.intOrNull
            if (code == CODE_SUCCESS) {
                val json = Json { ignoreUnknownKeys = true }
                val data = jsonObject[KEY_DATA]?.jsonObject
                if (data != null) {
                    val resultList = mutableListOf<Memo>()
                    val memosJsonArray = data[KEY_MEMOS]?.jsonArray
                    memosJsonArray?.forEach {
                        resultList.add(json.decodeFromJsonElement(it))
                    }
                    return resultList
                }
                null
            } else {
                null
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /**
     * @return isSuccess to errorMessage
     */
    suspend fun syncSchedule(token: String, request: ScheduleSyncRequest): Pair<Boolean, String?> {
        return try {
            val bodyText = httpClient.post(getBaseUrl() + "/api/schedule/sync") {
                contentType(ContentType.Application.Json)
                header(KEY_AUTH, token)
                setBody(request)
            }.bodyAsText()
            val jsonObject = Json.parseToJsonElement(bodyText) as JsonObject
            val code = jsonObject[KEY_CODE]?.jsonPrimitive?.intOrNull
            if (code == CODE_SUCCESS) {
                true to null
            } else {
                val message = jsonObject[KEY_MESSAGE]?.jsonPrimitive?.content
                false to message
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false to null
        }
    }

    suspend fun getServerSchedules(token: String, username: String): List<Schedule>? {
        return try {
            val bodyText = httpClient.get(getBaseUrl() + "/api/schedule/get") {
                header(KEY_AUTH, token)
                parameter(KEY_USERNAME, username)
            }.bodyAsText()
            val jsonObject = Json.parseToJsonElement(bodyText) as JsonObject
            val code = jsonObject[KEY_CODE]?.jsonPrimitive?.intOrNull
            if (code == CODE_SUCCESS) {
                val json = Json { ignoreUnknownKeys = true }
                val data = jsonObject[KEY_DATA]?.jsonObject
                if (data != null) {
                    val resultList = mutableListOf<Schedule>()
                    val scheduleJsonArray = data[KEY_SCHEDULES]?.jsonArray
                    scheduleJsonArray?.forEach {
                        resultList.add(json.decodeFromJsonElement(it))
                    }
                    return resultList
                }
                null
            } else {
                null
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    suspend fun getHolidays(year: Int): JsonObject? {
        return try {
            val bodyText = httpClient.get(getBaseUrl() + "/api/schedule/holidays") {
                parameter(KEY_YEAR, year)
            }.bodyAsText()
            val jsonObject = Json.parseToJsonElement(bodyText) as JsonObject
            val code = jsonObject[KEY_CODE]?.jsonPrimitive?.intOrNull
            if (code == CODE_SUCCESS) {
                return jsonObject[KEY_DATA]?.jsonObject
            }
            null
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /**
     * @return isSuccess to errorMessage
     */
    suspend fun syncDepositMonths(token: String, request: DepositSyncRequest): Pair<Boolean, String?> {
        return try {
            val bodyText = httpClient.post(getBaseUrl() + "/api/deposit/sync") {
                contentType(ContentType.Application.Json)
                header(KEY_AUTH, token)
                setBody(request)
            }.bodyAsText()
            val jsonObject = Json.parseToJsonElement(bodyText) as JsonObject
            val code = jsonObject[KEY_CODE]?.jsonPrimitive?.intOrNull
            if (code == CODE_SUCCESS) {
                true to null
            } else {
                val message = jsonObject[KEY_MESSAGE]?.jsonPrimitive?.content
                false to message
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false to null
        }
    }

    suspend fun getServerDepositMonths(token: String, username: String): List<DepositMonth>? {
        return try {
            val bodyText = httpClient.get(getBaseUrl() + "/api/deposit/get") {
                header(KEY_AUTH, token)
                parameter(KEY_USERNAME, username)
            }.bodyAsText()
            val jsonObject = Json.parseToJsonElement(bodyText) as JsonObject
            val code = jsonObject[KEY_CODE]?.jsonPrimitive?.intOrNull
            if (code == CODE_SUCCESS) {
                val json = Json { ignoreUnknownKeys = true }
                val data = jsonObject[KEY_DATA]?.jsonObject
                if (data != null) {
                    val resultList = mutableListOf<DepositMonth>()
                    val depositMonthsJsonArray = data[KEY_DEPOSIT_MONTHS]?.jsonArray
                    depositMonthsJsonArray?.forEach {
                        resultList.add(json.decodeFromJsonElement(it))
                    }
                    return resultList
                }
                null
            } else {
                null
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    suspend fun checkTokenValidity(token: String): Boolean {
        return try {
            val bodyText = httpClient.post(getBaseUrl() + "/api/user/checkValidity") {
                header(KEY_AUTH, token)
            }.bodyAsText()
            val jsonObject = Json.parseToJsonElement(bodyText) as JsonObject
            val code = jsonObject[KEY_CODE]?.jsonPrimitive?.intOrNull
            if (code == CODE_SUCCESS) {
                val data = jsonObject[KEY_DATA]?.jsonObject
                if (data != null) {
                    val isValid = data[KEY_IS_VALID]?.jsonPrimitive?.booleanOrNull
                    return isValid ?: false
                }
            }
            false
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
}