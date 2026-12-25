package top.xna00.marking

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// =====================================================================
//  类型化 API 客户端
// =====================================================================

/**
 * 自家后端评分/同步 API 类型化客户端（对齐插件 api.ts createHandler<Api>）：
 * 每个方法对应服务端一个 handler——路径 /api/<模块>/<方法>，getXxx 用 GET ?data=[]，
 * 其余 POST 且 body=参数数组。类型即契约：请求/响应均为强类型 DTO，字段名/类型编译期校验，
 * 不再手写 JSONObject/optInt 静默默认值。
 *
 * 阻塞式（内部自起线程），回调在后台线程，调用方自行切主线程——与既有 GradeManager 一致，
 * 不引入协程。401/API_UNAUTHORIZED 由调用方经 GradeError 判断按未登录处理。
 */
class MarkingApi {
    // 服务端 vision 大模型识别可能数十秒，OkHttp 默认 10s readTimeout 会超时，放宽到 3 分钟
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .callTimeout(200, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    /** 真实评分（对齐服务端 ai.markImage）。 */
    fun markImage(token: String, req: MarkImageRequest, onResult: (MarkImageResponse) -> Unit, onError: (GradeError) -> Unit) =
        post(AI_MARK_IMAGE, token, req, onResult, onError)

    /** 测试评分（不扣费，对齐服务端 ai.testMarkImage：返回 AIResultItem[] 数组，不是 markImage 包装对象）。 */
    fun testMarkImage(token: String, req: MarkImageRequest, onResult: (List<AIResultItem>) -> Unit, onError: (GradeError) -> Unit) =
        post(AI_TEST_MARK_IMAGE, token, req, onResult, onError)

    /** 余额/已用份数（对齐服务端 ai.getBalance）。 */
    fun getBalance(token: String, onResult: (Balance) -> Unit, onError: (GradeError) -> Unit) =
        get(AI_GET_BALANCE, token, onResult, onError)

    /** 模型列表（对齐服务端 ai.getModels）。 */
    fun getModels(onResult: (List<ModelItem>) -> Unit, onError: (String) -> Unit) =
        getList(AI_GET_MODELS, "", onResult, onError)

    /** 题型列表（对齐服务端 ai.getQuestionTypes）。 */
    fun getQuestionTypes(onResult: (List<QuestionTypeItem>) -> Unit, onError: (String) -> Unit) =
        getList(AI_GET_QUESTION_TYPES, "", onResult, onError)

    /** 配置云同步拉取（对齐服务端 userSettings.getSettings）。 */
    fun getSettings(token: String, onResult: (GetSettingsResponse) -> Unit, onError: (GradeError) -> Unit) =
        get(USER_SETTINGS_GET, token, onResult, onError)

    /** 配置云同步推送（对齐服务端 userSettings.saveSettings）。 */
    fun saveSettings(token: String, data: SyncPayload, onResult: () -> Unit, onError: (GradeError) -> Unit) =
        post(USER_SETTINGS_SAVE, token, SaveSettingsRequest(data), { _: SaveSettingsResponse -> onResult() }, onError)

    /** POST：body=参数数组（对齐 createHandler apply 的 JSON.stringify(argArray)）。 */
    private inline fun <reified Req, reified Resp> post(
        endpoint: ApiEndpoint<Req, Resp>, token: String, body: Req,
        crossinline onResult: (Resp) -> Unit, crossinline onError: (GradeError) -> Unit,
    ) = call<Resp>(endpoint.path, token,
        {
            Request.Builder()
                .url(BASE_URL + endpoint.path)
                .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
                .header("User-Agent", ApiClientInfo.USER_AGENT)
                .header("Version", ApiClientInfo.VERSION)
                .post(json.encodeToString(listOf(body)).toRequestBody(JSON_MEDIA_TYPE))
                .build()
        },
        onResult, onError)

    /** GET：?data=[]，响应为对象。 */
    private inline fun <Req, reified Resp> get(
        endpoint: ApiEndpoint<Req, Resp>, token: String,
        crossinline onResult: (Resp) -> Unit, crossinline onError: (GradeError) -> Unit,
    ) = call<Resp>(endpoint.path, token,
        {
            Request.Builder()
                .url("$BASE_URL${endpoint.path}?data=%5B%5D")
                .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
                .header("User-Agent", ApiClientInfo.USER_AGENT)
                .header("Version", ApiClientInfo.VERSION)
                .build()
        },
        onResult, onError)

    /** GET 列表接口（getModels/getQuestionTypes 无鉴权，响应为数组；onError 仅 message）。 */
    private inline fun <Req, reified Resp> getList(
        endpoint: ApiEndpoint<Req, Resp>, token: String,
        crossinline onResult: (Resp) -> Unit, crossinline onError: (String) -> Unit,
    ) = call<Resp>(endpoint.path, token,
        {
            Request.Builder()
                .url("$BASE_URL${endpoint.path}?data=%5B%5D")
                .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
                .header("User-Agent", ApiClientInfo.USER_AGENT)
                .header("Version", ApiClientInfo.VERSION)
                .build()
        },
        onResult, { onError(it.message) })

    /** 公共执行骨架：后台线程构建请求 → 执行 → 解码，非 2xx 转 GradeError。 */
    private inline fun <reified R> call(
        path: String, token: String, crossinline request: () -> Request,
        crossinline onResult: (R) -> Unit, crossinline onError: (GradeError) -> Unit,
    ) {
        Thread {
            try {
                val req = request()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val errText = resp.body?.string() ?: ""
                        android.util.Log.w("Api", "$path HTTP ${resp.code}: $errText")
                        throw GradeApiException(parseError(resp.code, errText))
                    }
                    val text = resp.body!!.string()
                    android.util.Log.d("Api", "$path ok len=${text.length}")
                    onResult(json.decodeFromString<R>(text))
                }
            } catch (e: GradeApiException) {
                onError(e.error)
            } catch (e: Exception) {
                android.util.Log.w("Api", "$path fail ${e.message}")
                onError(GradeError(0, null, e.message ?: "请求失败", null))
            }
        }.start()
    }

    private companion object {
        const val BASE_URL = API_ORIGIN
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /** 解析非 2xx 响应体为 GradeError（errorCode/message/rawContent 对齐扩展错误展示）。 */
        fun parseError(status: Int, errText: String): GradeError {
            var errorCode: String? = null
            var message = "HTTP $status"
            var rawContent: String? = null
            try {
                val obj = JSONObject(errText)
                errorCode = obj.optString("errorCode").takeIf { it.isNotBlank() }
                message = obj.optString("message").takeIf { it.isNotBlank() } ?: message
                rawContent = obj.optString("rawContent").takeIf { it.isNotBlank() }
            } catch (_: Exception) {
            }
            return GradeError(status, errorCode, message, rawContent)
        }
    }
}

/** 评分 API 错误（保留 errorCode/rawContent 供对齐扩展错误展示）。 */
data class GradeError(
    val status: Int,
    val errorCode: String?,
    val message: String,
    val rawContent: String?,
)

/** 内部异常：post/get 把非 2xx 统一转成 GradeError 抛出。 */
internal class GradeApiException(val error: GradeError) : Exception(error.message)

/** 模型下拉项：label 显示，value 传给评分 API（"auto" 由服务端解析为默认模型）。 */
data class ModelOption(val label: String, val value: String) {
    override fun toString(): String = label
}
