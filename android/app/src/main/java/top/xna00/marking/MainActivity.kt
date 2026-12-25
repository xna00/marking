package top.xna00.marking

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.core.view.doOnLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import okhttp3.OkHttpClient
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private lateinit var imageCache: NetworkImageCache

    // 抽屉开合状态：Compose 覆盖层与 OnBackPressedCallback 共同读写。
    private val drawerOpen = mutableStateOf(false)
    // 左侧导航抽屉（4 个平台入口）开合 + 当前 WebView 页面（高亮当前入口用）
    private val leftDrawerOpen = mutableStateOf(false)
    private val currentUrl = mutableStateOf("")

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 状态栏透明 + 内容延伸到其下，WebView 全屏铺满，状态栏图标悬浮其上。
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // statusBarColor 在 API 35 弃用：35+ 起系统栏强制透明（edge-to-edge），设置无实际效果；
        // 只对 29~34 设，否则透明状态下 WebView 会被主题默认状态栏颜色遮挡。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.TRANSPARENT
        }
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.navigationBars())
        controller.isAppearanceLightStatusBars = true
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        // 统一 HTTP 客户端：取图（拦截图片响应下载）+ 后续评分 API，桥接 WebView 登录态 cookie。
        imageCache = NetworkImageCache(
            OkHttpClient.Builder()
                .cookieJar(WebCookieJar())
                .build()
        )

        webView = WebView(this).apply {
            // Compose AndroidView 里 WebView 默认 layoutParams=WRAP_CONTENT，导致 CSS viewport 单位
            // （vh/dvh/%）恒为 0（"100vh=0" bug，华为/volcengine 多篇踩坑确认），五岳 .pageWrap{height:100vh}
            // 塌陷为 0 + overflow:hidden → 白屏。显式设 MATCH_PARENT 后 viewport 单位恢复真实高度。
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            // 移动站标准视口配置：wide viewport + overview 缩放（layoutParams MATCH_PARENT 修复 vh 后，
            // 此二者让页面按内容宽度布局并 fit-on-screen 缩放，与系统浏览器一致）。
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            // UA 去掉 WebView 默认的 "; wv" 标记，用标准 Chrome 移动 UA（与系统浏览器一致，
            // 部分站点按 UA 分支渲染；五岳/百师已验证移动 UA 走移动适配正常，桌面 UA 反而白屏）。
            settings.userAgentString =
                "Mozilla/5.0 (Linux; Android 13; 21051182C Build/TP1A.220624.014) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            webViewClient = object : WebViewClient() {
                // API 24+ 用 WebResourceRequest 重载；旧的 String 版已弃用。
                // 只放行 http/https；其他 scheme（baiduboxapp://、改卷平台自家唤起协议、javascript: 等）
                // 一律拦截，避免 ERR_UNKNOWN_URL_SCHEME 报错或弹出外部 App。等价于旧 String 版前缀判断。
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean {
                    val scheme: String? = request.url.scheme
                    return !(scheme == "http" || scheme == "https")
                }

                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse? {
                    // 拦截图片请求：带 cookie 下载并缓存，喂回 WebView；非图片返回 null 走默认。
                    return imageCache.intercept(request)
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    // 导航/重载开始：清旧页面预评分结果与图片缓存（对齐扩展 tab 重载清 urlResponseMap）
                    DrawerPanel.onPageStarted()
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    // 记录当前页（左侧导航抽屉高亮当前入口）；页面加载完成注入内容脚本（自动轮询图片变化 → 真实评分 → 浮层/打分框）
                    currentUrl.value = url ?: ""
                    DrawerPanel.onPageFinished(webView)
                }
            }
            webChromeClient = object : WebChromeClient() {
                // 页面 console 打到 logcat：诊断真实平台 JS 报错/视口（白屏、样式错位定位用）。
                override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                    android.util.Log.d("WebConsole", "${message.messageLevel()} ${message.message()}")
                    return true
                }
            }
        }
        // debug JS 注入宿主挂载（DebugJsReceiver 广播注入，调试免 rebuild）
        DebugJsHost.attach(webView)

        // 右侧抽屉面板内容：Compose 面板（阶段 3 已把 DrawerPanel 迁成 composable）。
        // 面板状态在 DrawerPanel object（进程级单例），抽屉开合不重建（对齐原 DrawerLayout 行为）。

        // 返回键：抽屉开 → 关；否则 WebView 后退；再否则走默认（退出）。
        // 用回调禁用自身再触发 dispatcher，把"无抽屉可关且不能后退"交还给默认处理。
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    leftDrawerOpen.value -> leftDrawerOpen.value = false
                    drawerOpen.value -> drawerOpen.value = false
                    webView.canGoBack() -> webView.goBack()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        setContent {
            MainScreen(
                webView = webView,
                imageCache = imageCache,
                drawerOpen = drawerOpen,
                leftDrawerOpen = leftDrawerOpen,
                currentUrl = currentUrl,
            )
        }
        // 应用内更新（仅 release）：启动清旧 APK → 查 update.json → 静默下载 → 弹窗。
        UpdateChecker.onAppStart(this)
        // 等 Compose 布局完成（WebView 有尺寸）再加载初始页：setContent 后立即 loadUrl 时 WebView
        // 高度还是 0，页面首次布局以 vh=0 计算——五岳等用 100vh 的站 pageWrap 高度塌陷为 0 +
        // overflow:hidden → 白屏（Via/Chrome 在布局完成后加载所以正常）。
        // INITIAL_URL：debug 测试页，release 五岳（见 INITIAL_URL 定义）。
        webView.doOnLayout {
            webView.loadUrl(INITIAL_URL)
        }
    }

    override fun onPause() {
        // 退后台立即补推 debounce 中的配置改动（对齐扩展 settingsSync onSuspend）
        DrawerPanel.flushPendingSync()
        // 暂停页面 JS 定时器：content.js 的 500ms 轮询退后台仍会跑，页面图片一变就会
        // 真实 markImage 扣费/注入打分框（用户看不到）。对齐扩展后台标签页的节流行为。
        webView.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onDestroy() {
        DrawerPanel.flushPendingSync()
        DebugJsHost.detach()
        webView.destroy()
        super.onDestroy()
    }
}

