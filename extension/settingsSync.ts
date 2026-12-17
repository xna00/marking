import { api } from "./api.js";
import { storageKeys } from "./constants.js";
import { chromeStorageLocalGet, chromeStorageLocalSet } from "./storage.js";
import type { ConfigItem, ModelName, QuestionType } from "./models.js";

// 云同步的键：用户设置（跨设备/跨启动）。AUTH_TOKEN（身份）与 IMAGE_SRC（瞬时）
// 不同步；改卷细则/模型/延迟/结果字号/题型是核心偏好。
export const SYNC_KEYS = [
  storageKeys.AI_MODEL,
  storageKeys.CRITERIA_CONFIG,
  storageKeys.AI_DELAY,
  storageKeys.AI_RESULT_FONT_SIZE,
  storageKeys.QUESTION_TYPE,
] as const;

type SyncPayload = {
  [storageKeys.AI_MODEL]: ModelName;
  [storageKeys.CRITERIA_CONFIG]: ConfigItem[];
  [storageKeys.AI_DELAY]: [number, number];
  [storageKeys.AI_RESULT_FONT_SIZE]: number;
  [storageKeys.QUESTION_TYPE]: QuestionType;
};

// pull 写本地期间置位，避免 onChanged 把刚拉下来的数据当成本地改动再推回去。
let applying = false;
let pushTimer: ReturnType<typeof setTimeout> | undefined;

export async function pullSettings(): Promise<void> {
  try {
    const res = await api.userSettings.getSettings();
    // 服务器存的是扩展同步键整包（不透明 JSON，形状由本文件定义）
    const synced = res.data as SyncPayload | null;
    if (synced == null) {
      // 首次同步：服务器无记录，采纳本地为准
      await pushSettingsNow();
      return;
    }
    applying = true;
    try {
      await chromeStorageLocalSet({
        [storageKeys.AI_MODEL]: synced[storageKeys.AI_MODEL],
        [storageKeys.CRITERIA_CONFIG]: synced[storageKeys.CRITERIA_CONFIG],
        [storageKeys.AI_DELAY]: synced[storageKeys.AI_DELAY],
        [storageKeys.AI_RESULT_FONT_SIZE]: synced[storageKeys.AI_RESULT_FONT_SIZE],
        [storageKeys.QUESTION_TYPE]: synced[storageKeys.QUESTION_TYPE],
      });
    } finally {
      applying = false;
    }
  } catch (e) {
    console.error("[settingsSync] pull failed:", e);
  }
}

// 推送串行化：同一时刻只允许一个 saveSettings 在途。慢网下防抖只延迟请求开始、
// 不串行在途请求，「先发后到」会让旧状态覆盖云端新状态。串行 + 在途期间有新编辑
// （dirty）就补推一轮，且每轮现读本地，保证最终落云端的必然是最新状态。
let pushing = false;
let dirty = false;

async function readPayload(): Promise<Partial<SyncPayload>> {
  // 传可变数组副本：storage.ts 的 KT 类型要求可变数组，readonly SYNC_KEYS 不满足
  const local = await chromeStorageLocalGet([...SYNC_KEYS]);
  return {
    [storageKeys.AI_MODEL]: local[storageKeys.AI_MODEL],
    [storageKeys.CRITERIA_CONFIG]: local[storageKeys.CRITERIA_CONFIG],
    [storageKeys.AI_DELAY]: local[storageKeys.AI_DELAY],
    [storageKeys.AI_RESULT_FONT_SIZE]: local[storageKeys.AI_RESULT_FONT_SIZE],
    [storageKeys.QUESTION_TYPE]: local[storageKeys.QUESTION_TYPE],
  };
}

async function pushSettingsNow(): Promise<void> {
  if (pushing) {
    // 已有在途：标记待补推，等它完成后由循环再推一轮最新状态。
    dirty = true;
    return;
  }
  pushing = true;
  try {
    do {
      dirty = false;
      await api.userSettings.saveSettings({ data: await readPayload() });
    } while (dirty);
  } finally {
    pushing = false;
  }
}

export function setupSettingsSync(): void {
  chrome.storage.onChanged.addListener((changes, area) => {
    if (area !== "local") return;
    // 登录成功 → 拉取云端配置（launcher 每次启动清空 profile，登录即恢复）
    if (storageKeys.AUTH_TOKEN in changes && changes[storageKeys.AUTH_TOKEN].newValue) {
      pullSettings();
      return;
    }
    if (applying) return;
    // 同步键被本地写入（用户编辑）→ debounce 推云端
    if (SYNC_KEYS.some((key) => key in changes)) {
      if (pushTimer) clearTimeout(pushTimer);
      pushTimer = setTimeout(() => {
        pushSettingsNow().catch((e) => console.error("[settingsSync] push failed:", e));
      }, 3000);
    }
  });
}

// SW 被回收前若还有未推的改动（防抖中），立即补推一次，避免防抖调长后
// 最后一次编辑赶不上登录拉取（登录时 pullSettings 会用云端覆盖本地）。
// 注意 onSuspend 无法可靠 await，这里只能尽力发起；本地存储本就是即时写，
// 即使没推成，本地不丢，最多云端旧一点，下次编辑/登录会再同步。
chrome.runtime.onSuspend.addListener(() => {
  if (pushTimer) clearTimeout(pushTimer);
  pushSettingsNow().catch((e) => console.error("[settingsSync] onSuspend push failed:", e));
});
