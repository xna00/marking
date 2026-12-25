const CONFIRM_MARK_MARKER = "$$confirmMark$$"
export const CONFIRM_MARK_MARKER_BASE64 = btoa(CONFIRM_MARK_MARKER)

type RecordIds = { markRecordId: number, time: string }[]
export type confirmMarkData = {
    recordIds: RecordIds
}

export type ConfigItem = {
  position: string;
  points: number;
  markingCriteria: string;
};

/** 云同步 5 键整包（服务端按不透明 JSON 存取；字段允许缺省以兼容局部拉取/旧数据）。 */
export type SyncPayload = {
  aiModel_v4?: string;
  criteriaConfig?: ConfigItem[];
  aiDelay?: [number, number];
  aiResultFontSize?: number;
  questionType?: string;
};