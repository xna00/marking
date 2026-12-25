package top.xna00.marking

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONArray
import org.json.JSONObject

/**
 * 右侧抽屉面板：Compose 版，对齐扩展 Side Panel（popup）的布局与行为。
 * 状态与逻辑（云同步/评分/取图/登录）保留在 object 内（进程级单例），
 * 视图层改为 @Composable；编辑类输入用 fieldStates 保存光标/文本，避免失焦重建。
 *
 * 单例是本 App 有意选择的状态归属：MainActivity 走静态入口（WIDTH_DP / onPageStarted / onPageFinished /
 * flushPendingSync）、AutoGrader 回调（configProvider / fontSizeCallback / usageCallback）
 * 都要跨边界访问面板配置，没有第二处能持有这些状态；项目约定不引 ViewModel/MVI/Koin。
 * 因此约定：**所有会驱动重组合的值都在本 object 上是 Compose State**（criteria 为
 * SnapshotStateList，其余为 mutableStateOf），composable 只读状态 + 经本 object 改状态；
 * 纯 UI 临时态（下拉展开等）留在各自 composable 的 remember 里，不进这里。
 */
object DrawerPanel {

    /** 抽屉面板宽度（dp）。 */
    const val WIDTH_DP = 500

    /** 扩展 HOST（使用说明/额度详情/充值外链）。 */
    private const val HOST = "https://marking.112287.xyz"

    /** 默认示例图（从扩展 popup/imageUrl.tsx 的 defaultImageUrl 解出的 webp）。 */
    private const val DEFAULT_IMAGE_ASSET = "default_image.webp"

    // 主色（对齐扩展 popup：主绿 / 链接蓝 / 浅蓝登录卡）
    private val GREEN = ComposeColor(0xFF4CAF50)
    private val LINK_BLUE = ComposeColor(0xFF3B82F6)
    private val CARD_BLUE = ComposeColor(0xFFEFF6FF)
    private val TEXT_DARK = ComposeColor(0xFF1F2937)
    private val TEXT_GRAY = ComposeColor(0xFF6B7280)
    private val ERROR_RED = ComposeColor(0xFFEF4444)
    private val BORDER_GRAY = ComposeColor(0xFFD1D5DB)
    private val BG_GRAY = ComposeColor(0xFFF3F4F6)
    private val WHITE = ComposeColor.White
    /** 评分标准表网格线色（对齐插件 table,th,td 边框；用浅灰更轻盈，非插件黑框）。 */
    private val GRID = ComposeColor(0xFFE5E7EB)

    /** 评分标准/位置输入框最大高度（对齐插件 popup/index.css #criteriaTable textarea
     *  max-height:120px + overflow-y:auto）：内容少则随内容增高，超出则内部滚动不撑高行。 */
    private val MAX_CRITERIA_FIELD_HEIGHT = 120.dp

    // ---------- 响应式状态（composable 读取驱动重组合） ----------

    /** 面板页：主面板 / 扫码登录页。用枚举而非字符串，避免拼错的 page 值静默落到主面板。 */
    private enum class PanelPage { Main, Login }

    /** 当前面板页。 */
    private val _page = mutableStateOf(PanelPage.Main)
    /** 登录后首次拉云端配置完成前显示 loading（对齐旧实现"先 pull 再显示主面板"）。 */
    private val settingsLoaded = mutableStateOf(false)
    /** 评分标准行（SnapshotStateList：按行被观察，原地增删/改字段即触发重组合，无需版本号）。 */
    private val criteriaState = mutableStateListOf<CriteriaItem>().also { it.addAll(CriteriaStore.default()) }
    private val _questionType = mutableStateOf("default")
    private val _modelValue = mutableStateOf("auto")
    private val _modelOptions = mutableStateOf(listOf(ModelOption("自动选择", "auto")))
    private val _qtOptions = mutableStateOf(listOf<ModelOption>())
    private val _aiDelayMin = mutableStateOf(0)
    private val _aiDelayMax = mutableStateOf(0)
    private val _aiResultFontSize = mutableStateOf(14)
    private val _previewBitmap = mutableStateOf<Bitmap?>(null)
    private val _gradeResult = mutableStateOf(GradeResult("", false))
    private val _grading = mutableStateOf(false)
    private val _credits = mutableStateOf<Pair<Int, Int>?>(null)
    private val _specialKeyOpen = mutableStateOf(false)
    private val _qr = mutableStateOf<Bitmap?>(null)
    private val _qrTip = mutableStateOf("正在获取二维码...")
    /** 登录卡显示态（LoginManager 的 isLoggedIn/username 是普通 getter，非 Compose State；
     *  经 updateLoginUiState() 单写者投影，登录卡据此重组合，不再靠 bumpUi 强制刷新）。 */
    private val _loggedIn = mutableStateOf(false)
    private val _username = mutableStateOf("")
    /** 评分标准可编辑单元格的文本+光标态（特殊键盘插入依赖），结构变化时清空重建。 */
    private val fieldStates = mutableStateMapOf<CriteriaFieldKey, TextFieldValue>()

    /** 最近聚焦的评分标准文本输入框（特殊键盘插入目标，对齐扩展 popup 的 inputRef）。 */
    private var focusedField: CriteriaFieldKey? = null
    private var focusedSelectionStart = 0
    private var focusedSelectionEnd = 0

    /** 单行题型暂存（对齐插件 CRITERIA_SINGLE_ROW_BACKUP，不云同步）。 */
    private var criteriaBackup: MutableList<CriteriaItem>? = null

    // 自动评分链路（对齐扩展 content script + background aiHook）
    private var autoGrader: AutoGrader? = null

    // 面板运行上下文（object 进程级单例，composable 挂载时设置）
    private var panelContext: Context? = null
    private var panelLogin: LoginManager? = null
    private var panelWebView: WebView? = null
    private var panelImageCache: NetworkImageCache? = null

    // 主线程 Handler：配置字段读写、同步状态机统一走主线程（同旧实现，避免并发竞态）
    private val mainHandler = Handler(Looper.getMainLooper())

