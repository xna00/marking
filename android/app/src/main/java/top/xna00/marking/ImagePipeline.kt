package top.xna00.marking

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import android.util.Base64
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 取图/合并/缩放工具（对齐扩展 logRequest/merge/image）：
 * evaluateJavascript 拿当前题所有切片 src → 从拦截缓存 await 字节 → 解码 → 按扩展规则分组/排序
 * → 垂直拼接 → 限像素缩放。
 */
object ImagePipeline {

    /** 缩放上限（对齐扩展 scaleImage 的 2,257,920 px / 1280 token）。 */
    const val MAX_PIXELS = 2257920

    /** 取图结果：合并缩放后的整题图 + 参与拼接的切片原始 URL（按发送顺序，供服务端诊断日志）。 */
    data class FetchResult(val bitmap: Bitmap, val urls: List<String>)

    /** 查询当前页面 DOM 本题图片 src（页面加载完成主动触发预评分；WebView 内存缓存命中时不经拦截回调）。 */
    fun queryImageUrls(webView: WebView, onUrls: (List<String>) -> Unit) {
        webView.evaluateJavascript(GET_IMAGE_SRCS_JS) { value -> onUrls(parseJsonArray(value)) }
    }

    /**
     * 取当前题所有图片切片 src（对齐插件 getImageSrc/getImageCount）：
     * wylkyj/测试页用 .outBox:not(.hideBox) .imgSection>img（一题可能被 OSS 切成多块，
     * DOM 顺序即视觉上下顺序，便于垂直拼接），bsedu 用 .divimage img（整卷单图）。
     * evaluateJavascript 对数组返回 JSON 数组字符串。
     */
    private const val GET_IMAGE_SRCS_JS =
        "(function(){var imgs=document.querySelectorAll('.outBox:not(.hideBox) .imgSection>img');" +
            "if(!imgs.length)imgs=document.querySelectorAll('.divimage img');" +
            "var out=[];for(var i=0;i<imgs.length;i++){var s=imgs[i].currentSrc||imgs[i].src;" +
            "if(s)out.push(s)}return out})()"

    private val CROP_X = Regex("x_(\\d+)")
    private val CROP_Y = Regex("y_(\\d+)")

    /**
     * 拿当前题所有切片并垂直拼接成整题图（缩放后）。onResult 在后台线程回调：
     * (FetchResult, null) 成功；null, error 失败。必须在主线程调用（evaluateJavascript 要求）。
     */
    fun fetchMergedBitmap(
        webView: WebView,
        imageCache: NetworkImageCache,
        onResult: (FetchResult?, String?) -> Unit,
    ) {
        webView.evaluateJavascript(GET_IMAGE_SRCS_JS) { value ->
            val rawUrls = parseJsonArray(value)
            android.util.Log.d("ImgSync", "urls=$rawUrls")
            if (rawUrls.isEmpty()) {
                onResult(null, "未找到答题卡图片")
                return@evaluateJavascript
            }
            val urls = sortSliceUrls(rawUrls)
            android.util.Log.d("ImgSync", "sortedUrls=$urls")
            // 解码/合并/缩放在后台线程。await 阻塞等待下载中/未开始的图片（对齐扩展 await deferred），
            // 未开始下载（页面没请求该图）才返回 null 提示。
            Thread {
                try {
                    val bitmaps = urls.map { url ->
                        val bytes = imageCache.await(url, 15_000)
                            ?: throw RuntimeException("图片未就绪（未缓存且未在下载）: $url")
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            ?: throw RuntimeException("图片解码失败: $url")
                    }
                    val merged = if (bitmaps.size == 1) bitmaps[0] else mergeVertically(bitmaps)
                    val scaled = scaleBitmap(merged)
                    android.util.Log.d("ImgSync", "ok urls=${urls.size} merged=${merged.width}x${merged.height} scaled=${scaled.width}x${scaled.height}")
                    onResult(FetchResult(scaled, urls), null)
                } catch (e: Exception) {
                    android.util.Log.w("ImgSync", "fail err=${e.message}")
                    onResult(null, e.message)
                }
            }.start()
        }
    }

    /**
     * 切片排序（对齐扩展 logRequest matched 排序）：当前题切片已由 DOM 选择器限定（.outBox:not(.hideBox)），
     * 有 OSS 裁剪参数 x-oss-process=...,x_...,y_... 时按「先栏 x、后行 y」还原阅读顺序；
     * 无裁剪坐标时回退 pathname 字典序（如测试页 image1A / image1B）。
     * 注意：不按扩展 getGroupKey 的 base path 过滤——测试页 image1A--imm--BvV01WTX.png
     * 末尾 X.png 会被误判成字母切片，过滤会丢掉 image1B。
     */
    fun sortSliceUrls(urls: List<String>): List<String> {
        return urls.sortedWith { a, b ->
            val ca = cropPos(a)
            val cb = cropPos(b)
            if (ca != null && cb != null) {
                val dx = ca.first.compareTo(cb.first)
                if (dx != 0) dx else ca.second.compareTo(cb.second)
            } else {
                getPathname(a).compareTo(getPathname(b))
            }
        }
    }

