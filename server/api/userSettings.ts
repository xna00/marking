import { getUserSetting, upsertUserSetting } from "../db.ts";
import { getCurrentUser } from "./auth.ts";
import { logger } from "../logger.ts";
import type { SyncPayload } from "@marking/shared";

// 用户设置的云同步：整包 JSON 形状由 shared SyncPayload 定义，服务端只负责按用户存/取。
// updatedAt 用服务器时间，避免客户端时钟偏差。
export async function getSettings(): Promise<{ data: SyncPayload | null; updatedAt: string | null }> {
  const user = await getCurrentUser();
  const row = getUserSetting(user.externalUserId);
  return { data: row ? JSON.parse(row.data) : null, updatedAt: row?.updatedAt ?? null };
}

export async function saveSettings(body: { data: SyncPayload }): Promise<{ updatedAt: string }> {
  const user = await getCurrentUser();
  // 诊断：完整打印推送内容，便于直接核对扩展同步键（含评分标准全表），
  // 定位「markImage 用默认」类问题，无需再查 DB。data 无敏感信息（仅模型/标准/延迟/题型）。
  logger.logWithId("saveSettings:", "user=" + user.externalUserId, JSON.stringify(body.data ?? null));
  const updatedAt = new Date().toISOString();
  upsertUserSetting(user.externalUserId, JSON.stringify(body.data), updatedAt);
  return { updatedAt };
}