    // ---------- 配置云同步（对齐插件 settingsSync.ts） ----------
    private var applyingSync = false
    private var pushingSync = false
    private var syncDirty = false
    private var pushRunnable: Runnable? = null

    // ---------- 状态访问器（保持逻辑层读法不变；纯转发用 by 委托，criteria 的 set 有额外逻辑保留手动） ----------
    private var page by _page
    private var criteria: MutableList<CriteriaItem>
        get() = criteriaState
        set(v) {
            // 整体替换：clear+addAll 保持 SnapshotStateList 被观察（in-place 赋值不触发）
            criteriaState.clear()
            criteriaState.addAll(v)
        }
    private var questionType by _questionType
    private var modelValue by _modelValue
    private var aiDelayMin by _aiDelayMin
    private var aiDelayMax by _aiDelayMax
    private var aiResultFontSize by _aiResultFontSize
    private var previewBitmap by _previewBitmap

    /**
     * 展示配置快照 JSON（fontSize/delayMin/delayMax/points）：页面 JS 在展示评分结果前经
     * markingAndroid.getDisplayConfig 读取，对齐扩展 content.ts 展示时读 storage。
     * @Volatile 供 WebView JavaBridge 线程直接读，不阻塞主线程；组合期随配置状态更新。
     */
    @Volatile
    private var displayConfigSnapshot: String = buildDisplayConfigJson()

    private fun buildDisplayConfigJson(): String {
        val points = JSONArray()
        criteriaState.forEach { points.put(it.points) }
        return JSONObject()
            .put("fontSize", _aiResultFontSize.value)
            .put("delayMin", _aiDelayMin.value)
            .put("delayMax", _aiDelayMax.value)
            .put("points", points)
            .toString()
    }

    /** 单行题型（整体给分）：作文/简答；default（其他）是多行（多空/分小问）。 */
    private fun isSingleRow(t: String) = t != "default"

    /** 结构变化（增删行/题型切换/云端 pull/重置）：清编辑态与聚焦引用。
     *  重组合由 Compose 状态本身驱动（criteria 是 SnapshotStateList、其余为 mutableStateOf），
     *  不再需要版本号强制整面板刷新；这里只负责清理按行缓存的输入态。 */
    private fun clearEditState() {
        fieldStates.clear()
        focusedField = null
    }

    /** 登录显示态投影（单写者）：登录成功/退出/后台刷新显示名时调用，登录卡据此重组合。 */
    private fun updateLoginUiState() {
        val login = panelLogin ?: return
        _loggedIn.value = login.isLoggedIn()
        _username.value = login.username().orEmpty()
    }

    /** 行 id → 列表下标（编辑态按稳定 id 跟踪，增删行后仍能定位；-1 表示已不存在）。 */
    private fun rowIndex(rowId: Long): Int = criteria.indexOfFirst { it.id == rowId }

    // =====================================================================
    //  Composable 入口
    // =====================================================================

    /**
     * 抽屉内容（Compose）。MainActivity 在抽屉覆盖层内调用。
     * 创建 LoginManager / AutoGrader 一次；登录态初始化拉云端配置。
     */
    @Composable
    fun DrawerPanelContent(webView: WebView, imageCache: NetworkImageCache) {
        val context = LocalContext.current
        // 组合期读取评分标准/延迟/字号，配置变化触发重组合并刷新展示配置快照
        val displayConfig = buildDisplayConfigJson()
        SideEffect { displayConfigSnapshot = displayConfig }
        val login = remember {
            // 组合期同步设置（保证首帧读到）；onDispose 在 DisposableEffect 里清，防 Activity Context 泄漏
            panelContext = context
            panelWebView = webView
            panelImageCache = imageCache
            val lm = LoginManager(context)
            panelLogin = lm
            // 登录卡显示态（LoginManager 是普通 getter，投影为可观察态）也在组合期同步就绪
            updateLoginUiState()
            lm
        }
        val grader = remember {
            AutoGrader(
                context, webView, imageCache, login,
                configProvider = { autoConfig() },
                displayConfigProvider = { displayConfigSnapshot },
                fontSizeCallback = { size -> aiResultFontSize = size; onSettingsEdited() },
                usageCallback = { consumed, remaining -> _credits.value = consumed to remaining },
                onAuthInvalid = { handleAuthError(it) },
            )
        }
        LaunchedEffect(Unit) {
            if (autoGrader !== grader) {
                autoGrader = grader
                grader.attach()
            }
            if (login.isLoggedIn()) {
                // 已登录先拉云端配置（新用户首同步推本地上云），完成后显示主面板（避免默认闪现）
                pullSettings { settingsLoaded.value = true; clearEditState() }
                // 后台刷新显示名（对齐扩展 mount 时 api.currentUser）
                login.refreshUsername { updateLoginUiState() }
            } else {
                settingsLoaded.value = true
            }
        }

        // 面板离开组合（Activity 销毁/配置变化）时清掉 object 单例持有的 Activity 引用，
        // 避免 Activity Context 泄漏；下次挂载的 remember/挂载逻辑会重新设置。
        DisposableEffect(Unit) {
            onDispose {
                panelContext = null
                panelLogin = null
                panelWebView = null
                panelImageCache = null
                if (autoGrader === grader) autoGrader = null
            }
        }

        Box(modifier = Modifier.fillMaxSize().background(WHITE)) {
            when {
                !settingsLoaded.value -> LoadingBox()
                page == PanelPage.Login -> LoginPage()
                else -> MainPanel(webView, imageCache)
            }
        }
    }

