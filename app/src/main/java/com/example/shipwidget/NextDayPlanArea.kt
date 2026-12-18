package com.example.shipwidget

/**
 * 「明日计划」列表的区域分类 —— **仅用于 UI 过滤与着色**。
 *
 * 不参与数据获取、不改动服务器原始顺序，也不改变 [NextDayPlanResponse.plans] 本身。
 */
enum class NextDayPlanArea(val key: String, val label: String) {
    /** 默认：显示全部计划（与加入区域筛选之前的行为一致） */
    ALL("ALL", "全部"),
    TAICANG("TAICANG", "太仓"),
    LINGANG("LINGANG", "临港"),
    /**
     * 泊位名不含"太仓/临港"字样的（如 二/三/四泊位）归入外六。
     *
     * 注意：[key] 仍为 "OTHER"（已持久化在 `next_day_area_$id`，改 key 会让用户
     * 已保存的筛选失效），只调整展示用 [label]。
     */
    OTHER("OTHER", "外六");

    companion object {
        fun fromKey(key: String?): NextDayPlanArea =
            values().firstOrNull { it.key == key } ?: ALL
    }
}

/**
 * 区域判定：只依据解析出来的泊位名 [NextDayPlan.berth]。
 *
 * 规则与解析阶段"泊位为空则继承上一块"的结果天然一致，因此同一条记录
 * 在解析与着色两处看到的泊位始终相同。
 */
object NextDayPlanAreaResolver {

    // 名称里不带"太仓"二字、但属于太仓港区的泊位关键字
    private val TAICANG_ALIASES = listOf("北三期")

    // 名称里不带"临港"二字、但属于临港港区的泊位关键字（如有再补）
    private val LINGANG_ALIASES = emptyList<String>()

    fun resolve(berth: String): NextDayPlanArea = when {
        berth.contains("太仓") || TAICANG_ALIASES.any { berth.contains(it) } ->
            NextDayPlanArea.TAICANG
        berth.contains("临港") || LINGANG_ALIASES.any { berth.contains(it) } ->
            NextDayPlanArea.LINGANG
        else -> NextDayPlanArea.OTHER
    }
}