/**
 * Compose 主界面：WebView 全屏 + 右上角悬浮按钮 + 右侧覆盖抽屉面板。
 * 抽屉用 Box + offset 动画：面板始终在组合中（AndroidView 不销毁，状态保留），
 * 关闭时整体右移到屏幕外；scrim 淡入淡出，点 scrim 关闭（对齐原 DrawerLayout 点阴影关闭）。
 */
@Composable
private fun MainScreen(
    webView: WebView,
    imageCache: NetworkImageCache,
    drawerOpen: MutableState<Boolean>,
    leftDrawerOpen: MutableState<Boolean>,
    currentUrl: MutableState<String>,
) {
    val panelWidth = DrawerPanel.WIDTH_DP.dp
    // 面板水平偏移：开=0（贴右缘），关=+panelWidth（移出屏幕右侧）。动画滑动。
    val panelOffset by animateDpAsState(
        targetValue = if (drawerOpen.value) 0.dp else panelWidth,
        animationSpec = tween(durationMillis = 250),
        label = "drawerOffset",
    )
    val navWidth = NAV_WIDTH.dp
    // 左侧导航抽屉水平偏移：开=0（贴左缘），关=-navWidth（移出屏幕左侧）。
    val navOffset by animateDpAsState(
        targetValue = if (leftDrawerOpen.value) 0.dp else -navWidth,
        animationSpec = tween(durationMillis = 250),
        label = "navDrawerOffset",
    )
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // 悬浮按钮区域尺寸（px，用于默认定位与拖动钳制）
        val density = LocalDensity.current
        val containerPx = with(density) { IntSize(maxWidth.roundToPx(), maxHeight.roundToPx()) }
        val btnPx = with(density) { 48.dp.roundToPx() }
        val edgePadPx = with(density) { 16.dp.roundToPx() }
        val topPadPx = with(density) { 24.dp.roundToPx() }
        // 默认位置：nav 左上角；settings/refresh 右上角（refresh 在 settings 下方 12dp）
        val navDefault = Offset(edgePadPx.toFloat(), topPadPx.toFloat())
        val rightX = (containerPx.width - btnPx - edgePadPx).toFloat()
        val settingsDefault = Offset(rightX, topPadPx.toFloat())
        val refreshDefault = Offset(rightX, (topPadPx + btnPx + with(density) { 12.dp.roundToPx() }).toFloat())

        // 1. 第三方改卷平台 WebView（全屏底层）
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())

        // 2. 左上角悬浮按钮（绿色圆 + ⧉ 重叠页），打开左侧平台入口导航抽屉。
        DraggableFloatingButton(
            key = "nav",
            icon = "⧉",
            description = "打开平台入口",
            containerSize = containerPx,
            defaultPos = navDefault,
            onClick = {
                // 左右互斥：开左侧导航时关右侧设置面板
                drawerOpen.value = false
                leftDrawerOpen.value = true
            },
        )

        // 3. 右上角悬浮按钮（绿色圆 + ☰），点开设置面板
        DraggableFloatingButton(
            key = "settings",
            icon = "☰",
            description = "打开设置面板",
            containerSize = containerPx,
            defaultPos = settingsDefault,
            onClick = {
                // 左右互斥：开右侧面板时关左侧导航
                leftDrawerOpen.value = false
                drawerOpen.value = true
            },
        )

        // 3b. 右上角下方悬浮刷新按钮（绿色圆 + ⟳），点后重新加载当前页面
        DraggableFloatingButton(
            key = "refresh",
            icon = "⟳",
            description = "刷新页面",
            containerSize = containerPx,
            defaultPos = refreshDefault,
            onClick = { webView.reload() },
        )

        // 4. 左侧导航 scrim + 抽屉（宽 navWidth，滑入滑出）
        DrawerScrim(visible = leftDrawerOpen.value) { leftDrawerOpen.value = false }
        SlideDrawer(
            modifier = Modifier.align(Alignment.CenterStart),
            offset = navOffset, width = navWidth,
        ) {
            NavDrawerContent(
                currentUrl = currentUrl.value,
                onSelect = { url ->
                    webView.loadUrl(url)
                    leftDrawerOpen.value = false
                },
            )
        }

        // 5. 右侧抽屉 scrim + 面板（宽 WIDTH_DP，滑入滑出）；始终组合，抽屉状态保留
        DrawerScrim(visible = drawerOpen.value) { drawerOpen.value = false }
        SlideDrawer(
            modifier = Modifier.align(Alignment.CenterEnd),
            offset = panelOffset, width = panelWidth,
        ) {
            DrawerPanel.DrawerPanelContent(webView = webView, imageCache = imageCache)
        }

        // 6. 更新就绪弹窗（仅 release：UpdateChecker 检查/下载完成后置 Ready）
        when (UpdateChecker.state) {
            is UpdateChecker.State.Ready -> UpdateDialog()
            else -> {}
        }
    }
}

