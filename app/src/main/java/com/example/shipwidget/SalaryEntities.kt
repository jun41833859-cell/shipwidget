package com.example.shipwidget

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 工资明细（一条账单一行）。
 *
 * 主键 (billId, type, workDate)：
 *  · billId 来自接口，是去重的核心；
 *  · 带上 type、workDate 是保守做法——即使同一账单在不同类型/不同日期下各有一行，也不会互相覆盖丢数据。
 *    等确认 billId 在整月数据里不重复后，可收紧为只用 billId（需要写迁移）。
 *
 * workDate 统一为 yyyy-MM-dd，字符串可直接做范围比较；按月分组用 substr(workDate,1,7)。
 * 金额以「分」存储，避免浮点误差。
 */
@Entity(
    tableName = "salary_item",
    primaryKeys = ["billId", "type", "workDate"],
    indices = [Index("workDate")]
)
data class SalaryItemEntity(
    val billId: String,
    val type: String,
    val workDate: String,
    val billName: String,
    val typeName: String,
    val cents: Long
)

/**
 * 「该日已成功查询」标记 + 接口汇总额（用于校验）。
 * 行存在即表示查询成功，包括当天没有任何工资记录的日子，避免被反复重查。
 */
@Entity(tableName = "salary_day")
data class SalaryDayEntity(
    @PrimaryKey val workDate: String,
    val apiTotalCents: Long,
    val queriedAt: String
)

/** 某天的合计（供列表的日期行使用）。 */
data class SalaryDayTotal(
    val workDate: String,
    val totalCents: Long,
    val itemCount: Int
)

/** 某月的合计（供列表的月份行使用）。yearMonth 形如 2026-10。 */
data class SalaryMonthTotal(
    val yearMonth: String,
    val totalCents: Long,
    val dayCount: Int
)
