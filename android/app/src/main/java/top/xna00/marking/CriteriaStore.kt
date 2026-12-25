package top.xna00.marking

/** 评分标准行（对齐扩展 ConfigItem）。points 支持小数（对齐 popup 分值 input type=number step=any）。
 * id 是本地稳定行标识（不序列化、不上云），供 UI 编辑态按行跟踪：增删行/换题型后
 * 每行的光标/文本仍落在正确行，不会因 index 位移而错位。 */
data class CriteriaItem(
    val position: String,
    val points: Double,
    val markingCriteria: String,
    val id: Long = newRowId(),
) {
    companion object {
        private val nextId = java.util.concurrent.atomic.AtomicLong(0)
        private fun newRowId(): Long = nextId.incrementAndGet()
    }
}

/**
 * 评分标准工具（对齐插件 storageKeys.CRITERIA_CONFIG）。
 * 配置不再本地持久化：以云端为准（登录 pull/push 云同步），未登录仅内存态。
 * 这里只保留默认值和 JSON 转换；状态由 DrawerPanel 内存成员持有。
 */
object CriteriaStore {

    /** 转评分 API 的 config 列表（DTO，对齐扩展 ConfigItem）。 */
    fun toItems(list: List<CriteriaItem>): List<ConfigItem> =
        list.map { ConfigItem(it.position, it.points, it.markingCriteria) }

    /** 解析云端/API 的 config 列表为行列表；损坏返回 null（调用方回退默认）。 */
    fun fromItems(items: List<ConfigItem>?): MutableList<CriteriaItem>? = try {
        items?.map { CriteriaItem(it.position, it.points, it.markingCriteria) }?.toMutableList()
    } catch (e: Exception) {
        null
    }

    /** 默认评分标准（对齐扩展 defaultSettings，也是当前 defaultConfig 的 5 项）。 */
    fun default(): MutableList<CriteriaItem> = mutableListOf(
        CriteriaItem("①左", 1.0, "500mL容量瓶(不写“500mL”0分，“容量瓶”写成“溶量瓶”0分)"),
        CriteriaItem("①右", 2.0, "13.6"),
        CriteriaItem("②", 1.0, "25"),
        CriteriaItem("③", 2.0, "将浓硫酸沿烧杯内壁缓慢注入水中(给分点一),并用玻璃棒不断搅拌(给分点二)"),
        CriteriaItem("④", 2.0, "C"),
    )
}