/** 更新就绪弹窗：发现新版本 → 安装 / 关闭（下次启动重新检查）。 */
@Composable
private fun UpdateDialog() {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = { UpdateChecker.dismiss() },
        title = { Text("发现新版本") },
        text = { Text("新版本已下载完成，是否安装？") },
        confirmButton = {
            TextButton(onClick = { UpdateChecker.install(context) }) { Text("安装") }
        },
        dismissButton = {
            TextButton(onClick = { UpdateChecker.dismiss() }) { Text("关闭") }
        },
    )
}

/**
 * 可拖动悬浮圆钮（长按后拖动调整位置，点按保持原点击行为）。
 * 位置持久化到 SharedPreferences（仅本地 UI 偏好，不参与云同步）。
 */
@Composable
private fun DraggableFloatingButton(
    key: String,
    icon: String,
    description: String,
    containerSize: IntSize,
    defaultPos: Offset,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("marking_ui", android.content.Context.MODE_PRIVATE) }
    val density = LocalDensity.current
    val btnSizePx = with(density) { 48.dp.roundToPx() }
    val maxX = (containerSize.width - btnSizePx).coerceAtLeast(0).toFloat()
    val maxY = (containerSize.height - btnSizePx).coerceAtLeast(0).toFloat()

    var pos by remember(key) {
        mutableStateOf(loadButtonPos(prefs, key) ?: defaultPos)
    }
    // 容器尺寸变化（旋转/分屏）时把位置钳回屏幕内
    LaunchedEffect(maxX, maxY) {
        pos = Offset(pos.x.coerceIn(0f, maxX), pos.y.coerceIn(0f, maxY))
    }

    Box(
        modifier = Modifier
            .offset { IntOffset(pos.x.roundToInt(), pos.y.roundToInt()) }
            .size(48.dp)
            .background(ComposeColor(0xCC4CAF50), CircleShape)
            .semantics { contentDescription = description }
            .pointerInput(key, maxX, maxY) {
                // 长按进入拖动：普通点按仍由 clickable 处理，避免和点击/页面手势冲突
                detectDragGesturesAfterLongPress(
                    onDrag = { change, drag ->
                        change.consume()
                        pos = Offset(
                            (pos.x + drag.x).coerceIn(0f, maxX),
                            (pos.y + drag.y).coerceIn(0f, maxY),
                        )
                    },
                    onDragEnd = { saveButtonPos(prefs, key, pos) },
                    onDragCancel = { saveButtonPos(prefs, key, pos) },
                )
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(icon, color = ComposeColor.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

/** 读取按钮位置（px）；无记录或格式非法返回 null（用默认位置）。 */
private fun loadButtonPos(prefs: android.content.SharedPreferences, key: String): Offset? {
    val raw = prefs.getString("btn_pos_$key", null) ?: return null
    val parts = raw.split(",")
    if (parts.size != 2) return null
    val x = parts[0].toFloatOrNull() ?: return null
    val y = parts[1].toFloatOrNull() ?: return null
    return Offset(x, y)
}

/** 持久化按钮位置（px）。 */
private fun saveButtonPos(prefs: android.content.SharedPreferences, key: String, pos: Offset) {
    prefs.edit().putString("btn_pos_$key", "${pos.x},${pos.y}").apply()
}

/** 抽屉半透明黑 scrim：点阴影关闭（仅打开时淡入淡出显示）。 */
@Composable
private fun DrawerScrim(visible: Boolean, onDismiss: () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(250)),
        exit = fadeOut(animationSpec = tween(250)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ComposeColor(0x99000000))
                .clickable(onClick = onDismiss),
        )
    }
}

