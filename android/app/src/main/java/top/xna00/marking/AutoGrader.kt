package top.xna00.marking

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 自动评分链路（对齐扩展 content.ts + aiHook.ts + ai.ts recognizeImage）：
 * 页面图片 src 变化 → 桥接回调 → 取合并图 → 真实 markImage（带 confirmMark 后缀）→
 * 随机延迟 → 页面内注入结果卡片/打分框；切题时把上一条 markRecordId 记入待确认，
 * 随下一次 markImage 请求后缀提交服务端确认（与扩展完全一致，不单独调 confirmMark API）。
 *
 * 并发执行：预评分/按需评分各自在独立线程进行，避免慢请求阻塞其他题目的预评分与
 * 已就绪结果的展示；页面展示顺序仍由 content.js 的 markHandled 控制（对齐 content.ts poll await）。
 */
class AutoGrader(
    context: Context,
    private val webView: WebView,
    private val imageCache: NetworkImageCache,
    private val login: LoginManager,
    private val configProvider: () -> Config,
    /** 页面 JS 展示前读取当前展示配置（fontSize/delay/points 的 JSON 快照，对齐扩展展示时读 storage）。 */
    private val displayConfigProvider: () -> String,
    private val fontSizeCallback: (Int) -> Unit,
    private val usageCallback: (consumedCredits: Int, remainingCredits: Int) -> Unit,
    /** 鉴权失效（token 被服务器轮转/401）回调：DrawerPanel 借此按未登录处理（默认空实现）。 */
    private val onAuthInvalid: (GradeError) -> Unit = {},
) {
    /** 一次评分请求所用配置快照（主线程读取，避免后台线程并发读可变状态；展示参数由 JS 展示前现读）。 */
    data class Config(
        val model: String,
        val config: List<ConfigItem>,
        val questionType: String,
    )

    private data class ConfirmRecord(val markRecordId: Long, val time: String)

    private val main = Handler(Looper.getMainLooper())
    // 不限制并发的线程池：页面预加载图片一般不超过 5 张，各题评分请求可并行等待网络，
    // 避免单个慢请求占住单线程 executor，阻塞后续预评分和已就绪结果的展示。
    private val executor = Executors.newCachedThreadPool()
    private val stateLock = Any()
    private val pendingRecordIds = mutableListOf<ConfirmRecord>()
    private var lastMarkRecordId: Long? = null
    /** kotlinx 序列化：showResultJs 把结果 DTO 注入页面（对齐扩展 popup 直接 JSON.parse）。 */
    private val json = Json { ignoreUnknownKeys = true }
    private val script: String =
        context.assets.open("content.js").bufferedReader().use { it.readText() }

    /**
     * 预评分结果（对齐扩展 aiHook 的 urlResultMap 条目）：markImage 完成后填好，
     * latch 供 onImageChange 命中时挂起等待（结果可能还在评分中，不等则不阻塞 UI）。
     */
    private class PreScore(val groupKey: String) {
        val latch = CountDownLatch(1)
        var result: List<AIResultItem>? = null
        var markRecordId: Long = 0
        var error: String? = null
        /** 是否遇到 401（对齐扩展 urlResultMap.clear()）。 */
        var unauthorized: Boolean = false
    }

    /** 评分结果缓存锁 + LRU 顺序（groupKey -> 评分中/已评的 PreScore，对齐扩展 urlResultMap）。 */
    private val scoresLock = Any()
    private val scores = LinkedHashMap<String, PreScore>(16, 0.75f, true)

    /** 待消费的已缓存图片 URL（对齐扩展 logRequest 的 urlResponseMap：预评分合并后移除，页面重载清空）。 */
    private val pendingPreScoreUrls: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** 本页经网络缓存回调通知过的 URL（onPageFinished 主动查 DOM 时跳过，避免同一 URL 重复排队评分）。 */
    private val networkCachedUrls: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** 页面代号：重载/退出登录时递增，丢弃旧页面排队/进行中的预评分与图片数量查询结果。 */
    @Volatile
    private var pageEpoch: Int = 0

    /** 当前页图片数量（对齐扩展 getImageCount 的 per-tab 缓存；导航开始/退出登录时重置）。 */
    @Volatile
    private var cachedImageCount: Int? = null

    /** 页面侧当前题图片数量查询脚本（对齐扩展 logRequest getImageCount：bsedu 用 .divimage，其余用 .outBox）。 */
    private val countJs =
        "(function(){var isBsedu=location.hostname.indexOf('bsedu.com')>=0;" +
            "var forced=document.documentElement&&document.documentElement.getAttribute('data-marking-handler');" +
            "if(forced==='bsedu')isBsedu=true;if(forced==='wy')isBsedu=false;" +
            "if(isBsedu)return Math.max(1,document.querySelectorAll('.divimage img').length);" +
            "return document.querySelectorAll('.outBox:not(.hideBox) .imgSection>img').length})()"

    /** 题目图片 URL 前缀（对齐扩展 logRequest logUrls：只对这些 URL 预评分，排除页面 logo/图标等非题目图）。 */
    private val questionUrlPrefixes = listOf(
        "http://127.0.0.1:8080/dist/doc/",
        "https://marking.112287.xyz/image",
        "https://marking.xna00.top/image",
        "https://data.wylkyj.com/PaperScan/",
        "https://data.wylkyj.com/AnswerSheet/",
        "https://bs-exam-bucket.oss-cn-beijing.aliyuncs.com/",
    )

    init {
        // 图片下载缓存成功 → 预评分（网络驱动，不等显示/轮询；在 WebView 请求线程回调，需切 executor）。
        imageCache.onImageCached = { url ->
            if (questionUrlPrefixes.any { url.contains(it) }) {
                networkCachedUrls.add(url)
                onSliceCached(url)
            }
        }
    }

    /** 注册 JS 桥（页面脚本通过 window.markingAndroid 回调 native）。 */
    fun attach() {
        webView.addJavascriptInterface(Bridge(), "markingAndroid")
    }

    /**
     * 导航/重载开始：清图片数量缓存、待消费 URL 与预评分结果（新页面的图片/配置可能变化，旧预评分作废；
     * 对齐扩展 tabUpdated status!=complete 时清 urlResponseMap/imageMap/tabImageCount）。
     * 必须在开始而非 onPageFinished 清：新页面图片在加载期间就会触发预评分，结束后清会误删本次结果。
     */
    fun onPageStarted() {
        pageEpoch++
        cachedImageCount = null
        pendingPreScoreUrls.clear()
        networkCachedUrls.clear()
        clearScores()
    }

    /**
     * 页面加载完成：注入内容脚本（对齐扩展 content script 注入）。
     * 不在此清 pendingRecordIds——扩展 recordIds 存活于 background 跨导航，整页刷新/切题
     * 导航时上一题已入待确认的记录要保留，随下一次 markImage 后缀提交服务端确认；
     * 只把本页刚评完还未转入待确认的 lastMarkRecordId 迁移进 pending，避免刷新丢确认。
     */
    fun onPageFinished() {
        moveLastToPending()
        webView.evaluateJavascript(script, null)
        // 页面重载时图片可能命中 WebView 内存缓存、不经 shouldInterceptRequest 回调：
        // 主动用 DOM src 触发一次预评分（已缓存则 onSliceCached 从图片缓存合并；网络回调已通知过的跳过避免重复）
        ImagePipeline.queryImageUrls(webView) { urls ->
            urls.filter { it !in networkCachedUrls }.forEach { onSliceCached(it) }
        }
    }

    /** 上一题已评完的 markRecordId 迁入待确认列表（对齐 content.ts 切题时 confirm 待提交）。 */
    private fun moveLastToPending() {
        synchronized(stateLock) {
            lastMarkRecordId?.let {
                pendingRecordIds.add(ConfirmRecord(it, nowIso()))
                lastMarkRecordId = null
            }
        }
    }

    /**
     * 退出登录时调用：清空本账号的待确认记录（markRecordId 是账号维度的凭证），
     * 避免换账号登录后，下一次 markImage 的 confirmMark 后缀把旧账号的记录提交给新账号。
     */
    fun reset() {
        synchronized(stateLock) {
            lastMarkRecordId = null
            pendingRecordIds.clear()
        }
        // 退出登录：清本账号预评分缓存与图片数量缓存（预评分结果含账号维度 markRecordId/配置）。
        pageEpoch++
        clearScores()
        pendingPreScoreUrls.clear()
        networkCachedUrls.clear()
        cachedImageCount = null
    }

    private inner class Bridge {
        @JavascriptInterface
        fun onImageChange(src: String, count: Int) {
            // 对齐 content.ts：图片切题时把上一题 markRecordId 加入待确认列表
            moveLastToPending()
            android.util.Log.d("AutoGrade", "imageChange src=${src.take(120)} count=$count")
            main.post {
                // 主线程快照配置（criteria 列表编辑在主线程，避免后台遍历并发修改）
                val cfg = configProvider()
                val groupKey = ImagePipeline.getGroupKey(src, count)
                val pre = getScore(groupKey)
                if (pre != null) {
                    // 预评分已存在（评分中或已评完）→ 挂起等结果直接显示（对齐扩展 urlResultMap 命中，不等 3s）
                    android.util.Log.d("AutoGrade", "preScored hit groupKey=$groupKey")
                    executor.execute {
                        try {
                            awaitAndDisplay(pre)
                        } catch (e: Exception) {
                            android.util.Log.w("AutoGrade", "display fail", e)
                            showErrorJs("评分失败: 未知错误")
                        }
                    }
                } else {
                    // 未预评分 → 走现有按需评分兜底（对齐扩展 getAIResult 未命中时的 aiHook fallback）
                    fetchWithRetry(0, cfg, groupKey)
                }
            }
        }

        @JavascriptInterface
        fun onFontSizeChange(size: Int) {
            android.util.Log.d("AutoGrade", "fontSizeChange size=$size")
            main.post { fontSizeCallback(size.coerceIn(10, 30)) }
        }

        /** 页面展示结果/错误前读取当前展示配置（fontSize/delay/points），对齐扩展 content.ts 展示前读 storage。 */
        @JavascriptInterface
        fun getDisplayConfig(): String = displayConfigProvider()
    }

    /**
     * 取图带重试（等价扩展 urlResponseUpdated 重试）：图片 src 已变但 WebView 请求可能还没进拦截缓存，
     * 若返回「图片未就绪」隔 1s 再试，最多 4 次，仍失败才显示错误。
     */
    private fun fetchWithRetry(attempt: Int, cfg: Config, groupKey: String) {
        ImagePipeline.fetchMergedBitmap(webView, imageCache) { fetched, err ->
            if (fetched == null && err != null && err.contains("图片未就绪") && attempt < 4) {
                android.util.Log.d("AutoGrade", "image not ready, retry ${attempt + 1}: $err")
                main.postDelayed({ fetchWithRetry(attempt + 1, cfg, groupKey) }, 1000)
                return@fetchMergedBitmap
            }
            executor.execute {
                try {
                    handleImageChange(fetched, err, cfg, groupKey)
                } catch (e: Exception) {
                    android.util.Log.w("AutoGrade", "handle fail", e)
                    showErrorJs("评分失败: 未知错误")
                }
            }
        }
    }

    /**
     * 按需评分兜底（后台线程）：取图完成后 ensureScore（去重）→ 等结果 → 展示。
     * 与预评分共用 ensureScore/runScore，避免同一题并发评分；未预评分时行为与旧版一致。
     */
    private fun handleImageChange(fetched: ImagePipeline.FetchResult?, err: String?, cfg: Config, groupKey: String) {
        if (fetched == null) {
            showErrorJs(err ?: "评分失败: 未知错误")
            return
        }
        val pre = ensureScore(groupKey, fetched, cfg)
        awaitAndDisplay(pre)
    }

    /**
     * 预评分入口：图片下载缓存完成（网络驱动，不等页面显示/轮询；对齐扩展 logRequest 的
     * responseReceived→aiHook）。按 base path 分组统计已缓存切片，组内切片数 ≥ 图片数量才
     * 合并评分（镜像扩展 matched.length >= count）。在 WebView 请求线程回调，切到 executor 执行。
     */
    private fun onSliceCached(url: String) {
        // 只对题目图片 URL 预评分（对齐扩展 logUrls：排除页面 logo/图标等非题目图，避免误评分扣费）
        if (questionUrlPrefixes.none { url.contains(it) }) return
        // 登记待消费 URL 并排一次检查（不做「已登记即跳过」：首次检查可能在 DOM 就绪/切片未缓存前
        // 失败或等待，后续下载完成/缓存命中/页面加载完成必须能重试；重复检查由 scores 去重）
        pendingPreScoreUrls.add(url)
        val epoch = pageEpoch
        executor.execute {
            try {
                if (epoch != pageEpoch) return@execute
                val count = queryImageCount() ?: return@execute
                if (epoch != pageEpoch) return@execute
                val groupKey = ImagePipeline.getGroupKey(url, count)
                if (hasScore(groupKey)) {
                    // 已有评分（预评分/按需评分）：消费掉匹配 URL，避免重复触发
                    val base = ImagePipeline.getBasePath(url)
                    pendingPreScoreUrls
                        .filter { ImagePipeline.getPathname(it).startsWith(base) }
                        .forEach { pendingPreScoreUrls.remove(it) }
                    return@execute
                }
                val base = ImagePipeline.getBasePath(url)
                // 对齐扩展 logRequest matched：只取待消费（未评）URL，按 base path 分组
                val matched = pendingPreScoreUrls.filter { ImagePipeline.getPathname(it).startsWith(base) }
                if (matched.size < count) {
                    android.util.Log.d("AutoGrade", "preScore wait base=$base got=${matched.size} need=$count")
                    return@execute
                }
                // 对齐扩展 matched 排序（OSS 裁剪按 x/y，其余 pathname 字典序），避免拼图顺序错乱
                val sliceUrls = ImagePipeline.sortSliceUrls(matched)
                // 主线程快照失败（如等待被中断）则放弃本次预评分，等 onImageChange 按需评分兜底
                val cfg = snapshotConfig() ?: return@execute
                if (epoch != pageEpoch) return@execute
                val fetched = ImagePipeline.mergeFromCacheSync(imageCache, sliceUrls) ?: return@execute
                if (epoch != pageEpoch) return@execute
                // 合并成功即消费 matched（对齐扩展 logRequest matched.forEach(delete urlResponseMap)）
                matched.forEach { pendingPreScoreUrls.remove(it) }
                android.util.Log.d("AutoGrade", "preScore start groupKey=$groupKey urls=${sliceUrls.size}")
                // 只评分不展示：结果存 scores，等页面轮询 onImageChange 命中后展示（对齐扩展 urlResultMap）
                ensureScore(groupKey, fetched, cfg)
            } catch (e: Exception) {
                android.util.Log.w("AutoGrade", "preScore fail url=${url.take(80)}", e)
            }
        }
    }

    /**
     * 去重评分：groupKey 已在评分/已评/已失败待展示 → 返回现有；否则新建 PreScore 并跑 markImage
     * （阻塞当前工作线程，对齐扩展 aiHook 的 urlResultMap 去重）。失败结果也先保留到首次展示，
     * 避免用户翻到该题时立刻重复请求（对齐扩展 awaitResult 捕获后删除）。
     */
    private fun ensureScore(groupKey: String, fetched: ImagePipeline.FetchResult, cfg: Config): PreScore {
        getScore(groupKey)?.let { return it }
        val pre = PreScore(groupKey)
        val existing = putScoreIfAbsent(groupKey, pre)
        if (existing !== pre) return existing
        runScore(pre, fetched, cfg)
        return pre
    }

    /**
     * 真实 markImage（对齐 extension ai.ts recognizeImage）：消费待确认列表 → 带 confirm 后缀请求
     * → 结果/错误写入 pre（onImageChange 命中时 awaitAndDisplay 展示；预评分不立即注入页面）。
     */
    private fun runScore(pre: PreScore, fetched: ImagePipeline.FetchResult, cfg: Config) {
        try {
            val bmp = fetched.bitmap
            // 对齐 extension recognizeImage：请求发出前消费待确认列表（不管接口成功与否）
            val records = synchronized(stateLock) {
                val copy = pendingRecordIds.toList()
                pendingRecordIds.clear()
                copy
            }
            val token = login.token() ?: ""
            if (token.isBlank()) {
                pre.error = "请先登录"
                return
            }
            val imageUrl = withConfirmMarker(ImagePipeline.bitmapToDataUrl(bmp), records)
            android.util.Log.d(
                "AutoGrade",
                "markImage model=${cfg.model} qt=${cfg.questionType} confirm=${records.size} imageUrl.len=${imageUrl.length}"
            )
            var resp: MarkImageResponse? = null
            var error: GradeError? = null
            val latch = CountDownLatch(1)
            MarkingApi().markImage(
                token,
                MarkImageRequest(
                    model = cfg.model,
                    config = cfg.config,
                    imageUrl = imageUrl,
                    questionType = cfg.questionType,
                    diag = fetched.urls.takeIf { it.isNotEmpty() }?.let { MarkImageRequest.Diag(it) },
                ),
                onResult = { resp = it; latch.countDown() },
                onError = { error = it; latch.countDown() },
            )
            val done = try {
                latch.await(210, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                false
            }
            val r = resp
            val e = error
            if (r == null) {
                if (e != null && (e.status == 401 || e.errorCode == "API_UNAUTHORIZED")) {
                    // token 失效：通知 DrawerPanel 清会话/登录卡，页面仍提示请先登录；清空评分缓存对齐扩展
                    pre.unauthorized = true
                    onAuthInvalid(e)
                }
                pre.error = when {
                    !done -> "评分超时"
                    e == null -> "评分失败: 未知错误"
                    e.errorCode == "API_UNAUTHORIZED" -> "请先登录"
                    e.errorCode == "API_AI_FAILED" -> e.rawContent ?: e.message
                    else -> e.message
                }
                return
            }
            r.markRecordId.takeIf { it > 0 }?.let { id -> pre.markRecordId = id }
            val usage = r.usage
            val consumed = usage.consumedCredits
            val remaining = usage.remainingCredits
            android.util.Log.d("AutoGrade", "usage consumed=$consumed remaining=$remaining")
            main.post { usageCallback(consumed, remaining) }
            pre.result = r.result
        } catch (t: Throwable) {
            android.util.Log.w("AutoGrade", "runScore fail", t)
            pre.error = t.message ?: "评分失败: 未知错误"
        } finally {
            pre.latch.countDown()
        }
    }

    /**
     * 等待评分结果并展示（后台线程）：预评分命中（可能还在评分中）或按需评分后都走这里；
     * 对齐 content.ts 命中 urlResultMap 后：同步 lastMarkRecordId → 随机延迟 → showAiResult。
     */
    private fun awaitAndDisplay(pre: PreScore) {
        val done = try {
            pre.latch.await(210, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            false
        }
        // 同步 lastMarkRecordId（切题 confirm 链：本页评完未转入待确认的迁入 pending）
        pre.markRecordId.takeIf { it > 0 }?.let { id ->
            synchronized(stateLock) { lastMarkRecordId = id }
        }
        val result = pre.result
        if (result == null) {
            showErrorJs(pre.error ?: if (done) "评分失败: 未知错误" else "评分超时")
            // 失败结果展示后删除（对齐扩展 awaitResult 捕获错误时 urlResultMap.delete）：
            // 停留当前题不重试，切题再回来/重载时才重新评分；服务端调用 AI 本身已重试 3 次，
            // 客户端失败后立即重试收益低。401 仍清空全部（对齐扩展 urlResultMap.clear）。
            removeScore(pre.groupKey, pre)
            if (pre.unauthorized) clearScores()
            return
        }
        android.util.Log.d("AutoGrade", "result=${result.size} record=${pre.markRecordId}")
        // 展示配置（字号/延迟/points）由页面 JS 展示前经桥读取当前值，对齐扩展 content.ts
        showResultJs(result)
    }

    /**
     * 查当前页图片数量（对齐扩展 getImageCount 的 per-tab 缓存）：图片缓存完成时页面的当前题
     * img 元素已就绪（src 在请求前已设置），直接查即可；首查后缓存到页面重载。
     */
    private fun queryImageCount(): Int? {
        cachedImageCount?.let { return it }
        val epoch = pageEpoch
        val latch = CountDownLatch(1)
        var result: Int? = null
        main.post {
            webView.evaluateJavascript(countJs) { value ->
                val parsed = parseCount(value)
                if (parsed != null && parsed > 0 && epoch == pageEpoch) {
                    result = parsed
                    cachedImageCount = parsed
                }
                latch.countDown()
            }
        }
        val done = try {
            latch.await(2, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            false
        }
        return if (done) result else null
    }

    private fun parseCount(value: String): Int? = try {
        val o = JSONTokener(value).nextValue()
        if (o is Number) o.toInt() else null
    } catch (e: Exception) {
        null
    }

    /** 主线程快照配置（configProvider 读 DrawerPanel 可变状态，须在主线程，避免后台遍历并发修改）。
     *  等待主线程失败（中断）返回 null，调用方放弃本次评分，绝不发空配置。 */
    private fun snapshotConfig(): Config? {
        if (Looper.myLooper() == Looper.getMainLooper()) return configProvider()
        val latch = CountDownLatch(1)
        var cfg: Config? = null
        main.post {
            try {
                cfg = configProvider()
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            android.util.Log.w("AutoGrade", "snapshotConfig interrupted", e)
            return null
        }
        return cfg
    }

    /** 评分缓存访问（访问序 LinkedHashMap 实现 LRU；get 会刷新最近使用）。 */
    private fun getScore(groupKey: String): PreScore? = synchronized(scoresLock) { scores[groupKey] }

    private fun hasScore(groupKey: String): Boolean = synchronized(scoresLock) { scores.containsKey(groupKey) }

    /** 插入新 PreScore；已存在返回旧值（去重），超过上限淘汰最久未访问条目（对齐扩展 urlResultMap 20 条）。 */
    private fun putScoreIfAbsent(groupKey: String, pre: PreScore): PreScore = synchronized(scoresLock) {
        val existing = scores[groupKey]
        if (existing != null) return existing
        scores[groupKey] = pre
        while (scores.size > MAX_PRE_SCORED) {
            val it = scores.entries.iterator()
            if (!it.hasNext()) break
            it.next()
            it.remove()
        }
        pre
    }

    private fun removeScore(groupKey: String, pre: PreScore) {
        synchronized(scoresLock) {
            if (scores[groupKey] === pre) scores.remove(groupKey)
        }
    }

    private fun clearScores() {
        synchronized(scoresLock) { scores.clear() }
    }

    /**
     * 拼接 confirmMark 后缀（对齐 extension ai.ts recognizeImage / server api/ai.ts 解析）：
     * imageUrl + btoa($$confirmMark$$) + btoa(JSON.stringify({recordIds})) + btoa($$confirmMark$$)
     */
    private fun withConfirmMarker(dataUrl: String, records: List<ConfirmRecord>): String {
        val marker = Base64.encodeToString(MARKER.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val arr = JSONArray()
        records.forEach { rec ->
            arr.put(JSONObject().put("markRecordId", rec.markRecordId).put("time", rec.time))
        }
        val payloadJson = JSONObject().put("recordIds", arr).toString()
        val payload = Base64.encodeToString(payloadJson.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return dataUrl + marker + payload + marker
    }

    private fun nowIso(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    /**
     * 注入页面脚本：body 是 showResult/showError 调用表达式。
     * markHandled 由 JS 侧负责（结果延迟展示后/错误展示后调用），异常时才由此处兜底恢复轮询。
     */
    private fun injectToPage(body: String) {
        val s = "(function(){try{$body}catch(e){window.__marking&&window.__marking.markHandled&&window.__marking.markHandled()}})()"
        main.post { webView.evaluateJavascript(s, null) }
    }

    private fun showResultJs(result: List<AIResultItem>) {
        injectToPage(
            "window.__marking&&window.__marking.showResult(" +
                "JSON.parse(${JSONObject.quote(json.encodeToString(result))}))"
        )
    }

    private fun showErrorJs(msg: String) {
        injectToPage(
            "window.__marking&&window.__marking.showError(${JSONObject.quote(msg)})"
        )
    }

    private companion object {
        /** 对齐 shared/index.ts CONFIRM_MARK_MARKER（JS btoa 前的原文）。 */
        const val MARKER = "\$\$confirmMark\$\$"
        /** 预评分结果缓存上限（对齐扩展 aiHook urlResultMap 的 20 条 LRU）。 */
        const val MAX_PRE_SCORED = 20
    }
}
