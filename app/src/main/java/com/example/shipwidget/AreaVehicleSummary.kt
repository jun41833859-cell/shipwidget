package com.example.shipwidget

/**
 * 「明日计划」各区域的**车辆数量小计**。
 *
 * 只统计「数字 + 辆」（辆为该数量的后缀），其余单位（吨 / 个 / TEU / 台 / 班 / 航次 /
 * 纯数字无单位）一律不计入。
 *
 * 区域归属**复用** [NextDayPlanAreaResolver]（太仓 / 临港 / 外六），不重新发明判定规则。
 * 三种区域互斥且覆盖全部记录，因此 [all] == 太仓 + 临港 + 外六，不会重复计算。
 */
data class AreaVehicleSummary(
    val taicang: Int = 0,
    val lingang: Int = 0,
    val other: Int = 0
) {
    /** 整体小计（= 全部区域之和）。 */
    val all: Int get() = taicang + lingang + other

    /** 取指定区域的小计；[NextDayPlanArea.ALL] 返回整体。 */
    fun of(area: NextDayPlanArea): Int = when (area) {
        NextDayPlanArea.TAICANG -> taicang
        NextDayPlanArea.LINGANG -> lingang
        NextDayPlanArea.OTHER -> other
        NextDayPlanArea.ALL -> all
    }
}

/**
 * 车辆数量提取与按区域汇总。
 *
 * 数据来源就是已解析好的 [NextDayPlanResponse.plans]，**不重新请求服务器**。
 */
object AreaVehicleCounter {

    /**
     * 严格匹配「数字 + 辆」：数字必须紧邻（允许空白）在「辆」之前。
     *
     * 真实页面字段形如 `马自达,比亚迪/1036辆`、`马自达,名爵,特斯拉,大通/3716辆+200个`，
     * 因此：
     *  - `1036辆`        -> 1036
     *  - `3716辆+200个`  -> 3716（`200个` 是"个"，不计）
     *  - `0辆+621个`     -> 0
     *  - `80吨`          -> 不计（后缀不是"辆"）
     *  - `120`（无单位） -> 不计（后面没有"辆"）
     *
     * 同一字段若出现多个独立的「数字+辆」（如 `120辆+30辆`），逐个累加，不重复统计同一次出现。
     */
    private val VEHICLE_REGEX = Regex("(\\d[\\d,]*)\\s*辆")

    /** 从数量文本中提取以「辆」为后缀的数字之和；无可统计项返回 0。 */
    fun extractVehicles(text: String): Int {
        if (text.isBlank()) return 0
        var sum = 0
        VEHICLE_REGEX.findAll(text).forEach { m ->
            // 允许千分位逗号（如 1,036辆），统一去掉后再转数字
            sum += m.groupValues[1].replace(",", "").toIntOrNull() ?: 0
        }
        return sum
    }

    /**
     * 逐条记录提取「辆」数量，并按现有区域分类累加。
     * 记录顺序、原始数据均不做任何改动。
     */
    fun calculate(plans: List<NextDayPlan>): AreaVehicleSummary {
        var taicang = 0
        var lingang = 0
        var other = 0
        plans.forEach { plan ->
            val vehicles = extractVehicles(plan.cargo)
            if (vehicles == 0) return@forEach
            when (NextDayPlanAreaResolver.resolve(plan.berth)) {
                NextDayPlanArea.TAICANG -> taicang += vehicles
                NextDayPlanArea.LINGANG -> lingang += vehicles
                NextDayPlanArea.OTHER -> other += vehicles
                // resolve() 不会返回 ALL；为穷尽 when 而归入"外六"（与既有 areaBg 的 else 分支一致）
                NextDayPlanArea.ALL -> other += vehicles
            }
        }
        return AreaVehicleSummary(taicang = taicang, lingang = lingang, other = other)
    }
}
