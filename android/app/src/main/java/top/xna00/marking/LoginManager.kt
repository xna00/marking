package top.xna00.marking

import android.content.Context
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/**
 * 自家后端（marking.112287.xyz）微信扫码登录，对齐扩展 Login.tsx：
 * POST /api/wechat/qr {sceneParam: uuid} → {url}（二维码内容）
 * POST /api/wechat/poll {uuid} 轮询 → {status, token?, username?}（completed 拿 token）
 *
 * token 是评分 API 的 Bearer 凭证（独立于第三方改卷平台 cookie）。存 SharedPreferences。
 */
class LoginManager(context: Context) {
    private val prefs = context.getSharedPreferences("marking", Context.MODE_PRIVATE)
    private val client = OkHttpClient()
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    /**
     * 开始登录：生成 uuid → 拉二维码内容（onQr 回调，后台线程）→ 轮询直到 completed/expired。
     * 回调都在后台线程，调用方自行切主线程。
     */
    fun startLogin(
        onQr: (String) -> Unit,
        onToken: (String, String) -> Unit,
        onError: (String) -> Unit,
    ) {
        val uuid = UUID.randomUUID().toString()
        inBackground {
            try {
                val qrResp = post(WECHAT_QR, WechatQrRequest(uuid))
                onQr(qrResp.url)
                // 对齐扩展 poll 间隔 2s
                while (true) {
                    Thread.sleep(2000)
                    val p = post(WECHAT_POLL, WechatPollRequest(uuid))
                    when (p.status) {
                        "completed" -> {
                            val token = p.token ?: error("poll completed 但缺少 token")
                            // poll 返回的 username 是 externalUserId（内部 ID），不是显示名；
                            // 对齐扩展：另调 currentUser（带 Bearer）拿 user.username。
                            val username = runCatching { currentUsername(token) }
                                .getOrDefault(p.username.orEmpty())
                            prefs.edit()
                                .putString(KEY_TOKEN, token)
                                .putString(KEY_USERNAME, username)
                                .apply()
                            onToken(token, username)
                            return@inBackground
                        }
                        "expired" -> {
                            onError("二维码已过期，请重新扫码")
                            return@inBackground
                        }
                        else -> {
                            // pending / 未知状态：继续轮询（对齐扩展 Login.tsx 只认 completed/expired）
                        }
                    }
                }
            } catch (e: Exception) {
                onError("登录失败: ${e.message}")
            }
        }
    }

    fun token(): String? = prefs.getString(KEY_TOKEN, null)
    fun username(): String? = prefs.getString(KEY_USERNAME, null)
    fun isLoggedIn(): Boolean = !token().isNullOrBlank()

    /** 已登录时后台调 currentUser 刷新显示名（对齐扩展 mount 时 api.currentUser）；回调后台线程。 */
    fun refreshUsername(onResult: (String?) -> Unit) {
        val t = token() ?: run { onResult(null); return }
        inBackground {
            try {
                val name = currentUsername(t)
                prefs.edit().putString(KEY_USERNAME, name).apply()
                onResult(name)
            } catch (e: Exception) {
                onResult(null)
            }
        }
    }

    fun logout() {
        prefs.edit().remove(KEY_TOKEN).remove(KEY_USERNAME).apply()
    }

    /** 后台线程执行（对齐旧 Thread{}.start()；block 内可用 return@inBackground 提前结束）。 */
    private fun inBackground(block: () -> Unit) {
        Thread(block).start()
    }

    /** POST 参数数组（服务端 apiHandler 用 fn(...params) 展开，body 必须是数组）。 */
    private inline fun <reified Req, reified Resp> post(
        endpoint: ApiEndpoint<Req, Resp>, body: Req, token: String? = null,
    ): Resp {
        val req = Request.Builder()
            .url(BASE_URL + endpoint.path)
            .apply { if (!token.isNullOrBlank()) header("Authorization", "Bearer $token") }
            .header("User-Agent", ApiClientInfo.USER_AGENT)
            .header("Version", ApiClientInfo.VERSION)
            .post(json.encodeToString(listOf(body)).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return exec<Resp>(req)
    }

    /** POST 空参数数组（对齐 currentUser 等无参接口）。 */
    private inline fun <reified Resp> postNoBody(
        endpoint: ApiEndpoint<NoRequest, Resp>, token: String,
    ): Resp {
        val req = Request.Builder()
            .url(BASE_URL + endpoint.path)
            .header("Authorization", "Bearer $token")
            .header("User-Agent", ApiClientInfo.USER_AGENT)
            .header("Version", ApiClientInfo.VERSION)
            .post("[]".toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return exec<Resp>(req)
    }

    /** 执行请求并解码响应；非 2xx 抛异常。 */
    private inline fun <reified Resp> exec(req: Request): Resp {
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RuntimeException("HTTP ${resp.code}: ${resp.body?.string()}")
            }
            return json.decodeFromString<Resp>(resp.body!!.string())
        }
    }

    /** 调 currentUser（POST /api/currentUser + Bearer）拿显示名 username。 */
    private fun currentUsername(token: String): String =
        postNoBody(CURRENT_USER, token).username

    private companion object {
        const val BASE_URL = API_ORIGIN
        const val KEY_TOKEN = "authToken"
        const val KEY_USERNAME = "username"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
