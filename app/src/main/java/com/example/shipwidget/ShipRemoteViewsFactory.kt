package com.example.shipwidget

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService

class ShipRemoteViewsFactory(
    private val context: Context,
    private val widgetId: Int
) : RemoteViewsService.RemoteViewsFactory {

    sealed class DisplayItem {
        /** portBar：港区色条 drawable 资源 id（颜色在 values / values-night 里，随主题自动切换） */
        data class Header(val portName: String, val portBar: Int) : DisplayItem()

        /** 同一船名的两行（装 / 卸）合并成一张卡片；remainingSum = 两行剩余之和 */
        data class Merged(
            val ships: List<ShipStatistics>,
            val portBar: Int,
            val remainingSum: Int
        ) : DisplayItem()

        data class Ship(
            val ship: ShipStatistics,
            val portBar: Int,
            // 非空时：同船名第二行起，船名区域显示剩余装卸之和，不再重复显示船名
            val remainingSum: Int? = null
        ) : DisplayItem()
    }

    /**
     * 一次 onDataSetChanged 预解析好的颜色快照。
     * 所有颜色都是“浅色 + 深色”成对保存（TC），由桌面在应用时按当前主题选择，
     * 这样系统切换深浅色后，不需要等下一次刷新也不会出现新旧主题混搭。
     */
    private data class Palette(
        val night: Boolean,   // 仅用于 API 31–33 的兜底
        val textPrimary: TC,
        val textSecondary: TC,
        val opLoad: TC,
        val opUnload: TC,
        val numPlan: TC,
        val numPositive: TC,
        val numZero: TC,
        val numNegative: TC,
        val tagWaigaoText: TC,
        val tagLingangText: TC,
        val tagTaicangText: TC,
        val customShip: TCN,
        val customActual: TCN,
        val customPlan: TCN,
        val customDiff: TCN
    )

    private data class Snapshot(
        val items: List<DisplayItem> = emptyList(),
        val palette: Palette? = null
    )

    @Volatile
    private var snapshot = Snapshot()

    // drawable 资源 id 在 Light / Dark 里相同（颜色由 values-night 决定），任取一份即可
    private val drawableTheme: ITheme = WidgetTheme.Light

    override fun onCreate() {}

    override fun onDataSetChanged() {
        val built = ArrayList<DisplayItem>()
        val palette = buildPalette()

        try {
            // 「全部」标签：只读现有 api_data（多港区数据）。
            // 「明日计划」不走这里，改用 NextDayPlanRemoteViewsFactory。
            val response = PrefManager.getApiData(context) ?: return

            val currentFilter = PrefManager.getWidgetFilter(context, widgetId)
            val enabledPorts = PrefManager.getEnabledPorts(context)

            val ports = response.data ?: emptyList()
            val visiblePorts = ports.filter { port ->
                val pName = port.pamDesc ?: ""
                val isEnabled = enabledPorts == null || pName in enabledPorts
                val matchesFilter = currentFilter == "全部" || pName == currentFilter
                isEnabled && matchesFilter
            }

            visiblePorts.forEach { port ->
                val pName = port.pamDesc ?: "未知码头"
                val portBar = getPortBar(pName)
                built.add(DisplayItem.Header(pName, portBar))

                // 按泊位分组保持原排序
                val stats = port.statisticsList ?: emptyList()
                val shipList = stats.groupBy { it.vbtDesc ?: "未知泊位" }.flatMap { it.value }

                // 同船名每两行合并成一张卡片，落单的按单行显示
                val used = BooleanArray(shipList.size)
                shipList.forEachIndexed { index, ship ->
                    if (used[index]) return@forEachIndexed
                    val name = shipNameOf(ship)
                    val sameIdx = if (name == "未知") {
                        listOf(index)
                    } else {
                        shipList.indices.filter { !used[it] && shipNameOf(shipList[it]) == name }
                    }
                    sameIdx.forEach { used[it] = true }

                    sameIdx.chunked(2).forEach { chunk ->
                        if (chunk.size == 2) {
                            val pair = chunk.map { shipList[it] }
                            val remain = pair.sumOf {
                                parseNum(it.planLoadAndUnloadNum) - parseNum(it.actualLoadAndUnloadNum)
                            }
                            built.add(DisplayItem.Merged(pair, portBar, remain))
                        } else {
                            built.add(DisplayItem.Ship(shipList[chunk[0]], portBar, null))
                        }
                    }
                }
            }
        } finally {
            snapshot = Snapshot(built, palette)
        }
    }

    private fun buildPalette(): Palette {
        fun custom(field: String): TCN {
            fun get(dark: Boolean): Int? =
                PrefManager.getRealtimeTextColor(context, dark, field)
                    ?.let { runCatching { Color.parseColor(it) }.getOrNull() }
            return TCN(get(false), get(true))
        }
        return Palette(
            night = ThemeUtils.isDarkMode(context),
            textPrimary = tc { it.TEXT_PRIMARY },
            textSecondary = tc { it.TEXT_SECONDARY },
            opLoad = tc { it.OP_LOAD },
            opUnload = tc { it.OP_UNLOAD },
            numPlan = tc { it.NUM_PLAN },
            numPositive = tc { it.NUM_POSITIVE },
            numZero = tc { it.NUM_ZERO },
            numNegative = tc { it.NUM_NEGATIVE },
            tagWaigaoText = tc { it.TAG_WAIGAO_TEXT },
            tagLingangText = tc { it.TAG_LINGANG_TEXT },
            tagTaicangText = tc { it.TAG_TAICANG_TEXT },
            customShip = custom("ship"),
            customActual = custom("actual"),
            customPlan = custom("plan"),
            customDiff = custom("diff")
        )
    }

    private fun shipNameOf(ship: ShipStatistics): String =
        (ship.spmVvyDesc ?: "未知").split("/")[0]

    private fun getPortBar(name: String): Int = when {
        name.contains("外六") -> R.drawable.bg_bar_waigao
        name.contains("临港") -> R.drawable.bg_bar_lingang
        name.contains("太仓") -> R.drawable.bg_bar_taicang
        else -> R.drawable.bg_bar_waigao
    }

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
            is DisplayItem.Header -> buildHeaderView(item, p)
            is DisplayItem.Ship -> buildShipView(item, p)
            is DisplayItem.Merged -> buildMergedView(item, p)
        }
    }

    private fun buildHeaderView(item: DisplayItem.Header, p: Palette): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_row_header)
        val t = drawableTheme

        views.setTextViewText(R.id.tv_port_name, item.portName)

        val (bgRes, textColor) = when {
            item.portName.contains("外六") -> t.TAG_WAIGAO_BG to p.tagWaigaoText
            item.portName.contains("临港") -> t.TAG_LINGANG_BG to p.tagLingangText
            item.portName.contains("太仓") -> t.TAG_TAICANG_BG to p.tagTaicangText
            else -> t.TAG_WAIGAO_BG to p.tagWaigaoText
        }

        views.setInt(R.id.tv_port_name, "setBackgroundResource", bgRes)
        views.setThemedTextColor(R.id.tv_port_name, textColor, p.night)
        // 列头行底色：drawable（原先是 setBackgroundColor 写死深色，是第一张截图里深色列头行的来源）
        views.setInt(R.id.header_root, "setBackgroundResource", R.drawable.bg_w_header_row)

        views.setThemedTextColor(R.id.tv_header_actual, p.textPrimary.withCustom(p.customActual), p.night)
        views.setThemedTextColor(R.id.tv_header_plan, p.numPlan.withCustom(p.customPlan), p.night)
        views.setThemedTextColor(R.id.tv_header_diff, p.numPositive.withCustom(p.customDiff), p.night)

        return views
    }

    private fun buildShipView(item: DisplayItem.Ship, p: Palette): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_row_item)
        val ship = item.ship

        views.setInt(R.id.v_area_bar, "setBackgroundResource", item.portBar)
        views.setViewVisibility(R.id.v_berth_sep, View.GONE)

        val vbt = ship.vbtDesc ?: "--"
        views.setTextViewText(R.id.tv_berth, if (vbt.length > 2) vbt.substring(0, 2) else vbt)
        views.setThemedTextColor(R.id.tv_berth, p.textSecondary, p.night)

        if (item.remainingSum != null) {
            views.setTextViewText(R.id.tv_ship_name, "余${item.remainingSum}")
            val sumColor = when {
                item.remainingSum > 0 -> p.numPositive
                item.remainingSum == 0 -> p.numZero
                else -> p.numNegative
            }
            views.setThemedTextColor(R.id.tv_ship_name, sumColor.withCustom(p.customDiff), p.night)
        } else {
            views.setTextViewText(R.id.tv_ship_name, shipNameOf(ship))
            views.setThemedTextColor(R.id.tv_ship_name, p.textPrimary.withCustom(p.customShip), p.night)
        }

        bindNumberLine(
            views, p, ship,
            R.id.tv_op_type, R.id.tv_actual, R.id.tv_plan, R.id.tv_diff,
            R.id.v_divider_1, R.id.v_divider_2
        )

        return views
    }

    /** 合并行：左侧泊位 + 船名 + 余N，右侧上下两行（装/卸 + 实际|计划|剩余）。 */
    private fun buildMergedView(item: DisplayItem.Merged, p: Palette): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_row_item_merged)
        val first = item.ships[0]

        views.setInt(R.id.v_area_bar, "setBackgroundResource", item.portBar)
        views.setInt(R.id.v_mid_sep, "setBackgroundResource", R.drawable.bg_w_divider)

        val vbt = first.vbtDesc ?: "--"
        views.setTextViewText(R.id.tv_berth, if (vbt.length > 2) vbt.substring(0, 2) else vbt)
        views.setThemedTextColor(R.id.tv_berth, p.textSecondary, p.night)

        views.setTextViewText(R.id.tv_ship_name, shipNameOf(first))
        views.setThemedTextColor(R.id.tv_ship_name, p.textPrimary.withCustom(p.customShip), p.night)

        views.setTextViewText(R.id.tv_remain, "余${item.remainingSum}")
        val sumColor = when {
            item.remainingSum > 0 -> p.numPositive
            item.remainingSum == 0 -> p.numZero
            else -> p.numNegative
        }
        views.setThemedTextColor(R.id.tv_remain, sumColor.withCustom(p.customDiff), p.night)

        bindNumberLine(
            views, p, item.ships[0],
            R.id.tv_op_type_1, R.id.tv_actual_1, R.id.tv_plan_1, R.id.tv_diff_1,
            R.id.v_div_1a, R.id.v_div_1b
        )
        bindNumberLine(
            views, p, item.ships[1],
            R.id.tv_op_type_2, R.id.tv_actual_2, R.id.tv_plan_2, R.id.tv_diff_2,
            R.id.v_div_2a, R.id.v_div_2b
        )
        return views
    }

    private fun bindNumberLine(
        views: RemoteViews, p: Palette, ship: ShipStatistics,
        opId: Int, actualId: Int, planId: Int, diffId: Int, div1: Int, div2: Int
    ) {
        val planVal = parseNum(ship.planLoadAndUnloadNum)
        val actualVal = parseNum(ship.actualLoadAndUnloadNum)
        val diff = planVal - actualVal

        views.setTextViewText(actualId, actualVal.toString())
        views.setTextViewText(planId, planVal.toString())
        views.setTextViewText(diffId, diff.toString())

        val isLoad = ship.operateTypeDesc == "装"
        views.setTextViewText(opId, if (isLoad) "↑装" else "↓卸")
        views.setThemedTextColor(opId, if (isLoad) p.opLoad else p.opUnload, p.night)

        val actualColor: TC = when {
            actualVal >= planVal -> p.textPrimary
            planVal - actualVal <= 5 -> p.opUnload
            else -> p.numNegative
        }
        views.setThemedTextColor(actualId, actualColor.withCustom(p.customActual), p.night)
        views.setThemedTextColor(planId, p.numPlan.withCustom(p.customPlan), p.night)

        val diffColor: TC = when {
            diff > 0 -> p.numPositive
            diff == 0 -> p.numZero
            else -> p.numNegative
        }
        views.setThemedTextColor(diffId, diffColor.withCustom(p.customDiff), p.night)

        views.setInt(div1, "setBackgroundResource", R.drawable.bg_w_divider)
        views.setInt(div2, "setBackgroundResource", R.drawable.bg_w_divider)
    }

    private fun parseNum(value: String?): Int {
        if (value == null) return 0
        val firstPart = value.split("+")[0]
        return firstPart.filter { it.isDigit() || it == '-' }.toIntOrNull() ?: 0
    }

    override fun getLoadingView(): RemoteViews? = null
    override fun getViewTypeCount(): Int = 4
    override fun getItemId(position: Int): Long = position.toLong()
    override fun hasStableIds(): Boolean = true
}