/** 滑入滑出抽屉容器：白底 + 左右偏移动画，内容由调用方提供（modifier 含 BoxScope.align）。 */
@Composable
private fun SlideDrawer(
    modifier: Modifier,
    offset: androidx.compose.ui.unit.Dp,
    width: androidx.compose.ui.unit.Dp,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(width)
            .offset(x = offset)
            .background(ComposeColor.White),
    ) {
        content()
    }
}

// =====================================================================
//  左侧平台入口导航抽屉（五岳阅卷 / 百师阅卷；debug 另有测试入口/多图测试）
// =====================================================================

/** 左侧导航抽屉宽度（dp）。 */
private const val NAV_WIDTH = 260

/** 单个入口：显示名 + 加载地址 + 高亮匹配规则（host 子串 + 可选 path 包含/排除）。 */
private data class NavEntry(
    val label: String,
    val url: String,
    val hostToken: String,
    val pathToken: String? = null,
    val excludeToken: String? = null,
)

/** 平台/测试入口（与 extension constants.ts MARKING_PAGE_URLS / 测试页对齐）。
 * release 只保留真实平台入口五岳阅卷；百师/测试/多图测试仅 debug（开发调试用）。 */
private val NAV_ENTRIES = buildList {
    add(NavEntry("五岳阅卷", "https://www.wylkyj.com/yuejuan/", hostToken = "wylkyj.com"))
    if (BuildConfig.DEBUG) {
        add(NavEntry("百师阅卷", "https://ebs.bsedu.com/", hostToken = "bsedu.com"))
        add(NavEntry("测试入口", "https://marking.112287.xyz/test/", hostToken = "marking.112287.xyz", pathToken = "/test/", excludeToken = "multi.html"))
        add(NavEntry("多图测试", "https://marking.112287.xyz/test/multi.html", hostToken = "marking.112287.xyz", pathToken = "multi.html"))
    }
}

