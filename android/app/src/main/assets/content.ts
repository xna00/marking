/*
 * 改卷仙人页面内容脚本（对齐 extension/content.ts）：
 * - 每 500ms 轮询当前题图片 src，变化时清浮层并通过 markingAndroid.onImageChange 通知 native
 *   评分（native 完成后经 showResult/showError 注入；展示前经 markingAndroid.getDisplayConfig
 *   读取当前字号/延迟/points，延迟展示后 markHandled 恢复轮询，对齐 content.ts await）
 * - 平台适配与 extension 一致：wylkyj / bsedu / 默认测试页
 * - 结果卡片可拖动（位置存 localStorage div_positions）、字号工具栏（10~30，经 onFontSizeChange
 *   同步回 native 配置并云同步）、键盘 ↑/↓/空格/回车 调分/提交
 */

interface AIResultItem {
  text: string;
  score: number;
  reason: string;
}

interface DisplayConfig {
  fontSize: number;
  delayMin: number;
  delayMax: number;
  points: number[];
}

interface MarkingAndroidBridge {
  onImageChange?: (src: string, count: number) => void;
  onFontSizeChange?: (size: number) => void;
  getDisplayConfig?: () => string;
}

interface MarkingApi {
  showResult: (result: AIResultItem[]) => void;
  showError: (msg: string) => void;
  clearOverlay: () => void;
  markHandled: () => void;
}

interface Window {
  __markingInjected?: boolean;
  __marking?: MarkingApi;
  markingAndroid?: MarkingAndroidBridge;
}

interface PageHandlers {
  submit: () => void;
  getImageSrc: () => string | null;
  getImageCount: () => number;
  setTotalScore: (score: number) => void;
}

interface StoredPosition {
  left: number;
  top: number;
}

type StoredPositions = Record<string, StoredPosition>;

