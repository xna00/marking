package top.xna00.marking

import android.os.Build

/**
 * 安卓端调用自家后端 API 时的客户端标识（对齐扩展 fetcher 的 Version 头）：
 * User-Agent 让服务端一眼区分请求来自安卓/扩展/网页，Version 与扩展一致，
 * 供服务端按客户端版本做兼容分支或审计。仅用于我们自己的后端请求。
 */
object ApiClientInfo {
    val USER_AGENT = "MarkingAndroid/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})"
    const val VERSION = BuildConfig.VERSION_NAME
}