/** 初始页：debug 从测试页开始（开发调试），release 默认进五岳阅卷（真实平台）。 */
private val INITIAL_URL =
    if (BuildConfig.DEBUG) "https://marking.112287.xyz/test/multi.html"
    else "https://www.wylkyj.com/yuejuan/"

/** 按 host + path 匹配当前页对应入口（真实平台可能重定向到根/登录页，不能用完整前缀）。 */
private fun matchActiveEntry(url: String): NavEntry? {
    if (url.isBlank()) return null
    val host = runCatching { Uri.parse(url).host }.getOrNull() ?: return null
    val path = runCatching { Uri.parse(url).path }.getOrNull() ?: ""
    return NAV_ENTRIES.firstOrNull { e ->
        host.contains(e.hostToken) &&
            (e.pathToken == null || path.contains(e.pathToken)) &&
            (e.excludeToken == null || !path.contains(e.excludeToken))
    }
}

/** 左侧导航抽屉内容：标题 + 4 个入口，当前页高亮，点选回调 onSelect(url)。 */
@Composable
private fun NavDrawerContent(currentUrl: String, onSelect: (String) -> Unit) {
    val activeUrl = matchActiveEntry(currentUrl)?.url
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 28.dp, start = 8.dp, end = 8.dp),
    ) {
        Text(
            "平台入口",
            color = ComposeColor(0xFF333333),
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 12.dp, bottom = 12.dp),
        )
        NAV_ENTRIES.forEach { entry ->
            NavEntryRow(
                entry = entry,
                active = entry.url == activeUrl,
                onClick = { onSelect(entry.url) },
            )
        }
        // 底部显示 App 版本号，方便反馈问题定位（对齐 DrawerPanel 诊断信息里的 BuildConfig.VERSION_NAME）。
        Box(modifier = Modifier.weight(1f))
        Text(
            "版本号 ${BuildConfig.VERSION_NAME}",
            color = ComposeColor(0xFF999999),
            fontSize = 11.sp,
            modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
        )
    }
}

/** 单个入口行：显示名 + 地址摘要；当前页高亮（浅绿底 + 绿字 + 圆点）。 */
@Composable
private fun NavEntryRow(entry: NavEntry, active: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (active) ComposeColor(0xFFE8F5E9) else ComposeColor.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                entry.label,
                color = if (active) ComposeColor(0xFF2E7D32) else ComposeColor(0xFF333333),
                fontSize = 15.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.weight(1f),
            )
            if (active) {
                Text("•", color = ComposeColor(0xFF2E7D32), fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text(
            entry.url.removePrefix("https://"),
            color = ComposeColor(0xFF999999),
            fontSize = 11.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
