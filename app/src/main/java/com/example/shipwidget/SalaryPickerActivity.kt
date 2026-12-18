package com.example.shipwidget

import android.app.DatePickerDialog
import android.appwidget.AppWidgetManager
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.time.LocalDate
import java.time.YearMonth

/**
 * 工资查询条件选择器（透明 Activity，仅承载弹窗）。
 *
 * RemoteViews 里不能直接弹 DatePickerDialog，所以由 widget 查询栏的标签点击启动本 Activity：
 *   选择方式（按日期 / 按月份 / 全部月份）→ 对应选择器 → 写入 [PrefManager] → 刷新 widget 并按需补查 → 关闭。
 * 日期、月份都不允许选未来。
 */
class SalaryPickerActivity : AppCompatActivity() {

    private var widgetId = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        widgetId = intent.getIntExtra(ShipWidget.EXTRA_WIDGET_ID, -1)
        if (widgetId == -1) {
            finish()
            return
        }
        showModeDialog()
    }

    private fun showModeDialog() {
        AlertDialog.Builder(this)
            .setTitle("工资查询")
            .setItems(arrayOf("按日期查询", "按月份查询", "全部月份")) { _, which ->
                when (which) {
                    0 -> showDatePicker()
                    1 -> showMonthPicker()
                    else -> apply(SalaryQuery(SalaryQueryType.ALL, ""))
                }
            }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun showDatePicker() {
        val cur = PrefManager.getSalaryQuery(this, widgetId)
        val init = try {
            if (cur.type == SalaryQueryType.DAY) LocalDate.parse(cur.value) else LocalDate.now()
        } catch (e: Exception) {
            LocalDate.now()
        }
        DatePickerDialog(
            this,
            { _, year, month, day ->
                apply(SalaryQuery(SalaryQueryType.DAY, LocalDate.of(year, month + 1, day).toString()))
            },
            init.year, init.monthValue - 1, init.dayOfMonth
        ).apply {
            datePicker.maxDate = System.currentTimeMillis()
            setOnCancelListener { finish() }
            show()
        }
    }

    private fun showMonthPicker() {
        val cur = PrefManager.getSalaryQuery(this, widgetId)
        val now = YearMonth.now()
        val init = try {
            if (cur.type == SalaryQueryType.MONTH) YearMonth.parse(cur.value) else now
        } catch (e: Exception) {
            now
        }

        val yearPicker = NumberPicker(this).apply {
            minValue = now.year - 10
            maxValue = now.year
            value = init.year.coerceIn(minValue, maxValue)
            wrapSelectorWheel = false
        }
        val monthPicker = NumberPicker(this).apply {
            minValue = 1
            maxValue = if (yearPicker.value == now.year) now.monthValue else 12
            value = init.monthValue.coerceIn(minValue, maxValue)
            wrapSelectorWheel = false
        }
        // 选到今年时，月份上限收紧到当前月（value 会被自动夹到新上限内）
        yearPicker.setOnValueChangedListener { _, _, newYear ->
            monthPicker.maxValue = if (newYear == now.year) now.monthValue else 12
        }

        fun label(text: String) = TextView(this).apply {
            this.text = text
            textSize = 16f
            setPadding(12, 0, 12, 0)
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(48, 24, 48, 8)
            addView(yearPicker)
            addView(label("年"))
            addView(monthPicker)
            addView(label("月"))
        }

        AlertDialog.Builder(this)
            .setTitle("选择月份")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                apply(SalaryQuery(SalaryQueryType.MONTH, YearMonth.of(yearPicker.value, monthPicker.value).toString()))
            }
            .setNegativeButton("取消") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun apply(query: SalaryQuery) {
        PrefManager.saveSalaryQuery(this, widgetId, query)
        PrefManager.clearSalaryExpandedDays(this, widgetId)
        ShipWidget.scheduleSalaryAutoCollapse(this, widgetId)   // 明细已清空：取消待执行的自动折叠
        val manager = AppWidgetManager.getInstance(this)
        ShipWidget.refreshSalaryView(this, manager, widgetId)
        // 目标范围里还没有已查询记录时自动补查；已有数据则静默跳过
        ShipWidget.refreshSalary(this, widgetId, manual = false)
        finish()
    }
}