    @Composable
    private fun LoadingBox() {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("正在同步云端配置…", color = TEXT_GRAY, fontSize = 14.sp)
        }
    }

    // =====================================================================
    //  主面板
    // =====================================================================

    @Composable
    private fun MainPanel(webView: WebView, imageCache: NetworkImageCache) {
        val context = LocalContext.current
        val scroll = rememberScrollState()
        LaunchedEffect(Unit) {
            // 后台拉模型/题型列表，填充后选中当前已存值（Compose 无程序选中回调，不需抑制标记）
            loadModels()
            loadQuestionTypes()
            // 初始无图时加载默认示例图（对齐扩展 popup 默认 IMAGE_SRC=defaultImageUrl）
            if (previewBitmap == null) {
                loadDefaultImage { bmp -> if (bmp != null) showPreview(bmp) }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(20.dp),
        ) {
            // 1. 登录状态卡
            LoginCard()
            Spacer(Modifier.height(16.dp))

            // 2. 模型（对齐扩展：第一项"自动选择"(auto) + 服务端 getModels 动态加载）
            Label("模型")
            ModelDropdown(
                options = _modelOptions.value,
                selectedValue = modelValue,
                onSelect = { sel ->
                    if (sel.value != modelValue) {
                        modelValue = sel.value
                        onSettingsEdited()
                    }
                },
            )
            Spacer(Modifier.height(16.dp))

            // 3. AI 结果延迟
            Label("AI 结果延迟 (秒)")
            DelayRow()
            Spacer(Modifier.height(16.dp))

            // 4. 评分标准 + 题型
            CriteriaHeaderRow()
            QuestionTypeRow()
            Spacer(Modifier.height(8.dp))
            CriteriaTable()
            Spacer(Modifier.height(8.dp))

            // 5. 特殊键盘（插入上下标/箭头/圈号到最近聚焦的评分标准输入框）
            SpecialKeyboardSection()
            Spacer(Modifier.height(16.dp))

            // 6. 答题卡图片：同步/粘贴/重置 + 预览 + 结果文本
            ImageHeaderRow()
            ImagePreview()
            GradeResultText()
            Spacer(Modifier.height(8.dp))

            // 7. 评分按钮（全宽绿）：用预览区当前图片 → testMarkImage → 结果文本
            GradeButton()
        }
    }

    // ---------- 登录状态卡 ----------

    @Composable
    private fun LoginCard() {
        val credits = _credits.value
        val loggedIn = _loggedIn.value
        val username = _username.value
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(CARD_BLUE)
                .padding(14.dp, 12.dp, 14.dp, 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (loggedIn) {
                    Text(
                        "已登录：$username",
                        color = GREEN, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.width(12.dp))
                    PillButton("退出", ERROR_RED) {
                        resetAccountState()
                    }
                } else {
                    Text("未登录", color = ERROR_RED, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(12.dp))
                    PillButton("扫码登录", LINK_BLUE) { page = PanelPage.Login }
                }
                Spacer(Modifier.weight(1f))
                LinkText("使用说明") { openUrl(HOST) }
            }
            if (loggedIn) {
                // 额度行（对齐扩展 popup：已用 X 份 / 剩余 Y 份 + 详情/充值链接）
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    Text(
                        credits?.let { "已用 ${it.first} 份 / 剩余 ${it.second} 份" } ?: "",
                        color = TEXT_GRAY, fontSize = 12.sp, modifier = Modifier.weight(1f),
                    )
                    LinkText("详情") { openUrl(HOST + "/app/#/usage") }
                    Spacer(Modifier.width(12.dp))
                    LinkText("充值(0.3元/100份)") { openUrl(HOST + "/app/#/recharge") }
                }
                // getBalance 后台拉取；markImage 返回 usage 时经 _credits 实时刷新
                LaunchedEffect(Unit) {
                    loadBalance { consumed, remaining -> _credits.value = consumed to remaining }
                }
            }
        }
    }

    // ---------- 模型 / 题型下拉 ----------

    /** 下拉选择器（Compose 版 Spinner）：点击展开 DropdownMenu，选中即回调。 */
    @Composable
    private fun ModelDropdown(
        options: List<ModelOption>,
        selectedValue: String,
        onSelect: (ModelOption) -> Unit,
    ) {
        var expanded by remember { mutableStateOf(false) }
        val label = options.firstOrNull { it.value == selectedValue }?.label
            ?: options.firstOrNull()?.label
            ?: selectedValue
        Box {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, BORDER_GRAY, RoundedCornerShape(8.dp))
                    .clickable { expanded = true }
                    .padding(10.dp),
            ) {
                Text(label, color = TEXT_DARK, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Text("▾", color = TEXT_GRAY, fontSize = 14.sp)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { opt ->
                    DropdownMenuItem(
                        text = { Text(opt.label, fontSize = 14.sp) },
                        onClick = { expanded = false; onSelect(opt) },
                    )
                }
            }
        }
    }

    @Composable
    private fun QuestionTypeRow() {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.weight(1f)) {
                ModelDropdown(
                    options = _qtOptions.value,
                    selectedValue = questionType,
                    onSelect = { opt -> handleQuestionTypeChange(opt.value) },
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "正确设置题型能提高 AI 评分准确率",
                color = TEXT_GRAY, fontSize = 12.sp,
            )
        }
    }

    // ---------- AI 结果延迟 ----------

    @Composable
    private fun DelayRow() {
        Row(verticalAlignment = Alignment.CenterVertically) {
            NumberField(
                value = aiDelayMin,
                modifier = Modifier.weight(1f),
                onText = { n ->
                    aiDelayMin = n
                    // 对齐扩展：min 变化时 max = max(min, max)
                    if (aiDelayMax < n) aiDelayMax = n
                    onSettingsEdited()
                },
            )
            Text("  ~  ", color = TEXT_GRAY, fontSize = 14.sp)
            NumberField(
                value = aiDelayMax,
                modifier = Modifier.weight(1f),
                onText = { n ->
                    aiDelayMax = n
                    // 对齐扩展：max 变化时 min = min(min, max)
                    if (aiDelayMin > n) aiDelayMin = n
                    onSettingsEdited()
                },
            )
        }
    }

    // ---------- 评分标准表 ----------

    @Composable
    private fun CriteriaHeaderRow() {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("评分标准", modifier = Modifier.weight(1f))
            PillButton("重置", GREEN) {
                // 对齐扩展重置：评分标准回默认 + 题型回 default + 清单行暂存
                criteria = CriteriaStore.default()
                questionType = "default"
                criteriaBackup = null
                clearEditState()
                onSettingsEdited()
            }
        }
    }

    @Composable
    private fun CriteriaTable() {
        val list = criteria
        val single = isSingleRow(questionType)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // 整表网格外框（对齐插件 table,th,td 边框；内部格线=每列垂直分隔线 + 行间水平线）
                // 圆角与其它带边框元素一致（下拉/按钮 8dp）；先 border 后 clip，描边贴圆角、
                // 内部表头底色与格线被裁到圆角内
                .border(1.dp, GRID, RoundedCornerShape(8.dp))
                .clip(RoundedCornerShape(8.dp)),
        ) {
            // 表头行：浅灰底 + 垂直格线分隔列（height(IntrinsicSize.Min) 让格线撑满行高）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BG_GRAY)
                    .height(IntrinsicSize.Min),
            ) {
                HeaderCell("序号", Modifier.width(40.dp))
                GridVDivider()
                HeaderCell("位置", Modifier.width(56.dp))
                GridVDivider()
                HeaderCell("分值", Modifier.width(44.dp))
                GridVDivider()
                HeaderCell("评分标准", Modifier.weight(1f))
                if (!single) {
                    GridVDivider()
                    HeaderCell("", Modifier.width(36.dp))
                }
            }
            CellDivider()
            list.forEachIndexed { i, item ->
                // 行级 key：行身份随稳定 id 走，增删行/换题型时每行 remember 态（⋮ 展开等）不错位
                key(item.id) {
                    CriteriaRow(index = i, item = item, singleRow = single)
                }
                CellDivider()
            }
        }
    }

    @Composable
    private fun CriteriaRow(index: Int, item: CriteriaItem, singleRow: Boolean) {
        Row(
            // height(IntrinsicSize.Min)：行高=最高子项，垂直格线据此撑满整行
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                "${index + 1}",
                color = TEXT_DARK, fontSize = 13.sp,
                modifier = Modifier
                    .width(40.dp)
                    .padding(4.dp, 10.dp, 4.dp, 10.dp),
            )
            GridVDivider()
            CriteriaTextField(
                key = CriteriaFieldKey(item.id, CriteriaField.Position),
                initial = item.position,
                modifier = Modifier.width(56.dp),
                numeric = false,
            )
            GridVDivider()
            CriteriaTextField(
                key = CriteriaFieldKey(item.id, CriteriaField.Points),
                initial = formatPoints(item.points),
                modifier = Modifier.width(44.dp),
                numeric = true,
            )
            GridVDivider()
            CriteriaTextField(
                key = CriteriaFieldKey(item.id, CriteriaField.Marking),
                initial = item.markingCriteria,
                modifier = Modifier.weight(1f),
                numeric = false,
            )
            if (!singleRow) {
                GridVDivider()
                MoreButton(index)
            }
        }
    }

    /** 可编辑单元格：文本+光标存 fieldStates（按 key），插入/外部变化不丢焦点。
     *  位置/评分标准是多行 textarea（对齐扩展），加 max-height 限制：长内容输入框内滚动，
     *  不再把整行撑高（对齐插件 popup/index.css #criteriaTable textarea max-height:120px）。 */
    @Composable
    private fun CriteriaTextField(
        key: CriteriaFieldKey,
        initial: String,
        modifier: Modifier,
        numeric: Boolean,
    ) {
        val tfv = fieldStates[key] ?: TextFieldValue(initial, TextRange(initial.length))
        BasicTextField(
            value = tfv,
            onValueChange = { v ->
                fieldStates[key] = v
                onCriteriaText(key, v.text)
                if (focusedField == key) {
                    focusedSelectionStart = v.selection.start
                    focusedSelectionEnd = v.selection.end
                }
            },
            modifier = modifier
                // 输入格无独立边框：整表网格（CriteriaTable/Row 的 GRID 线）已提供可编辑区
                // 视觉；这里只做内边距 + 限高内滚（分值单行 numeric 不设上限）
                .then(if (!numeric) Modifier.heightIn(max = MAX_CRITERIA_FIELD_HEIGHT) else Modifier)
                .padding(4.dp, 8.dp, 4.dp, 8.dp)
                .onFocusChanged { st ->
                    if (st.isFocused) {
                        if (key.field == CriteriaField.Points) {
                            // 分值只接受数字：焦点时清空文本输入框引用，特殊键盘插入会提示先点文本框
                            focusedField = null
                        } else {
                            focusedField = key
                            focusedSelectionStart = tfv.selection.start
                            focusedSelectionEnd = tfv.selection.end
                        }
                    }
                },
            textStyle = TextStyle(fontSize = 13.sp, color = TEXT_DARK),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text,
            ),
            singleLine = numeric,
            // 位置/评分标准可多行（对齐扩展 textarea）；分值单行
            minLines = if (numeric) 1 else 2,
            cursorBrush = androidx.compose.ui.graphics.SolidColor(GREEN),
        )
    }

    /** ⋮ 菜单：增删行（平板友好）。singleRow 隐藏（整体给分，禁增删）。 */
    @Composable
    private fun MoreButton(index: Int) {
        var expanded by remember { mutableStateOf(false) }
        Box(
            modifier = Modifier
                .width(36.dp)
                .clickable { expanded = true }
                .padding(4.dp, 12.dp, 4.dp, 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("⋮", color = TEXT_GRAY, fontSize = 20.sp)
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(text = { Text("在上方插入一行", fontSize = 14.sp) }, onClick = {
                    expanded = false
                    criteria.add(index, CriteriaItem("", 1.0, ""))
                    clearEditState()
                    onSettingsEdited()
                })
                DropdownMenuItem(text = { Text("在下方插入一行", fontSize = 14.sp) }, onClick = {
                    expanded = false
                    criteria.add(index + 1, CriteriaItem("", 1.0, ""))
                    clearEditState()
                    onSettingsEdited()
                })
                DropdownMenuItem(text = { Text("删除该行", fontSize = 14.sp) }, onClick = {
                    expanded = false
                    if (criteria.size > 1) {
                        criteria.removeAt(index)
                        clearEditState()
                        onSettingsEdited()
                    } else {
                        Toast.makeText(panelContext, "至少保留一行", Toast.LENGTH_SHORT).show()
                    }
                })
            }
        }
    }

    // ---------- 特殊键盘 ----------

    /** 插入评分标准输入框的特殊字符（上下标/箭头/圈号，与扩展 specialChars 一致）。 */
    private val specialChars: List<List<String>> = listOf(
        listOf("⁰", "¹", "²", "³", "⁴", "⁵", "⁶", "⁷", "⁸", "⁹", "⁺", "⁻"),
        listOf("₀", "₁", "₂", "₃", "₄", "₅", "₆", "₇", "₈", "₉", "₊", "₋"),
        listOf("↑", "↓", "ₐ", "ᴀ", "△", "≤", "≥", "≠", "∙"),
        listOf("①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧", "⑨"),
    )

    @Composable
    private fun SpecialKeyboardSection() {
        val context = LocalContext.current
        val view = LocalView.current
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.fillMaxWidth()) {
            PillButton("特殊键盘", GREEN) {
                val show = !_specialKeyOpen.value
                _specialKeyOpen.value = show
                if (show) {
                    // 收起系统软键盘，避免遮挡特殊符号面板（输入焦点/光标仍保留在评分标准输入框）
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.hideSoftInputFromWindow(view.windowToken, 0)
                }
            }
            if (_specialKeyOpen.value) {
                Spacer(Modifier.height(4.dp))
                SpecialKeyboardGrid { ch -> insertSpecialChar(ch) }
                // 对齐扩展 popup 特殊键盘底部：更多符号外链（浏览器打开符号站）
                Spacer(Modifier.height(6.dp))
                LinkText("更多符号") { openUrl("https://symboltown.com/zh/") }
            }
        }
    }

    @Composable
    private fun SpecialKeyboardGrid(onChar: (String) -> Unit) {
        val cols = specialChars.maxOf { it.size }
        Column(modifier = Modifier.fillMaxWidth()) {
            specialChars.forEach { rowChars ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    rowChars.forEach { ch ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(2.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(WHITE)
                                .border(1.dp, BORDER_GRAY, RoundedCornerShape(4.dp))
                                .clickable { onChar(ch) }
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(ch, color = TEXT_DARK, fontSize = 14.sp)
                        }
                    }
                    repeat(cols - rowChars.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }

    // ---------- 答题卡图片 ----------

    @Composable
    private fun ImageHeaderRow() {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                previewBitmap?.let { "答题卡图片 (${it.width}x${it.height})" } ?: "答题卡图片",
                color = TEXT_DARK, fontSize = 13.sp, modifier = Modifier.weight(1f),
            )
            PillButton("同步", GREEN, 12.sp) { syncImage() }
            Spacer(Modifier.width(6.dp))
            PillButton("重置", GREEN, 12.sp) {
                loadDefaultImage { bmp ->
                    if (bmp != null) showPreview(bmp)
                    else Toast.makeText(panelContext, "加载默认图片失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    @Composable
    private fun ImagePreview() {
        val bmp = previewBitmap
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp)
                .background(BG_GRAY),
        ) {
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "答题卡图片预览",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            }
        }
    }

    @Composable
    private fun GradeResultText() {
        val result = _gradeResult.value
        Text(
            result.text,
            color = if (result.isError) ERROR_RED else TEXT_DARK,
            fontSize = 13.sp,
            modifier = Modifier.padding(vertical = 6.dp),
        )
    }

    @Composable
    private fun GradeButton() {
        val grading = _grading.value
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(GREEN)
                .clickable(enabled = !grading) { if (!grading) gradeImage() },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (grading) "评分中..." else "评分",
                color = WHITE, fontSize = 16.sp, fontWeight = FontWeight.Bold,
            )
        }
    }

    // ---------- 登录页 ----------

    @Composable
    private fun LoginPage() {
        val context = LocalContext.current
        LaunchedEffect(Unit) { startLoginFlow() }
        Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PillButton("← 返回", TEXT_GRAY) { page = PanelPage.Main }
                Spacer(Modifier.width(12.dp))
                Text("微信扫码登录", color = TEXT_DARK, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(24.dp))
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val qr = _qr.value
                Box(modifier = Modifier.size(200.dp).background(BG_GRAY)) {
                    if (qr != null) {
                        Image(qr.asImageBitmap(), contentDescription = "登录二维码", modifier = Modifier.fillMaxSize())
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(_qrTip.value, color = TEXT_GRAY, fontSize = 13.sp, textAlign = TextAlign.Center)
            }
        }
    }

    // =====================================================================
    //  通用控件
    // =====================================================================

    @Composable
    private fun Label(text: String, modifier: Modifier = Modifier) {
        Text(
            text,
            color = TEXT_DARK, fontSize = 14.sp, fontWeight = FontWeight.Bold,
            modifier = modifier.padding(vertical = 6.dp),
        )
    }

    @Composable
    private fun PillButton(
        text: String,
        bg: ComposeColor,
        fontSize: androidx.compose.ui.unit.TextUnit = 13.sp,
        onClick: () -> Unit,
    ) {
        Text(
            text,
            color = WHITE, fontSize = fontSize,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(bg)
                .clickable { onClick() }
                .padding(14.dp, 8.dp, 14.dp, 8.dp),
        )
    }

    @Composable
    private fun LinkText(text: String, onClick: () -> Unit) {
        Text(
            text,
            color = LINK_BLUE, fontSize = 12.sp,
            textDecoration = TextDecoration.Underline,
            modifier = Modifier.clickable { onClick() },
        )
    }

    @Composable
    private fun NumberField(value: Int, modifier: Modifier, onText: (Int) -> Unit) {
        // 用 BasicTextField + 自定义边框（与模型下拉同款）：M3 OutlinedTextField 默认 56dp
        // 高 + 16dp 上下内边距，压高度会把数字竖直裁掉；这里 40dp 高，数字完整显示。
        // singleLine 文本默认贴顶，用 decorationBox 包一层垂直居中（水平左对齐）——
        // 官方/社区对固定高度 TextField 居中文本的规范做法。
        BasicTextField(
            value = value.toString(),
            onValueChange = { onText(it.toIntOrNull() ?: 0) },
            modifier = modifier
                .height(40.dp)
                .clip(RoundedCornerShape(8.dp))
                .border(1.dp, BORDER_GRAY, RoundedCornerShape(8.dp)),
            textStyle = TextStyle(fontSize = 14.sp, color = TEXT_DARK),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            cursorBrush = androidx.compose.ui.graphics.SolidColor(GREEN),
            decorationBox = { innerTextField ->
                Box(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) { innerTextField() }
            },
        )
    }

    @Composable
    private fun HeaderCell(text: String, modifier: Modifier) {
        Text(
            text,
            color = TEXT_GRAY, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            modifier = modifier.padding(4.dp, 10.dp, 4.dp, 10.dp),
        )
    }

    @Composable
    private fun CellDivider() {
        HorizontalDivider(
            thickness = 1.dp,
            color = GRID,
        )
    }

    /** 表格竖向格线（1dp 浅灰）：配合行 height(IntrinsicSize.Min) 撑满整行高。 */
    @Composable
    private fun GridVDivider() {
        Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(GRID))
    }

    // =====================================================================
    //  评分标准字段 key / 数据写入
    // =====================================================================

    private enum class CriteriaField { Position, Points, Marking }
    /** 可编辑单元格键：行稳定 id（非 index，增删行不错位）+ 字段。 */
    private data class CriteriaFieldKey(val rowId: Long, val field: CriteriaField)
    private data class GradeResult(val text: String, val isError: Boolean)

    /** 编辑单元格 → 写回 criteria（不重建，保留焦点/光标）并触发 debounce 云端同步。 */
    private fun onCriteriaText(key: CriteriaFieldKey, text: String) {
        val i = rowIndex(key.rowId)
        if (i < 0) return
        val list = criteria
        val item = list[i]
        list[i] = when (key.field) {
            CriteriaField.Position -> item.copy(position = text)
            CriteriaField.Points -> item.copy(points = text.toDoubleOrNull() ?: 0.0)
            CriteriaField.Marking -> item.copy(markingCriteria = text)
        }
        onSettingsEdited()
    }

    /** 插入特殊字符到聚焦的评分标准输入框光标处（对齐扩展 popup 特殊键盘行为）。 */
    private fun insertSpecialChar(ch: String) {
        val key = focusedField ?: run {
            Toast.makeText(panelContext, "请先点击评分标准的输入框", Toast.LENGTH_SHORT).show()
            return
        }
        if (key.field == CriteriaField.Points) return
        val i = rowIndex(key.rowId)
        if (i < 0) return
        val list = criteria
        val item = list[i]
        val cur = when (key.field) {
            CriteriaField.Position -> item.position
            CriteriaField.Marking -> item.markingCriteria
            CriteriaField.Points -> return
        }
        val selStart = focusedSelectionStart.coerceIn(0, cur.length)
        val selEnd = focusedSelectionEnd.coerceIn(selStart, cur.length)
        val next = cur.substring(0, selStart) + ch + cur.substring(selEnd)
        when (key.field) {
            CriteriaField.Position -> list[i] = item.copy(position = next)
            CriteriaField.Marking -> list[i] = item.copy(markingCriteria = next)
            CriteriaField.Points -> return
        }
        val existing = fieldStates[key] ?: TextFieldValue(next, TextRange(selStart + ch.length))
        fieldStates[key] = existing.copy(text = next, selection = TextRange(selStart + ch.length))
        focusedSelectionStart = selStart + ch.length
        focusedSelectionEnd = selStart + ch.length
        onSettingsEdited()
    }

    /** 分值显示：整数去尾 0（1.0 → "1"），小数保留原样（1.5 → "1.5"）。 */
    private fun formatPoints(p: Double): String {
        return if (p == p.toLong().toDouble()) p.toLong().toString() else p.toString()
    }

    // =====================================================================
    //  配置云同步（对齐插件 settingsSync.ts）
    // =====================================================================

    /** 本地配置编辑（评分标准/题型/模型变化）→ debounce 3s 推云端。未登录仅内存不推。 */
    private fun onSettingsEdited() {
        if (applyingSync) return
        val token = panelLogin?.token() ?: return
        pushRunnable?.let { mainHandler.removeCallbacks(it) }
        pushRunnable = object : Runnable {
            override fun run() {
                // 执行后清空引用，避免后续 flushPendingSync 重复推送同一轮
                pushRunnable = null
                pushSettingsLoop(token)
            }
        }
        mainHandler.postDelayed(pushRunnable!!, 3000)
    }

    /** App 退后台/销毁前立即补推 debounce 中的改动（对齐扩展 settingsSync onSuspend）。 */
    fun flushPendingSync() {
        val pending = pushRunnable ?: return
        mainHandler.removeCallbacks(pending)
        pushRunnable = null
        pending.run()
    }

    /** 退出登录时取消尚未发出的 debounce 推送（避免用旧 token 推旧配置）。 */
    private fun clearPendingSync() {
        val pending = pushRunnable ?: return
        mainHandler.removeCallbacks(pending)
        pushRunnable = null
    }

    /** 退出登录：清账号相关状态（待确认 markRecordId、内存配置、额度、待推同步）。 */
    private fun resetAccountState() {
        panelLogin?.logout()
        clearPendingSync()
        autoGrader?.reset()
        resetConfig()
        _credits.value = null
        updateLoginUiState()
        clearEditState()
    }

    /** 鉴权失效（token 被服务器轮转/401）：按未登录处理——清会话、配置回默认、登录卡显示未登录。
     *  服务器调试环境会轮转 token，本地字符串还在但已无效，isLoggedIn() 只看字符串会误报已登录。 */
    private fun handleAuthError(err: GradeError) {
        if (err.status == 401 || err.errorCode == "API_UNAUTHORIZED") {
            android.util.Log.w("Auth", "token 失效（${err.status}/${err.errorCode}），按未登录处理")
            mainHandler.post { resetAccountState() }
        }
    }

    /** 配置回默认（对齐扩展 defaultSettings）；仅内存态，登录后 pull 云端覆盖。 */
    private fun resetConfig() {
        criteria = CriteriaStore.default()
        questionType = "default"
        modelValue = "auto"
        aiDelayMin = 0
        aiDelayMax = 0
        aiResultFontSize = 14
        criteriaBackup = null
    }

    /** 推送串行化（对齐插件 pushSettingsNow）：同一时刻仅一个 saveSettings 在途。 */
    private fun pushSettingsLoop(token: String) {
        if (pushingSync) {
            syncDirty = true
            return
        }
        pushingSync = true
        fun loop() {
            syncDirty = false
            // 键名对齐 extension storageKeys：AI_MODEL=aiModel_v4 / CRITERIA_CONFIG /
            // AI_DELAY / AI_RESULT_FONT_SIZE / QUESTION_TYPE（整包 5 键，避免覆盖丢失字段）
            val data = SyncPayload(
                aiModel = modelValue.ifBlank { "auto" },
                criteriaConfig = CriteriaStore.toItems(criteria),
                aiDelay = listOf(aiDelayMin, aiDelayMax),
                aiResultFontSize = aiResultFontSize,
                questionType = questionType,
            )
            MarkingApi().saveSettings(token, data,
                onResult = { mainHandler.post { if (syncDirty) loop() else pushingSync = false } },
                onError = { err ->
                    android.util.Log.w("Sync", "push fail: ${err.message}")
                    handleAuthError(err)
                    mainHandler.post { pushingSync = false }
                })
        }
        loop()
    }

    /** 拉取云端配置（对齐插件 pullSettings）：云端无记录（新用户首次）→ 采纳本地推上云。 */
    private fun pullSettings(onDone: () -> Unit) {
        val token = panelLogin?.token() ?: run { onDone(); return }
        MarkingApi().getSettings(token,
            onResult = { resp ->
                mainHandler.post {
                    val data = resp.data
                    if (data == null) {
                        android.util.Log.d("Sync", "first sync: push local to cloud")
                        pushSettingsLoop(token)
                    } else {
                        applyingSync = true
                        try {
                            // 缺失字段不改本地（对齐原 optString/isNotBlank 语义）
                            CriteriaStore.fromItems(data.criteriaConfig)?.let { criteria = it }
                            data.questionType?.takeIf { it.isNotBlank() }?.let { questionType = it }
                            // 键名对齐 extension storageKeys：AI_MODEL=aiModel_v4
                            data.aiModel?.takeIf { it.isNotBlank() }?.let { modelValue = it }
                            data.aiDelay?.let { arr ->
                                if (arr.size >= 2) {
                                    aiDelayMin = arr[0]
                                    aiDelayMax = arr[1]
                                }
                            }
                            data.aiResultFontSize?.let { aiResultFontSize = it }
                        } finally {
                            applyingSync = false
                        }
                    }
                    onDone()
                }
            },
            onError = { err ->
                android.util.Log.w("Sync", "pull fail: ${err.message}")
                handleAuthError(err)
                mainHandler.post { onDone() }
            })
    }

    // =====================================================================
    //  题型切换（对齐插件 popup 的 onChange）
    // =====================================================================

    private fun handleQuestionTypeChange(next: String) {
        val prev = questionType
        val prevSingle = isSingleRow(prev)
        val nextSingle = isSingleRow(next)
        when {
            nextSingle && !prevSingle -> {
                val config = criteria
                // 对齐扩展：多行才暂存；当前仅一行时清掉旧暂存，避免残留。
                // 拷贝出来：criteria 是 SnapshotStateList，存本体在恢复时 clear+addAll 会自清空
                if (config.size > 1) criteriaBackup = config.toMutableList() else criteriaBackup = null
                criteria = mutableListOf(config.firstOrNull() ?: CriteriaItem("", 1.0, ""))
                questionType = next
                clearEditState()
                onSettingsEdited()
            }
            !nextSingle && prevSingle -> {
                val backup = criteriaBackup
                if (backup != null) {
                    criteria = backup
                    criteriaBackup = null
                }
                questionType = next
                clearEditState()
                onSettingsEdited()
            }
            else -> {
                questionType = next
                onSettingsEdited()
            }
        }
    }

    // =====================================================================
    //  模型 / 题型列表加载
    // =====================================================================

    private fun loadModels() {
        MarkingApi().getModels(
            onResult = { list ->
                mainHandler.post {
                    _modelOptions.value = listOf(ModelOption("自动选择", "auto")) + list.map { ModelOption(it.label, it.id) }
                }
            },
            onError = { e -> android.util.Log.w("Model", "getModels fail: $e") },
        )
    }

    private fun loadQuestionTypes() {
        MarkingApi().getQuestionTypes(
            onResult = { list ->
                mainHandler.post {
                    val opts = list.map { ModelOption(it.label, it.value) }
                    _qtOptions.value = opts
                    // 对齐扩展：本地/云端题型已不在服务端白名单 → 回退 default
                    if (opts.isNotEmpty() && opts.none { it.value == questionType }) {
                        questionType = "default"
                        clearEditState()
                        onSettingsEdited()
                    }
                }
            },
            onError = { e -> android.util.Log.w("QuestionType", "getQuestionTypes fail: $e") },
        )
    }

    // =====================================================================
    //  图片 / 评分 / 登录
    // =====================================================================

    /** 公开给 MainActivity 在导航开始时清旧页面预评分/图片数量缓存（对齐扩展 tab 重载清缓存）。 */
    fun onPageStarted() {
        autoGrader?.onPageStarted()
    }

    /** 公开给 MainActivity 在 onPageFinished 时注入内容脚本（自动评分链路）。 */
    fun onPageFinished(webView: WebView) { // 参数保持调用方语义，实际实例在挂载时创建
        autoGrader?.onPageFinished()
    }

    /** 自动评分请求配置快照（主线程调用；criteria 复制一份避免后台并发）。 */
    private fun autoConfig(): AutoGrader.Config {
        val list = criteria.toMutableList()
        return AutoGrader.Config(
            model = modelValue.ifBlank { "auto" },
            config = CriteriaStore.toItems(list),
            questionType = questionType,
        )
    }

    /** 答题卡同步（对齐扩展 popup syncImageSrc）：拿当前题切片 src → 拦截缓存合并缩放 → 预览。 */
    private fun syncImage() {
        val webView = panelWebView ?: return
        val imageCache = panelImageCache ?: return
        ImagePipeline.fetchMergedBitmap(webView, imageCache) { fetched, err ->
            mainHandler.post {
                if (fetched != null) {
                    showPreview(fetched.bitmap)
                    _gradeResult.value = GradeResult("", false)
                } else {
                    // 对齐扩展 popup 同步失败诊断：附 App/系统版本，便于反馈问题定位
                    _gradeResult.value = GradeResult(
                        (err ?: "取图失败") +
                            "\nApp 版本: ${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})",
                        true,
                    )
                }
            }
        }
    }

    /** 在预览区显示图片（更新 previewBitmap 供评分使用，所见即所评）。 */
    private fun showPreview(bmp: Bitmap) {
        previewBitmap = bmp
    }

    /** 加载扩展默认示例图（对齐扩展 popup defaultImageUrl），回调在主线程。 */
    private fun loadDefaultImage(onResult: (Bitmap?) -> Unit) {
        val context = panelContext ?: return
        Thread {
            val bmp = try {
                // 先读字节再解码，避免 AssetInputStream 关闭/复用导致解码失败
                val bytes = context.assets.open(DEFAULT_IMAGE_ASSET).use { it.readBytes() }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (e: Exception) {
                android.util.Log.w("Drawer", "load default image fail: ${e.message}")
                null
            }
            val prepared = bmp?.let { ImagePipeline.prepareBitmap(it) }
            mainHandler.post { onResult(prepared) }
        }.start()
    }

    /** 拉取额度（对齐扩展 popup api.ai.getBalance），回调切回主线程。 */
    private fun loadBalance(onLoaded: (Int, Int) -> Unit) {
        val token = panelLogin?.token() ?: return
        MarkingApi().getBalance(
            token,
            onResult = { b ->
                mainHandler.post { onLoaded(b.consumedCredits, b.remainingCredits) }
            },
            onError = { err ->
                android.util.Log.w("Balance", "getBalance fail: ${err.message}")
                handleAuthError(err)
            },
        )
    }

    /** 系统浏览器打开链接（使用说明/额度详情/充值，对齐扩展 popup 外链）。 */
    private fun openUrl(url: String) {
        val context = panelContext ?: return
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- 评分逻辑 ----------

    /** 测试评分（对齐扩展 popup 评分按钮）：预览图 → dataUrl → testMarkImage（不扣费）。 */
    private fun gradeImage() {
        if (_grading.value) return
        val token = panelLogin?.token() ?: ""
        val bmp = previewBitmap
        if (bmp == null) {
            _gradeResult.value = GradeResult("请先点「同步」或「重置」获取答题卡图片", true)
            return
        }
        val model = modelValue.ifBlank { "auto" }
        val config = CriteriaStore.toItems(criteria)
        val dataUrl = ImagePipeline.bitmapToDataUrl(bmp)
        android.util.Log.d("Grade", "testMarkImage model=$model qt=$questionType dataUrl.len=${dataUrl.length}")
        _grading.value = true
        _gradeResult.value = GradeResult("", false)
        MarkingApi().testMarkImage(
            token,
            MarkImageRequest(model = model, config = config, imageUrl = dataUrl, questionType = questionType),
            onResult = { result ->
                val msg = result.mapIndexed { i, r -> "${i + 1}. ${r.text}（${r.score}分，${r.reason}）" }
                    .joinToString("\n")
                mainHandler.post {
                    _gradeResult.value = GradeResult(msg, false)
                    _grading.value = false
                }
            },
            onError = { err ->
                handleAuthError(err)
                mainHandler.post {
                    // err.message 是 Java 平台类型（String!），显式标可空避免误报、保留运行时兜底
                    val msg: String? = err.message
                    _gradeResult.value = GradeResult(msg ?: "评分失败", true)
                    _grading.value = false
                }
            },
        )
    }

    // ---------- 登录 ----------

    /** 启动微信扫码登录（回调切主线程；onToken 后拉云端配置回主面板）。 */
    private fun startLoginFlow() {
        val login = panelLogin ?: return
        val context = panelContext
        login.startLogin(
            onQr = { url ->
                mainHandler.post {
                    _qr.value = qrBitmap(url, 400)
                    _qrTip.value = "请使用微信扫描二维码"
                }
            },
            onToken = { _, username ->
                mainHandler.post {
                    if (context != null) {
                        Toast.makeText(context, "登录成功：$username", Toast.LENGTH_SHORT).show()
                    }
                    // 登录卡显示态切到已登录（username 已由 LoginManager 写入 prefs）
                    updateLoginUiState()
                    _credits.value = null
                    // 对齐扩展 content.ts：AUTH_TOKEN 写入后 location.reload()——页面重新加载，
                    // content.js 重新注入（用新 token 起评分链路，清掉旧 token 期的页面态）。
                    panelWebView?.reload()
                    settingsLoaded.value = false
                    // 登录成功拉云端配置（新用户首同步推本地上云），完成后进主面板显示云端配置
                    pullSettings { settingsLoaded.value = true; clearEditState() }
                    page = PanelPage.Main
                }
            },
            onError = { msg ->
                mainHandler.post { _qrTip.value = msg }
            },
        )
    }

    /** ZXing 把二维码内容生成 Bitmap（黑白 QR）。 */
    private fun qrBitmap(content: String, sizePx: Int): Bitmap {
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        for (x in 0 until sizePx) {
            for (y in 0 until sizePx) {
                bmp.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
            }
        }
        return bmp
    }
}
