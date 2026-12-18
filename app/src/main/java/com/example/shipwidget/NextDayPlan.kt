package com.example.shipwidget

import org.jsoup.Jsoup

/**
 * 「下昼夜计划」顶部汇总。
 *
 * 保留服务器**原始字符串**（如 `2847+0` / `24589+1625` / `27436+1625`），
 * 不擅自换算、不自行计算（否则与网页显示不一致）。
 */
data class NextDayPlanSummary(
    /** 如 "2026-10-11 22:00 至 2026-10-12 22:00" */
    val timeRange: String = "",
    /** 卸，原始串，如 "2847+0" */
    val unload: String = "",
    /** 装，原始串，如 "24589+1625" */
    val load: String = "",
    /** 总计，原始串，如 "27436+1625" */
    val total: String = ""
)

/**
 * 一条「下昼夜计划」记录，与网页字段一一对应：
 *
 * | 字段            | 网页          |
 * |-----------------|---------------|
 * | [berth]         | 泊位          |
 * | [berthNo]       | 泊位序号      |
 * | [shipName]      | 船名          |
 * | [arrivalTime]   | 计划靠泊      |
 * | [departureTime] | 计划离泊      |
 * | [voyage]        | 航次          |
 * | [cargo]         | 品名/数量     |
 * | [startTime]     | 计划开工      |
 * | [endTime]       | 计划完工      |
 * | [vvyId]         | 服务器 vvyid  |
 *
 * 时间是完整 `yyyy-MM-dd HH:mm`（跨午夜不会丢日期）；显示时才由 UI 层按空间简化。
 */
data class NextDayPlan(
    val berth: String = "",
    val berthNo: String = "",
    val shipName: String = "",
    val arrivalTime: String = "",
    val departureTime: String = "",
    /** 航次原文，含装/卸标记，如 "0012A(装)" */
    val voyage: String = "",
    val cargo: String = "",
    val startTime: String = "",
    val endTime: String = "",
    val vvyId: String = "",
    /**
     * 由航次括号推导（"装"/"卸"/""）。
     * 仅用于 UI 着色，不属于网页独立字段，解析失败留空即可。
     */
    val opType: String = ""
)

/**
 * 「下昼夜计划」页面响应（对应规格里的 DayPlanResponse）。
 *
 * 来源：GET /DayPlan/Next（HTML，非 JSON）。
 * 这是「明日计划」标签的**唯一**数据模型 —— 不经过 ShipApiResponse。
 */
data class NextDayPlanResponse(
    val summary: NextDayPlanSummary? = null,
    val plans: List<NextDayPlan> = emptyList()
)

object NextDayPlanParser {

    private const val LOGIN_HINT_1 = "请先注册"
    private const val LOGIN_HINT_2 = "您不是注册用户"

    /** 会话失效判断（页面被重定向到注册/登录提示页）。 */
    fun isLoginExpired(html: String): Boolean =
        html.contains(LOGIN_HINT_1) || html.contains(LOGIN_HINT_2)

