package top.xna00.marking

import android.util.LruCache
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 拦截 WebView 的图片请求：页面加载时自动带 cookie 下载并缓存所有图片，
 * 「同步/评分」只需拿 URL 到缓存里找（对齐扩展用 chrome.debugger 抓包缓存的思路）。
 * shouldInterceptRequest 在非主线程回调，可安全同步下载。
 *
 * 等待语义（对齐扩展 deferred）：扩展在图片未到时会 await promise 挂起等待，而不是报错。
 * 这里同样用 CompletableFuture——同一 URL 并发请求只下载一次（复用），
 * 评分/同步点击时若图片还在下载中，await() 会阻塞到下载完成，避免误报"未缓存"。
 */
class NetworkImageCache(private val client: OkHttpClient) {

    private val cache = object : LruCache<String, Downloaded>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Downloaded) = value.bytes.size
    }

    // 进行中的下载：url -> future。同一 URL 并发到达时，后来者等待第一个下载者完成，避免重复下载。
    private val pending = ConcurrentHashMap<String, CompletableFuture<Downloaded>>()

    /**
     * 图片下载并缓存成功后的回调（在 WebView 请求线程回调，须自行切线程）。
     * AutoGrader 借此做「预评分」：图片一到缓存就提前 markImage（对齐扩展 logRequest
     * 的 responseReceived→aiHook，不等页面显示/轮询）。
     */
    var onImageCached: ((String) -> Unit)? = null

    /** shouldInterceptRequest 入口：图片请求 → 下载/缓存并返回给 WebView；非图片返回 null 走默认。 */
    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url.toString()
        val isImage = isImageRequest(request, url)
        if (!isImage) return null
        android.util.Log.d("ImgCache", "intercept image url=$url")

        cache.get(url)?.let {
            // 缓存命中也要通知（页面 reload 后图片已缓存，仍应触发预评分）
            notifyCached(url)
            return responseFor(it, url)
        }

        // 已有下载进行中 → 等待复用其结果；否则我是第一个下载者。
        val future = pending.putIfAbsent(url, CompletableFuture<Downloaded>())
        if (future != null) {
            return try {
                responseFor(future.get(WAIT_SECONDS, TimeUnit.SECONDS), url)
            } catch (e: Exception) {
                android.util.Log.w("ImgCache", "wait fail url=$url err=${e.message}")
                null // 下载失败 → 让 WebView 走默认，至少不崩
            }
        }

        val myFuture = pending[url]!!
        return try {
            val downloaded = download(request)
            cache.put(url, downloaded)
            myFuture.complete(downloaded)
            notifyCached(url)
            responseFor(downloaded, url)
        } catch (e: Exception) {
            myFuture.completeExceptionally(e)
            android.util.Log.w("ImgCache", "download fail url=$url err=${e.message}")
            null // 下载失败 → 让 WebView 走默认
        } finally {
            pending.remove(url)
        }
    }

    /**
     * 阻塞等待 URL 图片可用（对齐扩展 await deferred）：缓存命中立即返回；下载中则等待其完成；
     * 尚未开始下载返回 null。只在后台线程调用。
     */
    fun await(url: String, timeoutMs: Long): ByteArray? {
        cache.get(url)?.let { return it.bytes }
        val future = pending[url] ?: return null
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS).bytes
        } catch (e: Exception) {
            android.util.Log.w("ImgCache", "await fail url=$url err=${e.message}")
            null
        }
    }

    /** 通知图片已可用；回调异常不影响拦截响应（否则会把成功下载当失败返回 null）。 */
    private fun notifyCached(url: String) {
        runCatching { onImageCached?.invoke(url) }
            .onFailure { android.util.Log.w("ImgCache", "onImageCached fail url=$url err=${it.message}") }
    }

    private fun responseFor(d: Downloaded, url: String): WebResourceResponse {
        // 完整返回原始响应头（WebView 不缓存拦截响应，带缓存头无副作用，见实验）；
        // mimeType 参数取响应头 Content-Type（无则按 URL 扩展名推断）。
        // headers 是从 OkHttp 复制出的普通 Map，查找会区分大小写；HTTP/2 的响应头通常为小写
        // （content-type），因此这里显式忽略大小写，避免取不到真实 MIME。
        val contentType = d.headers.entries
            .firstOrNull { it.key.equals("Content-Type", true) }
            ?.value
        val mime = contentType?.substringBefore(";") ?: mimeFor(url)
        return WebResourceResponse(
            mime, null, 200, "OK", HashMap(d.headers), ByteArrayInputStream(d.bytes)
        )
    }

    /**
     * 拦截后重新发起下载：复制 WebView 原请求头（Referer/UA/Accept 等），保证服务器看到的请求一致。
     * 实测证实 requestHeaders 里不含 Cookie（Chromium 由网络栈发送时注入），所以 Cookie 必须靠
     * WebCookieJar 从 CookieManager 读——这也是"拿 URL 时能带登录态"的关键。
     * Host/Content-Length 由 OkHttp 管理。
     */
    private fun download(request: WebResourceRequest): Downloaded {
        val b = Request.Builder().url(request.url.toString())
        request.requestHeaders.forEach { (k, v) ->
            // 不复制 Accept-Encoding：WebView 常带 gzip, deflate, br，OkHttp 仅在请求头无
            // Accept-Encoding 时才做透明 gzip 解压；带了头服务器若返回压缩（尤其 br，
            // OkHttp 默认不含 Brotli），execute() 拿到的是压缩字节，而响应头已被 execute()
            // 剥掉 Content-Encoding，喂回 WebView 的就是压缩数据 → 图片解码失败。
            if (k.equals("Cookie", true) || k.equals("Host", true) ||
                k.equals("Content-Length", true) || k.equals("Accept-Encoding", true)
            ) {
                return@forEach
            }
            b.header(k, v)
        }
        return execute(b.build())
    }

    private fun execute(req: Request): Downloaded {
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
            val bytes = resp.body?.bytes() ?: throw RuntimeException("empty body")
            // 复制原始响应头，但剔除 body 已解压/完整后不再适用的头：
            // - Content-Encoding/Transfer-Encoding：body.bytes() 已解压成完整 body，原样返回会让 WebView 二次解压出错
            // - Set-Cookie：已被 WebCookieJar.saveFromResponse 存过，且 Map 无法表示多条
            // - Content-Length：重设为解压后的实际字节数
            val headers = mutableMapOf<String, String>()
            for (name in resp.headers.names()) {
                if (name.equals("Content-Encoding", true) ||
                    name.equals("Transfer-Encoding", true) ||
                    name.equals("Set-Cookie", true)
                ) {
                    continue
                }
                resp.headers[name]?.let { headers[name] = it }
            }
            headers["Content-Length"] = bytes.size.toString()
            return Downloaded(bytes, headers)
        }
    }

    private fun isImageRequest(request: WebResourceRequest, url: String): Boolean {
        // 主文档（HTML）永不拦截——它的 Accept 也含 image/*，会被误判成图片导致页面黑屏
        if (request.isForMainFrame) return false
        val lower = url.lowercase()
        if (IMAGE_EXT.any { lower.contains(it) }) return true
        val accept = request.requestHeaders["Accept"]?.lowercase() ?: return false
        // 图片子资源的 Accept 是 image/*（不含 text/html）；HTML 请求含 text/html，排除
        return accept.contains("image/") && !accept.contains("text/html")
    }

    private fun mimeFor(url: String): String = when {
        url.contains(".png", ignoreCase = true) -> "image/png"
        url.contains(".webp", ignoreCase = true) -> "image/webp"
        url.contains(".gif", ignoreCase = true) -> "image/gif"
        url.contains(".bmp", ignoreCase = true) -> "image/bmp"
        else -> "image/jpeg"
    }

    private companion object {
        // LruCache 上限：按字节计（sizeOf 返回 bytes.size），32MB 可存几十张答题卡图
        const val MAX_CACHE_BYTES = 32 * 1024 * 1024
        // 等待进行中下载的最长秒数（页面刚 load 完立即评分时，图片可能还在下载）
        const val WAIT_SECONDS = 30L
        val IMAGE_EXT = listOf(".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp")
    }

    /** 下载结果：图片字节 + 清洗后的响应头。 */
    private class Downloaded(val bytes: ByteArray, val headers: Map<String, String>)
}
