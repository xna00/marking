package top.xna00.marking

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 应用内更新（仅 release 生效）：每次启动清旧 APK → 查自家服务端 update.json →
 * 有新版本静默下载 → 就绪后 MainActivity 弹窗引导安装。
 * 无轮询/无通知/无代理：极简。debug 直接跳过（不联网、不弹窗）。
 */
object UpdateChecker {
    private const val TAG = "MarkingUpdate"
    private const val UPDATE_META_URL = "https://marking.112287.xyz/update.json"
    private const val APK_NAME = "app-update.apk"

    /** 更新元数据（服务端 update.json，无 releaseNotes——不需要更新说明）。 */
    @Serializable
    data class UpdateMeta(
        val apk: ApkInfo? = null,
    )

    /** APK 更新信息（服务端 setUpdateUrl.ts 从 android/app/build.gradle 读取）。 */
    @Serializable
    data class ApkInfo(
        val versionCode: Int,
        val versionName: String,
        val downloadUrls: List<String>,
    )

    sealed interface State {
        data object Idle : State
        data class Ready(val meta: UpdateMeta) : State
    }

    var state by mutableStateOf<State>(State.Idle)
        private set

    /** 进程级守卫：Activity 重建（配置变化）不重复删/查/下。 */
    private var startedOnce = false
    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    /** MainActivity.onCreate 调（仅 release 实际执行）。 */
    fun onAppStart(context: Context) {
        if (BuildConfig.DEBUG) return
        if (startedOnce) return
        startedOnce = true
        Thread {
            try {
                // 1. 每次启动先删所有旧 APK（防残留/旧版本）
                apkDir(context).listFiles()?.forEach { it.delete() }
                // 2. 检查更新
                val meta = fetchMeta() ?: run {
                    Log.w(TAG, "检查更新：无元数据或网络失败")
                    return@Thread
                }
                val apk = meta.apk ?: run {
                    Log.w(TAG, "检查更新：无 APK 更新信息")
                    return@Thread
                }
                if (apk.versionCode <= BuildConfig.VERSION_CODE) return@Thread
                // 3. 静默下载（无进度 UI / 无通知）
                Log.i(TAG, "发现新版本 v${apk.versionName}（code=${apk.versionCode}），静默下载")
                if (downloadApk(context, apk) == null) {
                    Log.w(TAG, "下载失败 v${apk.versionName}")
                    return@Thread
                }
                // 4. 就绪 → 弹窗（MainActivity 观察 state）
                main.post { state = State.Ready(meta) }
            } catch (e: Exception) {
                Log.w(TAG, "更新检查异常: ${e.message}")
            }
        }.start()
    }

    /** 拉起系统安装器（弹窗「安装」按钮）。 */
    fun install(context: Context) {
        val apk = (state as? State.Ready)?.meta?.apk ?: return
        // Android 8+ 需「安装未知应用」权限，未授引导系统设置
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            Log.i(TAG, "未授权安装未知应用，跳系统设置")
            try {
                context.startActivity(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (_: Exception) {
            }
            return
        }
        Thread {
            try {
                val file = apkFile(context)
                if (!file.exists() || file.length() == 0L) return@Thread
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                Log.i(TAG, "已拉起安装器 v${apk.versionName}")
            } catch (e: Exception) {
                Log.w(TAG, "安装失败: ${e.message}")
            }
        }.start()
    }

    /** 弹窗「关闭」：本次不装，下次启动重新删/查/下。 */
    fun dismiss() {
        state = State.Idle
    }

    private fun fetchMeta(): UpdateMeta? = try {
        client.newCall(Request.Builder().url(UPDATE_META_URL).build()).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            json.decodeFromString<UpdateMeta>(resp.body?.string() ?: "")
        }
    } catch (e: Exception) {
        null
    }

    private fun downloadApk(context: Context, apk: ApkInfo): File? {
        // 支持多 URL：依次尝试，任一成功即返回（首个通常是主源）
        for (url in apk.downloadUrls) {
            val file = tryDownload(context, url)
            if (file != null) return file
        }
        return null
    }

    private fun tryDownload(context: Context, url: String): File? {
        val file = apkFile(context)
        return try {
            client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.byteStream()?.use { input ->
                    file.outputStream().use { out -> input.copyTo(out) }
                }
            }
            if (file.length() > 0) file else null
        } catch (e: Exception) {
            file.delete()
            null
        }
    }

    private fun apkDir(context: Context): File = File(context.cacheDir, "updates").apply { mkdirs() }

    private fun apkFile(context: Context): File = File(apkDir(context), APK_NAME)
}
