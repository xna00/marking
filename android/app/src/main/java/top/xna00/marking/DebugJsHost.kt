package top.xna00.marking

import android.os.Handler
import android.os.Looper
import android.webkit.WebView

/**
 * debug 专用 JS 注入宿主：持有进程级 WebView 引用，供 DebugJsReceiver 在主线程执行注入 JS。
 * 仅 debug 构建注册 DebugJsReceiver（见 src/debug/AndroidManifest.xml），release 无此对外入口。
 * 用于真机调试真实平台（视口/布局/DOM/评分链路），免去每次改代码重新 build。
 */
object DebugJsHost {
    private var webView: WebView? = null
    private val main = Handler(Looper.getMainLooper())

    fun attach(w: WebView) {
        webView = w
    }

    fun detach() {
        webView = null
    }

    /** 在主线程对 WebView 执行 JS；页面未加载/未挂载则忽略。 */
    fun evaluate(js: String) {
        main.post {
            val w = webView ?: return@post
            w.evaluateJavascript(js, null)
        }
    }
}
