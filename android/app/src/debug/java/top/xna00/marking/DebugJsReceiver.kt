package top.xna00.marking

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * debug 专用 JS 注入入口（仅 debug 源集编译 + src/debug/AndroidManifest.xml 注册）。
 * 用法（显式组件广播，保证可达）：
 *   adb shell am broadcast -n top.xna00.marking.debug/top.xna00.marking.DebugJsReceiver \
 *     --es js "console.log('hi')"
 * 也支持 action 广播（同 action 即可）。release 不注册，不对外暴露任意 JS 执行。
 */
class DebugJsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val js = intent.getStringExtra("js") ?: return
        DebugJsHost.evaluate(js)
    }
}