    /** 解析阿里云 OSS 裁剪参数里的原图坐标（对齐扩展 cropPos）。 */
    private fun cropPos(url: String): Pair<Long, Long>? {
        val p = Uri.parse(url).getQueryParameter("x-oss-process") ?: return null
        val x = CROP_X.find(p)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: return null
        val y = CROP_Y.find(p)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: return null
        return x to y
    }

    fun getPathname(url: String): String = Uri.parse(url).path ?: url

    /** Bitmap → webp base64 dataUrl（对齐扩展 scaleImage 转 webp 减体积）。 */
    fun bitmapToDataUrl(bmp: Bitmap): String {
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.WEBP, 80, baos)
        return "data:image/webp;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    /** 外部图片（剪贴板/默认图）缩放：对齐扩展 scaleImage 只缩不放。 */
    fun prepareBitmap(src: Bitmap): Bitmap = scaleBitmap(src)

    /** 对齐扩展 getBasePath：pathname 去掉末尾单字母 .png（多页切片 A.png/B.png 归一为公共前缀）。 */
    fun getBasePath(url: String): String = getPathname(url).replace(Regex("[A-Z]\\.png$"), "")

    /**
     * 对齐扩展 getGroupKey：count>1 且 pathname 以单字母 .png 结尾时归一为 base+A.png，
     * 否则返回原 url。预评分结果与 onImageChange 用同一 groupKey 索引，保证命中。
     */
    fun getGroupKey(url: String, count: Int): String {
        val u = Uri.parse(url)
        val path = u.path ?: url
        if (count > 1 && Regex("[A-Z]\\.png$").containsMatchIn(path)) {
            val origin = buildString {
                append(u.scheme).append("://").append(u.host)
                if (u.port != -1) append(":").append(u.port)
            }
            return "$origin${path.replace(Regex("[A-Z]\\.png$"), "")}A.png"
        }
        return url
    }

    /**
     * 用显式切片 URL 从缓存解码→合并→缩放（预评分用；与 fetchMergedBitmap 的取图语义一致，
     * 但切片来源是「base path 分组后的已缓存 URL」而非当前题 DOM，可评到预加载的题）。
     * 必须在后台线程同步调用（内部 await 会阻塞）。返回 null 表示某切片未就绪/解码失败。
     */
    fun mergeFromCacheSync(imageCache: NetworkImageCache, urls: List<String>): FetchResult? {
        return try {
            val bitmaps = urls.map { url ->
                val bytes = imageCache.await(url, 15_000)
                    ?: throw RuntimeException("图片未就绪（未缓存且未在下载）: $url")
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?: throw RuntimeException("图片解码失败: $url")
            }
            val merged = if (bitmaps.size == 1) bitmaps[0] else mergeVertically(bitmaps)
            val scaled = scaleBitmap(merged)
            android.util.Log.d("ImgSync", "preScore ok urls=${urls.size} scaled=${scaled.width}x${scaled.height}")
            FetchResult(scaled, urls)
        } catch (e: Exception) {
            android.util.Log.w("ImgSync", "preScore merge fail err=${e.message}")
            null
        }
    }

    /** evaluateJavascript 返回数组（JSON 数组字符串，或外层字符串包裹的 JSON 数组），解析成 URL 列表。 */
    private fun parseJsonArray(value: String): List<String> = try {
        when (val o = JSONTokener(value).nextValue()) {
            is JSONArray -> (0 until o.length()).mapNotNull { i -> o.optString(i, null) }
            is String -> parseJsonArray(o) // evaluateJavascript 有时外层再包一层字符串
            else -> emptyList()
        }
    } catch (e: Exception) {
        emptyList()
    }

    /** 垂直拼接切片（对齐插件 mergeImagesVertically）：宽取最宽，高累加。 */
    private fun mergeVertically(bitmaps: List<Bitmap>): Bitmap {
        val w = bitmaps.maxOf { it.width }
        val h = bitmaps.sumOf { it.height }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        var y = 0
        for (b in bitmaps) {
            canvas.drawBitmap(b, 0f, y.toFloat(), null)
            y += b.height
        }
        return out
    }

    /** 等比缩放到 MAX_PIXELS 内（对齐扩展 scaleImage：超上限才缩，不放大；尺寸四舍五入）。 */
    private fun scaleBitmap(src: Bitmap): Bitmap {
        val srcPixels = src.width.toLong() * src.height
        if (srcPixels <= MAX_PIXELS) return src
        val scale = sqrt(MAX_PIXELS.toDouble() / srcPixels)
        return Bitmap.createScaledBitmap(
            src,
            (src.width * scale).roundToInt().coerceAtLeast(1),
            (src.height * scale).roundToInt().coerceAtLeast(1),
            true
        )
    }
}
