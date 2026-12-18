package com.example.shipwidget

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

enum class SalaryQueryType { MONTH, DAY, ALL }

/**
 * 工资查询条件（按 widget 实例保存）：按月 / 按日 / 全部月份。
 * value：MONTH -> "2026-10"；DAY -> "2026-10-10"；ALL -> ""。
 */
data class SalaryQuery(val type: SalaryQueryType, val value: String) {

    /** 供 SQL 做字符串范围比较（yyyy-MM-dd 字典序即日期序）。 */
    fun range(): Pair<String, String> = when (type) {
        SalaryQueryType.MONTH -> "$value-01" to "$value-31"
        SalaryQueryType.DAY -> value to value
        SalaryQueryType.ALL -> "0000-01-01" to "9999-12-31"
    }

    /** 供同步使用的日期范围；ALL 返回 null（不做定向补查）。 */
    fun dateRange(): Pair<LocalDate, LocalDate>? = try {
        when (type) {
            SalaryQueryType.MONTH -> YearMonth.parse(value).let { it.atDay(1) to it.atEndOfMonth() }
            SalaryQueryType.DAY -> LocalDate.parse(value).let { it to it }
            SalaryQueryType.ALL -> null
        }
    } catch (e: Exception) {
        null
    }

    fun label(): String = try {
        when (type) {
            SalaryQueryType.MONTH -> YearMonth.parse(value).let { "${it.year}年${it.monthValue}月" }
            SalaryQueryType.DAY -> LocalDate.parse(value).let { "${it.year}年${it.monthValue}月${it.dayOfMonth}日" }
            SalaryQueryType.ALL -> "全部月份"
        }
    } catch (e: Exception) {
        value
    }

    /** 前后翻一个月 / 一天；超出今天或 ALL 时返回 null（不可翻）。 */
    fun shifted(delta: Int): SalaryQuery? = try {
        when (type) {
            SalaryQueryType.MONTH -> {
                val ym = YearMonth.parse(value).plusMonths(delta.toLong())
                if (ym.isAfter(YearMonth.now())) null else SalaryQuery(type, ym.toString())
            }
            SalaryQueryType.DAY -> {
                val d = LocalDate.parse(value).plusDays(delta.toLong())
                if (d.isAfter(LocalDate.now())) null else SalaryQuery(type, d.toString())
            }
            SalaryQueryType.ALL -> null
        }
    } catch (e: Exception) {
        null
    }

    companion object {
        fun currentMonth() = SalaryQuery(SalaryQueryType.MONTH, YearMonth.now().toString())
    }
}

/** 工资显示用的格式化。 */
object SalaryFormat {
    private val weekdays = mapOf(
        DayOfWeek.MONDAY to "周一", DayOfWeek.TUESDAY to "周二", DayOfWeek.WEDNESDAY to "周三",
        DayOfWeek.THURSDAY to "周四", DayOfWeek.FRIDAY to "周五", DayOfWeek.SATURDAY to "周六",
        DayOfWeek.SUNDAY to "周日"
    )

    fun money(cents: Long, hidden: Boolean): String =
        if (hidden) "****" else String.format(Locale.US, "%,.2f", BigDecimal.valueOf(cents, 2))

    /** 2026-10-10 -> "10/10 周六" */
    fun dayLabel(date: String): String = try {
        val d = LocalDate.parse(date)
        "%02d/%02d %s".format(Locale.US, d.monthValue, d.dayOfMonth, weekdays[d.dayOfWeek].orEmpty())
    } catch (e: Exception) {
        date
    }

    /** 2026-10 -> "2026年10月" */
    fun monthLabel(yearMonth: String): String = try {
        YearMonth.parse(yearMonth).let { "${it.year}年${it.monthValue}月" }
    } catch (e: Exception) {
        yearMonth
    }
}
