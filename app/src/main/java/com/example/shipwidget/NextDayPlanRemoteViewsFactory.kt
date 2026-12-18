package com.example.shipwidget

import android.content.Context
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService

/**
 * 「明日计划」列表数据源 —— 直接消费 [NextDayPlanResponse]。
 *
 * 颜色规则：文字色用成对颜色（浅 + 深，API 34+ 由桌面按当前主题选择）；
 * 背景只用 drawable 资源（颜色在 values / values-night），不再 setBackgroundColor。
 */
class NextDayPlanRemoteViewsFactory(
    private val context: Context,
    @Suppress("unused") private val widgetId: Int
) : RemoteViewsService.RemoteViewsFactory {

    private sealed class Item {
        data class Summary(val summary: NextDayPlanSummary) : Item()
        data class AreaHeader(val area: NextDayPlanArea) : Item()
        data class Plan(val plan: NextDayPlan, val area: NextDayPlanArea) : Item()
    }

    /** 一次 onDataSetChanged 预解析好的颜色快照（成对颜色） */
    private data class Palette(
        val night: Boolean,   // 仅用于 API 31–33 的兜底
        val textPrimary: TC,
        val textSecondary: TC,
        val opLoad: TC,
        val opUnload: TC,
        val planEtaText: TC,
        val planEtdText: TC,
        val areaTagTaicangText: TC,
        val areaTagLingangText: TC,
        val areaTagOtherText: TC
    )

    private data class Snapshot(
        val items: List<Item> = emptyList(),
        val vehicleSummary: AreaVehicleSummary = AreaVehicleSummary(),
        val showVehicleTotal: Boolean = false,
        val palette: Palette? = null
    )

    @Volatile
    private var snapshot = Snapshot()

    // drawable 资源 id 在 Light / Dark 里相同（颜色由 values-night 决定），任取一份即可
    private val drawableTheme: ITheme = WidgetTheme.Light

    override fun onCreate() {}

    override fun onDataSetChanged() {
        val built = ArrayList<Item>()
        var summary = AreaVehicleSummary()
        var showTotal = false
        val palette = buildPalette()
        try {
            val response = PrefManager.getNextDayPlanResponse(context) ?: return

            val selected = NextDayPlanArea.fromKey(PrefManager.getNextDayArea(context, widgetId))
            val visiblePlans = if (selected == NextDayPlanArea.ALL) {
                response.plans
            } else {
                response.plans.filter { NextDayPlanAreaResolver.resolve(it.berth) == selected }
            }

            if (visiblePlans.isEmpty()) return

            summary = AreaVehicleCounter.calculate(response.plans)
            showTotal = selected == NextDayPlanArea.ALL

            response.summary?.let { built.add(Item.Summary(it)) }

            var lastArea: NextDayPlanArea? = null
            visiblePlans.forEach { plan ->
                val area = NextDayPlanAreaResolver.resolve(plan.berth)
                if (area != lastArea) {
                    built.add(Item.AreaHeader(area))
                    lastArea = area
                }
                built.add(Item.Plan(plan, area))
            }
        } finally {
            snapshot = Snapshot(
                items = built,
                vehicleSummary = summary,
                showVehicleTotal = showTotal,
                palette = palette
            )
        }
    }

    private fun buildPalette(): Palette = Palette(
        night = ThemeUtils.isDarkMode(context),
        textPrimary = tc { it.TEXT_PRIMARY },
        textSecondary = tc { it.TEXT_SECONDARY },
        opLoad = tc { it.OP_LOAD },
        opUnload = tc { it.OP_UNLOAD },
        planEtaText = tc { it.PLAN_ETA_TEXT },
        planEtdText = tc { it.PLAN_ETD_TEXT },
        areaTagTaicangText = tc { it.AREA_TAG_TAICANG_TEXT },
        areaTagLingangText = tc { it.AREA_TAG_LINGANG_TEXT },
        areaTagOtherText = tc { it.AREA_TAG_OTHER_TEXT }
    )

    override fun onDestroy() {
        snapshot = Snapshot()
    }

    override fun getCount(): Int = snapshot.items.size

    override fun getViewAt(position: Int): RemoteViews {
        val current = snapshot
        val p = current.palette
        if (p == null || position < 0 || position >= current.items.size) {
            return RemoteViews(context.packageName, R.layout.widget_row_empty)
        }
        return when (val item = current.items[position]) {
            is Item.Summary -> buildSummary(item.summary, current, p)
            is Item.AreaHeader -> buildAreaHeader(item.area, current, p)
            is Item.Plan -> buildPlan(item, p)
        }
    }

    private fun buildSummary(
        summary: NextDayPlanSummary,
        current: Snapshot,
        p: Palette
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_tomorrow_summary)
        views.setInt(R.id.tomorrow_summary_root, "setBackgroundResource", drawableTheme.AREA_SUMMARY_BG)

        views.setTextViewText(R.id.tv_tomorrow_title, "下昼夜计划")
        views.setThemedTextColor(R.id.tv_tomorrow_title, p.textPrimary, p.night)

        views.setTextViewText(R.id.tv_tomorrow_range, summary.timeRange.ifBlank { "—" })
        views.setThemedTextColor(R.id.tv_tomorrow_range, p.textSecondary, p.night)

        views.setTextViewText(R.id.tv_tomorrow_unload, "卸 ${summary.unload.ifBlank { "-" }}")
        views.setThemedTextColor(R.id.tv_tomorrow_unload, p.opUnload, p.night)

        views.setTextViewText(R.id.tv_tomorrow_load, "装 ${summary.load.ifBlank { "-" }}")
        views.setThemedTextColor(R.id.tv_tomorrow_load, p.opLoad, p.night)

        views.setTextViewText(R.id.tv_tomorrow_total, "总计 ${summary.total.ifBlank { "-" }}")
        views.setThemedTextColor(R.id.tv_tomorrow_total, p.textPrimary, p.night)

        if (current.showVehicleTotal) {
            views.setViewVisibility(R.id.tv_tomorrow_vehicle_total, View.VISIBLE)
            views.setTextViewText(
                R.id.tv_tomorrow_vehicle_total,
                "车辆合计 ${current.vehicleSummary.all}辆"
            )
            views.setThemedTextColor(R.id.tv_tomorrow_vehicle_total, p.textPrimary, p.night)
        } else {
            views.setViewVisibility(R.id.tv_tomorrow_vehicle_total, View.GONE)
        }
        return views
    }

    private fun buildAreaHeader(
        area: NextDayPlanArea,
        current: Snapshot,
        p: Palette
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_tomorrow_area_header)
        val tagTextColor = areaTagText(p, area)

        views.setTextViewText(R.id.tv_tomorrow_area_name, area.label)
        views.setInt(R.id.tv_tomorrow_area_name, "setBackgroundResource", areaTagBg(drawableTheme, area))
        views.setThemedTextColor(R.id.tv_tomorrow_area_name, tagTextColor, p.night)

        views.setTextViewText(
            R.id.tv_tomorrow_area_total,
            "小计：${current.vehicleSummary.of(area)}辆"
        )
        views.setThemedTextColor(R.id.tv_tomorrow_area_total, tagTextColor, p.night)
        return views
    }

    private fun buildPlan(item: Item.Plan, p: Palette): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_tomorrow_row)
        val plan = item.plan

        views.setInt(R.id.tomorrow_row_root, "setBackgroundResource", areaBg(drawableTheme, item.area))
        val barRes = when (item.area) {
            NextDayPlanArea.TAICANG -> R.drawable.bg_bar_taicang
            NextDayPlanArea.LINGANG -> R.drawable.bg_bar_lingang
            else -> R.drawable.bg_bar_waigao
        }
        views.setInt(R.id.tomorrow_indicator, "setBackgroundResource", barRes)

        views.setTextViewText(R.id.tv_t_berth, berthLabel(plan.berth, plan.berthNo))
        views.setThemedTextColor(R.id.tv_t_berth, p.textSecondary, p.night)

        views.setTextViewText(R.id.tv_t_ship, plan.shipName.ifBlank { "未知" })
        views.setThemedTextColor(R.id.tv_t_ship, p.textPrimary, p.night)

        views.setTextViewText(R.id.tv_t_eta, "靠泊 ${shortDt(plan.arrivalTime)}")
        views.setThemedTextColor(R.id.tv_t_eta, p.planEtaText, p.night)

        views.setTextViewText(R.id.tv_t_etd, "离泊 ${shortDt(plan.departureTime)}")
        views.setThemedTextColor(R.id.tv_t_etd, p.planEtdText, p.night)

        views.setTextViewText(R.id.tv_t_voyage, "航次 ${plan.voyage.ifBlank { "-" }}")
        val opColor = when (plan.opType) {
            "装" -> p.opLoad
            "卸" -> p.opUnload
            else -> p.textSecondary
        }
        views.setThemedTextColor(R.id.tv_t_voyage, opColor, p.night)

        views.setTextViewText(R.id.tv_t_cargo, "品名/数量 ${plan.cargo.ifBlank { "-" }}")
        views.setThemedTextColor(R.id.tv_t_cargo, p.textPrimary, p.night)

        views.setTextViewText(R.id.tv_t_start, "开工 ${shortDt(plan.startTime)}")
        views.setThemedTextColor(R.id.tv_t_start, p.textSecondary, p.night)

        views.setTextViewText(R.id.tv_t_end, "完工 ${shortDt(plan.endTime)}")
        views.setThemedTextColor(R.id.tv_t_end, p.textSecondary, p.night)
        return views
    }

    private fun areaBg(t: ITheme, area: NextDayPlanArea): Int = when (area) {
        NextDayPlanArea.TAICANG -> t.AREA_TAICANG_BG
        NextDayPlanArea.LINGANG -> t.AREA_LINGANG_BG
        else -> t.AREA_OTHER_BG
    }

    private fun areaTagBg(t: ITheme, area: NextDayPlanArea): Int = when (area) {
        NextDayPlanArea.TAICANG -> t.AREA_TAG_TAICANG_BG
        NextDayPlanArea.LINGANG -> t.AREA_TAG_LINGANG_BG
        else -> t.AREA_TAG_OTHER_BG
    }

    private fun areaTagText(p: Palette, area: NextDayPlanArea): TC = when (area) {
        NextDayPlanArea.TAICANG -> p.areaTagTaicangText
        NextDayPlanArea.LINGANG -> p.areaTagLingangText
        else -> p.areaTagOtherText
    }

    private fun berthLabel(berth: String, no: String): String = when {
        berth.isNotBlank() && no.isNotBlank() -> "$berth · $no"
        berth.isNotBlank() -> berth
        no.isNotBlank() -> "泊位 · $no"
        else -> "--"
    }

    private fun shortDt(value: String): String {
        val v = value.trim()
        if (v.isEmpty()) return "--"
        return if (v.length >= 16 && v[4] == '-' && v[7] == '-') v.substring(5) else v
    }

    override fun getLoadingView(): RemoteViews? = null
    override fun getViewTypeCount(): Int = 4
    override fun getItemId(position: Int): Long = position.toLong()
    override fun hasStableIds(): Boolean = true
}