(function () {
  if (window.__markingInjected) return;
  window.__markingInjected = true;

  const isRecord = (value: unknown): value is Record<string, unknown> =>
    typeof value === "object" && value !== null;

  const isNumberArray = (value: unknown): value is number[] =>
    Array.isArray(value) && value.every((item: unknown) => typeof item === "number");

  let isWy = location.hostname.indexOf("wylkyj.com") >= 0;
  let isBsedu = location.hostname.indexOf("bsedu.com") >= 0;
  // 测试页显式标注 data-marking-handler="wy"/"bsedu" 时模拟对应平台（测试 DOM 注入用）
  const forced = document.documentElement.getAttribute("data-marking-handler");
  if (forced === "wy") isWy = true;
  if (forced === "bsedu") isBsedu = true;

  const overlay = document.createElement("div");
  overlay.style.position = "absolute";
  overlay.style.top = "0";
  overlay.style.left = "0";
  overlay.style.zIndex = "9999";
  document.body.appendChild(overlay);

  const testPageHandlers: PageHandlers = {
    submit: function () {
      document.dispatchEvent(new CustomEvent("customSubmit"));
    },
    getImageSrc: function () {
      const img = document.querySelector<HTMLImageElement>(".imgSection.clear>img");
      return img ? img.src : null;
    },
    getImageCount: function () {
      return 1;
    },
    setTotalScore: function (score: number) {},
  };

  const wyPageHandlers: PageHandlers = {
    submit: function () {
      overlay.innerHTML = "";
    },
    getImageSrc: function () {
      const el = document.querySelector<HTMLImageElement>(".imgSection.clear>img");
      return el ? el.src : null;
    },
    getImageCount: function () {
      return document.querySelectorAll(".outBox:not(.hideBox) .imgSection>img").length;
    },
    setTotalScore: function (score: number) {
      const inputOne = document.getElementById("inputOne");
      if (inputOne instanceof HTMLInputElement) {
        inputOne.value = score.toString();
        inputOne.dispatchEvent(new Event("input", { bubbles: true }));
      }
    },
  };

  const bseduPageHandlers: PageHandlers = {
    submit: function () {
      overlay.innerHTML = "";
      const btn = document.querySelector<HTMLElement>(".submitbuttonWidth");
      if (btn) btn.click();
    },
    getImageSrc: function () {
      const img = document.querySelector<HTMLImageElement>(".divimage img");
      return img ? img.currentSrc || img.src : null;
    },
    getImageCount: function () {
      return Math.max(1, document.querySelectorAll(".divimage img").length);
    },
    setTotalScore: function (score: number) {
      const applyScore = (): void => {
        const input = document.querySelector<HTMLInputElement>('input[placeholder="打分框"]');
        if (input) {
          input.value = score.toString();
          input.dispatchEvent(new Event("input", { bubbles: true }));
        }
      };
      const input = document.querySelector<HTMLInputElement>('input[placeholder="打分框"]');
      const sw = document.querySelector<HTMLElement>(".rightnavMenu .el-switch");
      // 自动提交打开时打分框只读，先关闭自动提交开关（等待 Vue 重新渲染后再写入）
      if (input && input.disabled && sw && sw.classList.contains("is-checked")) {
        sw.click();
        setTimeout(applyScore, 200);
      } else {
        applyScore();
      }
    },
  };

  const handlers = isWy ? wyPageHandlers : isBsedu ? bseduPageHandlers : testPageHandlers;
  const submit = handlers.submit;
  const getImageSrc = handlers.getImageSrc;
  const setTotalScore = handlers.setTotalScore;
  const getImageCount = handlers.getImageCount;

  let isDragging = false;
  let currentElement: HTMLElement | null = null;
  let startX = 0;
  let startY = 0;
  let initialX = 0;
  let initialY = 0;

  const POSITION_STORAGE_KEY = "div_positions";
  const TOTAL_SCORE_KEY = "total_score";

  const getStoredPositions = (): StoredPositions => {
    try {
      const data = localStorage.getItem(POSITION_STORAGE_KEY);
      if (!data) return {};
      const parsed: unknown = JSON.parse(data);
      if (!isRecord(parsed)) return {};
      const result: StoredPositions = {};
      for (const key of Object.keys(parsed)) {
        const entry: unknown = parsed[key];
        if (isRecord(entry) && typeof entry.left === "number" && typeof entry.top === "number") {
          result[key] = { left: entry.left, top: entry.top };
        }
      }
      return result;
    } catch (e) {
      console.error("[content] Error loading stored positions:", e);
      return {};
    }
  };

  const savePosition = (id: string, left: number, top: number): void => {
    try {
      const positions = getStoredPositions();
      positions[id] = { left: left, top: top };
      localStorage.setItem(POSITION_STORAGE_KEY, JSON.stringify(positions));
    } catch (e) {
      console.error("[content] Error saving position:", e);
    }
  };

  let totalScore = 0;
  const calculateTotalScore = (res: AIResultItem[]): number => {
    return res.reduce(function (sum, r) {
      return sum + (Number(r.score) || 0);
    }, 0);
  };
  const saveTotalScore = (score: number): void => {
    try {
      localStorage.setItem(TOTAL_SCORE_KEY, score.toString());
    } catch (e) {
      console.error("[content] Error saving total score:", e);
    }
  };

  const setupKeyboardListeners = (): void => {
    document.addEventListener("keydown", function (e: KeyboardEvent) {
      switch (e.key) {
        case "ArrowUp":
          e.preventDefault();
          totalScore++;
          setTotalScore(totalScore);
          saveTotalScore(totalScore);
          break;
        case "ArrowDown":
          e.preventDefault();
          totalScore = Math.max(0, totalScore - 1);
          setTotalScore(totalScore);
          saveTotalScore(totalScore);
          break;
        case " ":
          e.preventDefault();
          totalScore = 0;
          setTotalScore(totalScore);
          saveTotalScore(totalScore);
          break;
        case "Enter":
          e.preventDefault();
          submit();
          break;
      }
    });
  };
  setupKeyboardListeners();

  const makeDraggable = (element: HTMLElement, id: string): void => {
    element.style.cursor = "move";
    element.style.userSelect = "none";
    element.style.touchAction = "none";

    const positions = getStoredPositions();
    const saved = positions[id];
    if (saved) {
      element.style.left = saved.left + "px";
      element.style.top = saved.top + "px";
    }

    element.addEventListener("pointerdown", function (e: PointerEvent) {
      const target = e.target;
      if (target instanceof Element && target.closest("button")) return;
      isDragging = true;
      currentElement = element;
      startX = e.clientX;
      startY = e.clientY;
      initialX = parseInt(element.style.left || "0", 10);
      initialY = parseInt(element.style.top || "0", 10);
      e.preventDefault();
    });

    element.id = id;
  };

  document.addEventListener("pointermove", function (e: PointerEvent) {
    if (!isDragging || !currentElement) return;
    const dx = e.clientX - startX;
    const dy = e.clientY - startY;
    currentElement.style.left = initialX + dx + "px";
    currentElement.style.top = initialY + dy + "px";
  });

  document.addEventListener("pointerup", function () {
    if (isDragging && currentElement && currentElement.id) {
      const left = parseInt(currentElement.style.left || "0", 10);
      const top = parseInt(currentElement.style.top || "0", 10);
      savePosition(currentElement.id, left, top);
    }
    isDragging = false;
    currentElement = null;
  });

  let scores: number[] = [];
  let resultFontSize = 14;
  let handling = false;

  const markHandled = (): void => {
    handling = false;
  };

  const adjustFontSize = (delta: number): void => {
    resultFontSize = Math.max(10, Math.min(30, resultFontSize + delta));
    const display = document.getElementById("font-size-display");
    if (display) display.textContent = "" + resultFontSize;
    const items = overlay.querySelectorAll<HTMLElement>(".ai-result-item");
    for (let i = 0; i < items.length; i++) {
      const item = items[i];
      if (item) item.style.fontSize = resultFontSize + "px";
    }
    const bridge = window.markingAndroid;
    if (bridge && bridge.onFontSizeChange) {
      bridge.onFontSizeChange(resultFontSize);
    }
  };

  let showErrorTimer: number | undefined = undefined;

  const clearOverlay = (): void => {
    clearTimeout(showErrorTimer);
    overlay.innerHTML = "";
  };

  // 展示前读取当前展示配置（对齐扩展 content.ts 展示时读 storage：字号/延迟/评分标准 points）
  const readDisplayConfig = (): DisplayConfig => {
    const fallback: DisplayConfig = { fontSize: 14, delayMin: 0, delayMax: 0, points: [] };
    try {
      const bridge = window.markingAndroid;
      if (bridge && bridge.getDisplayConfig) {
        const raw = bridge.getDisplayConfig();
        if (!raw) return fallback;
        const cfg: unknown = JSON.parse(raw);
        if (!isRecord(cfg)) return fallback;
        const rawPoints = cfg.points;
        return {
          fontSize: typeof cfg.fontSize === "number" ? cfg.fontSize : 14,
          delayMin: typeof cfg.delayMin === "number" ? cfg.delayMin : 0,
          delayMax: typeof cfg.delayMax === "number" ? cfg.delayMax : 0,
          points: isNumberArray(rawPoints) ? rawPoints : [],
        };
      }
    } catch (e) {
      console.error("[content] read display config error:", e);
    }
    return fallback;
  };

  const showError = (msg: string): void => {
    clearTimeout(showErrorTimer);
    // 对齐扩展：错误字号用当前 resultFontSize（最近一次展示的字号，初始 14）
    const errFontSize = resultFontSize;
    showErrorTimer = setTimeout(function () {
      overlay.innerHTML = "";
      const div = document.createElement("div");
      div.style.cssText =
        "color:red;font-size:" + errFontSize + "px;padding:10px 20px;position:fixed;" +
        "top:30vh;left:50%;transform:translateX(-50%);background:#fff;" +
        "border:1px solid #ccc;border-radius:4px;z-index:10000;text-align:center";
      div.textContent = "AI 评分失败：" + msg;
      overlay.appendChild(div);
    }, 1000);
    markHandled();
  };

  const showAiResult = (result: AIResultItem[], points: number[], fontSize: number): void => {
    try {
      clearTimeout(showErrorTimer);
      overlay.innerHTML = "";
      scores = points || [];
      resultFontSize = fontSize || 14;
      totalScore = calculateTotalScore(result);
      setTotalScore(totalScore);

      result.forEach(function (r, index) {
        const div = document.createElement("div");
        div.style.position = "fixed";
        div.style.left = 50 + index * 20 + "px";
        div.style.top = 150 + index * 40 + "px";
        div.innerText = r.text + "(" + r.score + "分," + r.reason + ")";
        div.style.padding = "5px 10px";
        div.style.border = "1px solid #ccc";
        div.style.borderRadius = "4px";
        div.style.fontSize = resultFontSize + "px";
        // 简答题可能是分点作答（提示词要求每点一行），保留 \n 才会真的换行显示
        div.style.whiteSpace = "pre-wrap";
        div.className = "ai-result-item";
        let color = "";
        if (r.score === 0) {
          color = "red";
        } else if (!scores[index] || r.score === scores[index]) {
          color = "green";
        } else {
          color = "blue";
        }
        div.style.color = color;
        overlay.appendChild(div);
        makeDraggable(div, "result-div-" + index);
      });

      const toolbar = document.createElement("div");
      toolbar.style.cssText =
        "position:fixed;z-index:10001;display:flex;align-items:center;gap:8px;" +
        "padding:6px 12px;background:#fff;border:1px solid #ccc;border-radius:4px;font-size:14px";
      toolbar.innerHTML =
        '字号 <button id="font-size-dec" style="cursor:pointer;width:24px;height:24px;border:1px solid #999;border-radius:2px;background:#fff;font-size:16px;line-height:1">−</button> ' +
        '<span id="font-size-display" style="min-width:20px;text-align:center">' +
        resultFontSize +
        '</span> <button id="font-size-inc" style="cursor:pointer;width:24px;height:24px;border:1px solid #999;border-radius:2px;background:#fff;font-size:16px;line-height:1">+</button>';
      overlay.appendChild(toolbar);
      toolbar.style.left = window.innerWidth - toolbar.offsetWidth - 15 + "px";
      // 安卓 WebView 全屏在透明状态栏下且右上角有原生抽屉按钮：默认下移避开顶栏/按钮
      toolbar.style.top = "80px";
      makeDraggable(toolbar, "font-size-toolbar");
      const buttons = [document.getElementById("font-size-dec"), document.getElementById("font-size-inc")];
      buttons.forEach(function (btn) {
        if (!btn) return;
        btn.addEventListener("pointerdown", function (e: PointerEvent) {
          e.stopPropagation();
        });
        btn.addEventListener("click", function () {
          adjustFontSize(btn.id === "font-size-inc" ? 1 : -1);
        });
      });
    } catch (e) {
      console.error("[content]", e);
    }
  };

  // native 注入结果：展示前读配置（points/字号/延迟）→ 随机延迟 → 显示 → markHandled 恢复轮询
  const showResult = (result: AIResultItem[]): void => {
    try {
      const cfg = readDisplayConfig();
      const fontSize = cfg.fontSize;
      const points = cfg.points;
      resultFontSize = fontSize;
      scores = points;
      const min = cfg.delayMin;
      const max = cfg.delayMax;
      let waitSeconds = Math.random() * (max - min) + min;
      if (!(waitSeconds > 0)) waitSeconds = 0;
      setTimeout(function () {
        try {
          showAiResult(result, points, fontSize);
        } catch (e) {
          console.error("[content]", e);
        } finally {
          markHandled();
        }
      }, waitSeconds * 1000);
    } catch (e) {
      console.error("[content]", e);
      markHandled();
    }
  };

  window.__marking = {
    showResult: showResult,
    showError: showError,
    clearOverlay: clearOverlay,
    markHandled: markHandled,
  };

  let previousSrc = "";
  const poll = (): void => {
    if (!handling) {
      try {
        const currentSrc = getImageSrc();
        if (currentSrc && currentSrc !== previousSrc) {
          previousSrc = currentSrc;
          handling = true;
          clearOverlay();
          const bridge = window.markingAndroid;
          if (bridge && bridge.onImageChange) {
            bridge.onImageChange(currentSrc, getImageCount());
          } else {
            handling = false;
          }
        }
      } catch (e) {
        console.error("[content] poll error:", e);
      }
    }
    setTimeout(poll, 500);
  };
  poll();
})();
