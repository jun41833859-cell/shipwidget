package com.example.shipwidget

import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.RemoteViews
import android.widget.RemoteViewsService

/**
 * 「工资」列表：月份行 → 日期行 → （点开日期后）明细行。
 *
 * 文字色用成对颜色（浅 + 深），背景用 drawable，主题切换后无需重建也不会错乱。
 */
class SalaryRemoteViewsFactory(
    private val context: Context,
    private val widgetId: Int
) : RemoteViewsService.RemoteViewsFactory {

    private sealed class Row {
        data class Month(val yearMonth: String, val totalCents: Long, val dayCount: Int) : Row()
        data class Day(
            val date: String,
            val totalCents: Long,
            val summary: String,
            val expanded: Boolean
        ) : Row()
        data class Bill(val item: SalaryItemEntity) : Row()
    }

    private data class Palette(
        val night: Boolean,   // 仅用于 API 31–33 的兜底
        val areaSummaryBg: Int,   // drawable 资源 id，颜色在 values / values-night
        val textPrimary: TC,
        val textSecondary: TC,
        val numPositive: TC
    )

    private data class Snapshot(
        val rows: List<Row> = emptyList(),
        val hidden: Boolean = true,
        val palette: Palette? = null
    )

    @Volatile
    private var snapshot = Snapshot()

    override fun onCreate() {}

    override fun onDataSetChanged() {
        val built = ArrayList<Row>()
        var hidden = true
        val palette = buildPalette()
        try {
            hidden = PrefManager.isSalaryHidden(context, widgetId)
            val query = PrefManager.getSalaryQuery(context, widgetId)
            val (start, end) = query.range()
            val dao = SalaryRepository.dao(context)

            val days = dao.dayTotalsBetween(start, end)
            if (days.isEmpty()) return
            val itemsByDay = dao.itemsBetween(start, end).groupBy { it.workDate }
            val autoExpand = query.type == SalaryQueryType.DAY
            val expandedSet = if (autoExpand) emptySet()
            else PrefManager.getSalaryExpandedDays(context, widgetId)
            val collapsedSet = if (autoExpand) PrefManager.getSalaryCollapsedDays(context, widgetId)
            else emptySet()

            days.groupBy { it.workDate.substring(0, 7) }.forEach { (yearMonth, monthDays) ->
                built.add(Row.Month(yearMonth, monthDays.sumOf { it.totalCents }, monthDays.size))
                monthDays.forEach { d ->
                    val bills = itemsByDay[d.workDate].orEmpty()
                    val expanded =
                        if (autoExpand) d.workDate !in collapsedSet else d.workDate in expandedSet
                    built.add(Row.Day(d.workDate, d.totalCents, typeSummary(bills), expanded))
                    if (expanded) bills.forEach { built.add(Row.Bill(it)) }
                }
            }
        } catch (e: Exception) {
            Log.e("SalaryFactory", "onDataSetChanged failed: ${e.message}")
            built.clear()
        } finally {
            snapshot = Snapshot(rows = built, hidden = hidden, palette = palette)
        }
    }

    private fun buildPalette(): Palette = Palette(
        night = ThemeUtils.isDarkMode(context),
        areaSummaryBg = WidgetTheme.Light.AREA_SUMMARY_BG,   // 同一份 drawable，颜色随 values-night 切换
        textPrimary = tc { it.TEXT_PRIMARY },
        textSecondary = tc { it.TEXT_SECONDARY },
        numPositive = tc { it.NUM_POSITIVE }
    )

    private fun typeSummary(bills: List<SalaryItemEntity>): String =
        bills.groupBy { it.typeName }
            .entries.joinToString("  ") { (name, list) -> "$name ×${list.size}" }

    override fun onDestroy() {
        snapshot = Snapshot()
    }

    override fun getCount(): Int = snapshot.rows.size

    override fun getViewAt(position: Int): RemoteViews {
        val current = snapshot
        val p = current.palette
        if (p == null || position < 0 || position >= current.rows.size) {
            return RemoteViews(context.packageName, R.layout.widget_row_empty)
        }
        return when (val row = current.rows[position]) {
            is Row.Month -> buildMonth(row, current.hidden, p)
            is Row.Day -> buildDay(row, current.hidden, p)
            is Row.Bill -> buildBill(row.item, current.hidden, p)
        }
    }

    private fun buildMonth(row: Row.Month, hidden: Boolean, p: Palette): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.widget_salary_month)
        v.setInt(R.id.salary_month_root, "setBackgroundResource", p.areaSummaryBg)
        v.setTextViewText(R.id.tv_salary_month, SalaryFormat.monthLabel(row.yearMonth))
        v.setThemedTextColor(R.id.tv_salary_month, p.textPrimary, p.night)
        v.setTextViewText(R.id.tv_salary_month_days, "${row.dayCount} 天")
        v.setThemedTextColor(R.id.tv_salary_month_days, p.textSecondary, p.night)
        v.setTextViewText(R.id.tv_salary_month_total, SalaryFormat.money(row.totalCents, hidden))
        v.setThemedTextColor(R.id.tv_salary_month_total, p.numPositive, p.night)
        return v
    }

    private fun buildDay(row: Row.Day, hidden: Boolean, p: Palette): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.widget_salary_day)
        v.setTextViewText(R.id.tv_salary_arrow, if (row.expanded) "▾" else "▸")
        v.setThemedTextColor(R.id.tv_salary_arrow, p.textSecondary, p.night)
        v.setTextViewText(R.id.tv_salary_day, SalaryFormat.dayLabel(row.date))
        v.setThemedTextColor(R.id.tv_salary_day, p.textPrimary, p.night)
        v.setTextViewText(R.id.tv_salary_day_summary, row.summary)
        v.setThemedTextColor(R.id.tv_salary_day_summary, p.textSecondary, p.night)
        v.setTextViewText(R.id.tv_salary_day_total, SalaryFormat.money(row.totalCents, hidden))
        v.setThemedTextColor(R.id.tv_salary_day_total, p.numPositive, p.night)

        v.setOnClickFillInIntent(
            R.id.salary_day_root,
            Intent().putExtra(ShipWidget.EXTRA_SALARY_DAY, row.date)
        )
        return v
    }

    private fun buildBill(item: SalaryItemEntity, hidden: Boolean, p: Palette): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.widget_salary_item)
        v.setTextViewText(R.id.tv_salary_bill, item.billName.ifBlank { "--" })
        v.setThemedTextColor(R.id.tv_salary_bill, p.textPrimary, p.night)
        v.setTextViewText(R.id.tv_salary_bill_type, item.typeName)
        v.setThemedTextColor(R.id.tv_salary_bill_type, p.textSecondary, p.night)
        v.setTextViewText(R.id.tv_salary_bill_amount, SalaryFormat.money(item.cents, hidden))
        v.setThemedTextColor(R.id.tv_salary_bill_amount, p.numPositive, p.night)
        return v
    }

    override fun getLoadingView(): RemoteViews? = null
    override fun getViewTypeCount(): Int = 4
    override fun getItemId(position: Int): Long = position.toLong()
    override fun hasStableIds(): Boolean = false
}
