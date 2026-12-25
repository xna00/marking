package top.xna00.marking

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// =====================================================================
//  与 TS 服务端/扩展对齐的 API 契约类型
//  android/scripts/check-api-types.ts 会从本文件翻译生成 TS 类型，
//  并对 @marking/server 的 Api 类型做双向可赋值检查（npm run typecheck）。
// =====================================================================

/**
 * 标记 String 字段在 wire 上是固定字符串字面量联合。
 * 仅用于 Kotlin → TS 契约翻译；运行时字段仍保留 String，兼容服务端新增题型。
 */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.SOURCE)
annotation class TsStringUnion(vararg val values: String)

/**
 * 标记 List<T> 字段在 wire 上是定长元组。
 * 仅用于 Kotlin → TS 契约翻译，不改变 kotlinx.serialization 的 JSON 编码。
 */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.SOURCE)
annotation class TsTuple(val size: Int)

/** 评分标准行（对齐扩展 ConfigItem / 服务端 ai.ts ConfigItem）。 */
@Serializable
data class ConfigItem(
    val position: String,
    val points: Double,
    val markingCriteria: String,
)

/** 单题识别结果（对齐服务端 AIResultItem）。 */
@Serializable
data class AIResultItem(
    val text: String,
    val score: Int,
    val reason: String,
)

/** markImage/testMarkImage 请求体（对齐服务端 ai.ts ChatBody）。 */
@Serializable
data class MarkImageRequest(
    val model: String,
    val config: List<ConfigItem>,
    val imageUrl: String,
    @TsStringUnion("default", "short", "chineseEssay", "englishEssay")
    val questionType: String? = null,
    val diag: Diag? = null,
) {
    /** 诊断字段（对齐服务端 ChatBody.diag，仅服务端打日志，不参与评分）。 */
    @Serializable
    data class Diag(val rawUrls: List<String>? = null)
}

/** markImage 返回（对齐服务端 ai.ts markImage 返回类型）。 */
@Serializable
data class MarkImageResponse(
    val result: List<AIResultItem>,
    val markRecordId: Long,
    val usage: Usage,
)

/** 计费/余额用量（对齐服务端 markImage.usage / getBalance 公共字段）。 */
@Serializable
data class Usage(
    val confirmedCount: Int,
    val consumedCredits: Int,
    val totalCredits: Int,
    val remainingCredits: Int,
)

/** getBalance 返回（对齐服务端 ai.ts getBalance）。 */
@Serializable
data class Balance(
    val totalCredits: Int,
    val confirmedCount: Int,
    val consumedCredits: Int,
    val remainingCredits: Int,
)

/** getModels 单项（对齐服务端 admin/model-store getModels 返回 {label,id}）。 */
@Serializable
data class ModelItem(val label: String, val id: String)

/** getQuestionTypes 单项（对齐服务端 ai.ts getQuestionTypes 返回 {value,label}）。 */
@Serializable
data class QuestionTypeItem(
    @TsStringUnion("default", "short", "chineseEssay", "englishEssay")
    val value: String,
    val label: String,
)

/** wechat.qr 请求体（对齐服务端 wechat.qr）。 */
@Serializable
data class WechatQrRequest(val sceneParam: String)

/** wechat.qr 返回（对齐服务端 wechat.qr）。 */
@Serializable
data class WechatQrResponse(val url: String)

/** wechat.poll 请求体（对齐服务端 wechat.poll）。 */
@Serializable
data class WechatPollRequest(val uuid: String)

/** wechat.poll 返回（对齐服务端 wechat.poll：pending/expired/completed，completed 带 token/username）。 */
@Serializable
data class WechatPollResponse(
    val status: String,
    val token: String? = null,
    val username: String? = null,
)

/** currentUser 返回（对齐服务端 auth.currentUser）。 */
@Serializable
data class CurrentUser(val username: String)

/** 云同步 5 键整包（对齐 shared SyncPayload / 扩展 settingsSync.ts）。 */
@Serializable
data class SyncPayload(
    @SerialName("aiModel_v4") val aiModel: String? = null,
    @SerialName("criteriaConfig") val criteriaConfig: List<ConfigItem>? = null,
    @SerialName("aiDelay") @TsTuple(2) val aiDelay: List<Int>? = null,
    @SerialName("aiResultFontSize") val aiResultFontSize: Int? = null,
    @SerialName("questionType") val questionType: String? = null,
)

/** getSettings 返回（对齐服务端 userSettings.getSettings；data 为 null 表示新用户）。 */
@Serializable
data class GetSettingsResponse(
    val data: SyncPayload?,
    val updatedAt: String?,
)

/** saveSettings 请求体（对齐服务端 userSettings.saveSettings(body:{data})）。 */
@Serializable
data class SaveSettingsRequest(val data: SyncPayload)

/** saveSettings 返回（对齐服务端 userSettings.saveSettings）。 */
@Serializable
data class SaveSettingsResponse(val updatedAt: String)

/** 后端站点根（pathname 以 /api/ 开头；端点 path 已含 /api 前缀，此处只拼接 origin）。 */
const val API_ORIGIN = "https://marking.112287.xyz"

/** 无请求参数的 API 占位类型：脚本会校验 TS 侧参数元组为 []。 */
object NoRequest

/**
 * API 契约三元组：(pathname, 请求参数类型, 响应类型)。
 * 脚本会解析本文件的 ApiEndpoint 定义，按 pathname 从服务端 Api 类型中取对应端点，
 * 再校验请求类型和响应类型是否与 Kotlin 定义双向可赋值。
 */
class ApiEndpoint<Req, Resp>(val path: String)

val AI_MARK_IMAGE = ApiEndpoint<MarkImageRequest, MarkImageResponse>("/api/ai/markImage")
val AI_TEST_MARK_IMAGE = ApiEndpoint<MarkImageRequest, List<AIResultItem>>("/api/ai/testMarkImage")
val AI_GET_BALANCE = ApiEndpoint<NoRequest, Balance>("/api/ai/getBalance")
val AI_GET_MODELS = ApiEndpoint<NoRequest, List<ModelItem>>("/api/ai/getModels")
val AI_GET_QUESTION_TYPES = ApiEndpoint<NoRequest, List<QuestionTypeItem>>("/api/ai/getQuestionTypes")
val USER_SETTINGS_GET = ApiEndpoint<NoRequest, GetSettingsResponse>("/api/userSettings/getSettings")
val USER_SETTINGS_SAVE = ApiEndpoint<SaveSettingsRequest, SaveSettingsResponse>("/api/userSettings/saveSettings")
val WECHAT_QR = ApiEndpoint<WechatQrRequest, WechatQrResponse>("/api/wechat/qr")
val WECHAT_POLL = ApiEndpoint<WechatPollRequest, WechatPollResponse>("/api/wechat/poll")
val CURRENT_USER = ApiEndpoint<NoRequest, CurrentUser>("/api/currentUser")

/** 全部端点列表（新增端点时同时加入这里）；客户端直接复用上面的类型化端点。 */
val API_ENDPOINTS = listOf(
    AI_MARK_IMAGE,
    AI_TEST_MARK_IMAGE,
    AI_GET_BALANCE,
    AI_GET_MODELS,
    AI_GET_QUESTION_TYPES,
    USER_SETTINGS_GET,
    USER_SETTINGS_SAVE,
    WECHAT_QR,
    WECHAT_POLL,
    CURRENT_USER,
)