    /**
     * 使用 Jsoup 解析 `/DayPlan/Next` 页面（不使用正则暴力解析整页）。
     *
     * 规则：
     *  - 泊位名/序号/船名：为空则**继承**最近一次出现的值（同船后续作业行、同泊位后续记录）；
     *  - 严格保持服务器返回顺序，不去重、不按港区分组、不按船名/时间排序；
     *  - 任何字段解析失败都退化为空串，绝不抛异常。
     */
    fun parse(html: String): NextDayPlanResponse {
        val doc = Jsoup.parse(html)

        // ---------- 1. 顶部汇总 ----------
        val summaryText = doc.select("div[style*=\"text-align: center\"]")
            .firstOrNull()?.text()?.trim()
            ?: doc.body().text()
        val summary = parseSummary(summaryText)

        // ---------- 2. 逐条计划（保持网页原始顺序） ----------
        val plans = mutableListOf<NextDayPlan>()
        var lastBerth = ""
        var lastBerthNo = ""
        var lastShipName = ""

        doc.select("div.interval_background").forEach { block ->
            val wrapper = block.parent()

            // 泊位 / 序号：同级 .blue_background 里的 .l / .r；为空则继承
            val berthText = wrapper
                ?.selectFirst("div.blue_background div.l.tool_background")
                ?.text()?.trim().orEmpty()
            if (berthText.isNotEmpty()) lastBerth = berthText

            val berthNoText = wrapper
                ?.selectFirst("div.blue_background div.r.tool_background")
                ?.text()?.trim().orEmpty()
            if (berthNoText.isNotEmpty()) lastBerthNo = berthNoText

            // 逐行解析 `key: value`
            val kv = LinkedHashMap<String, String>()
            block.select("p").forEach { p ->
                val line = p.text().trim()
                if (line.isEmpty()) return@forEach
                val idx = line.indexOfFirst { it == ':' || it == '：' }
                if (idx > 0) {
                    val k = line.substring(0, idx).trim()
                    val v = line.substring(idx + 1).trim()
                    if (k.isNotEmpty()) kv[k] = v
                }
            }
            if (kv.isEmpty()) return@forEach

            // 船名：为空时继承上一个（同一船的第二作业行，网页不重复给出船名）
            kv["船名"]?.takeIf { it.isNotBlank() }?.let { lastShipName = it }
            val shipName = lastShipName
            if (shipName.isBlank()) return@forEach

            val voyageRaw = kv["航次"].orEmpty()
            val opType = when {
                voyageRaw.contains("(装)") || voyageRaw.contains("（装）") -> "装"
                voyageRaw.contains("(卸)") || voyageRaw.contains("（卸）") -> "卸"
                else -> ""
            }

            val cargo = kv.entries
                .firstOrNull { it.key.startsWith("品名") || it.key.startsWith("货物") }
                ?.value.orEmpty()

            // vvyid：取自"关注"按钮属性；仅留档，不作为记录主键
            val vvyId = block.selectFirst("input[vvyid]")?.attr("vvyid").orEmpty()

            plans.add(
                NextDayPlan(
                    berth = lastBerth,
                    berthNo = lastBerthNo,
                    shipName = shipName,
                    arrivalTime = kv["计划靠泊"].orEmpty(),
                    departureTime = kv["计划离泊"].orEmpty(),
                    voyage = voyageRaw,
                    cargo = cargo,
                    startTime = kv["计划开工"].orEmpty(),
                    endTime = kv["计划完工"].orEmpty(),
                    vvyId = vvyId,
                    opType = opType
                )
            )
        }

        return NextDayPlanResponse(summary = summary, plans = plans)
    }

    /** 汇总行解析：时间区间 + 卸/装/总计（保留原始串，不换算）。 */
    private val RANGE_REGEX =
        Regex("(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2})\\s*至\\s*(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2})")
    private val UNLOAD_REGEX = Regex("卸[:：]\\s*([0-9]+(?:\\s*\\+\\s*[0-9]+)?)")
    private val LOAD_REGEX = Regex("装[:：]\\s*([0-9]+(?:\\s*\\+\\s*[0-9]+)?)")
    private val TOTAL_REGEX = Regex("总计[:：]\\s*([0-9]+(?:\\s*\\+\\s*[0-9]+)?)")

    private fun parseSummary(text: String): NextDayPlanSummary? {
        if (text.isBlank()) return null
        val m = RANGE_REGEX.find(text)
        val timeRange = if (m != null) "${m.groupValues[1]} 至 ${m.groupValues[2]}" else ""

        val unload = rawAmount(text, UNLOAD_REGEX)
        val load = rawAmount(text, LOAD_REGEX)
        val total = rawAmount(text, TOTAL_REGEX)

        if (timeRange.isBlank() && unload.isBlank() && load.isBlank() && total.isBlank()) return null
        return NextDayPlanSummary(timeRange = timeRange, unload = unload, load = load, total = total)
    }

    private fun rawAmount(text: String, regex: Regex): String =
        regex.find(text)?.groupValues?.get(1)?.replace(" ", "").orEmpty()}
