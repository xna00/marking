# 预评分：安卓 vs 扩展差异记录

对齐基准：`extension/logRequest.ts`、`extension/aiHook.ts`、`extension/content.ts`、`extension/ai.ts`。
实现位置：`android/app/src/main/java/top/xna00/marking/AutoGrader.kt`、`ImagePipeline.kt`、`NetworkImageCache.kt`、`MainActivity.kt`、`DrawerPanel.kt`。

以下均为**不影响评分结果正确性**（不改变发给 `markImage` 的题图/模型/评分标准）的残余差异，按影响程度排列。

## 1. 配置快照时机（已对齐，仅备忘）

- **扩展**：`aiHook` → `recognizeImage` 在请求时读 `AI_MODEL` / `CRITERIA_CONFIG` / `QUESTION_TYPE`；`content.ts:322-329` 在**展示时**再读 `AI_DELAY`、`AI_RESULT_FONT_SIZE`、`CRITERIA_CONFIG` 的 `points`。
- **安卓**：`runScore` 不再把展示参数存进 `PreScore`；`awaitAndDisplay` 只注入评分结果，页面 `content.js` 的 `showResult` 在展示前调用 `markingAndroid.getDisplayConfig()` 读取当前 `fontSize` / `delayMin` / `delayMax` / `points`（`DrawerPanel.displayConfigSnapshot` 随组合状态更新），随机延迟后再显示并 `markHandled`。`markImage` 请求仍用评分开始时快照的 `model/config/questionType`。
- **说明**：预评分结果等待/展示期间修改字号、延迟或评分标准，展示时都会采用最新值，与扩展一致。

## 2. 页面 reload 时清 `scores`

- **安卓**：`onPageStarted` 清 `scores` / `pendingPreScoreUrls` / `networkCachedUrls` / `cachedImageCount`；reload 后重新预评分或按需评分。
- **扩展**：tab reload 只清 `urlResponseMap` / `imageMap` / `tabImageCount`；`urlResultMap` 在 background 中跨 reload 保留，重载同一题会复用旧结果（`aiHook` 的 `urlResultMap.has(url)` 直接 return）。
- **影响**：不会显示错结果；但同一配置下安卓 reload 会多一次 `markImage`（多消耗额度和可能的 AI 非确定性差异）；改了配置时安卓重评反而更符合当前配置。
- **说明**：这是安卓有意的保守选择，避免旧 token/旧配置结果跨页面复用。

## 3. 预评分缓存淘汰顺序

- **安卓**：`scores` 为带锁访问序 `LinkedHashMap(accessOrder=true)`，20 条 LRU（`getScore` 命中刷新）。
- **扩展**：`urlResultMap = new Map([...entries()].slice(-20))`，按插入序保留最近 20 条。
- **影响**：仅第 21 题以后淘汰哪条旧预评分不同；最坏回退到按需评分多一次调用，结果正确。

## 4. 测试页图片数量查询不一致

- **安卓**：`countJs` 对齐扩展 `logRequest getImageCount`（bsedu `max(1, .divimage img)`，其余 `.outBox:not(.hideBox) .imgSection>img`，测试页可用 `data-marking-handler` 覆盖）。
- **content.js**：测试页 `testPageHandlers.getImageCount` 固定返回 1；生产 wy/bsedu 与 `countJs` 选择器一致。
- **影响**：仅 debug 测试页；多图测试页目前 `matched=1 < count=2` 不预评分，走按需合并兜底；生产平台不受影响。

## 5. 401 时 `onAuthInvalid` 的触发时机

- **安卓**：预评分 `runScore` 遇到 401 立即置 `pre.unauthorized` 并调 `onAuthInvalid(e)`，同时在 `ensureScore` 失败后 `clearScores()`。
- **扩展**：401 要等内容脚本 `getAIResult` 等待该 Promise 时才在 `awaitResult` 里处理（清 `urlResultMap` + 设置角标）。
- **影响**：只是登录卡片/会话清理出现得更早；不改变评分正确性。
- **备注**：安卓正常「401 → 登录 → 页面 reload」流程中 `onPageStarted` 已清 `scores`，因此 401 的 `clearScores()` 对 reload 路径是冗余兜底；保留用于覆盖非 reload 路径和与扩展语义一致。

## 6. 预评分失败后的重试表现（已对齐，仅备忘）

- **扩展**：预评分 Promise rejected 会留在 `urlResultMap`，内容脚本 `getAIResult` 取到后显示一次错误并 `urlResultMap.delete`，之后要等切题再回来、新图片响应触发 `urlResponseUpdated` 或页面 reload 才重试。
- **安卓**：已按同样语义实现——`ensureScore` 不再失败即删，失败的 `PreScore` 保留在 `scores` 中；用户翻到该题命中预评分直接显示错误，`awaitAndDisplay` 展示后删除（401 则清空全部）。停留当前题不重试，切题再回来/重载时才重新评分。
- **设计理由**：服务端调用 AI 本身已重试 3 次，失败通常是确定性错误（额度/鉴权/模型失败等），客户端立即重试收益低且可能多耗一次请求/延迟。

## 已对齐的核心行为（供排查时对照）

- 网络驱动预评分（`responseReceived → aiHook` ↔ 图片缓存成功/缓存命中 → `onSliceCached`）
- `logUrls` URL 过滤、`getBasePath` 分组、`matched.length >= count` 才合并
- `getGroupKey` 多页 `A.png/B.png` 归一、切片排序（OSS crop x/y → pathname）
- 去重（`scores`）、失败单项删除、401 清空、20 条上限
- 待消费 URL 队列（`pendingPreScoreUrls` ↔ `urlResponseMap`）：合并后消费、导航/登录重置清空
- 预评分结果不立即注入页面，`onImageChange` 命中后 `awaitAndDisplay` 展示（未命中走按需兜底）
- 失败结果保留到首次展示后删除（不立即客户端重试）；401 清空全部评分缓存
- 展示配置（字号/延迟/points）在结果展示前由页面 JS 经 Bridge 现读当前值
