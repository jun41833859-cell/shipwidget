package com.example.shipwidget

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

@Dao
abstract class SalaryDao {

    // ---------- 写入（suspend） ----------

    @Upsert
    abstract suspend fun upsertDay(day: SalaryDayEntity)

    @Upsert
    abstract suspend fun upsertItems(items: List<SalaryItemEntity>)

    @Query("DELETE FROM salary_item WHERE workDate = :workDate")
    abstract suspend fun deleteItemsOfDay(workDate: String)

    /**
     * 以「某天」为单位整体替换：先清掉该日旧明细，再写入这次响应。
     * 同一事务内完成，读取方不会看到中间状态；上游撤销的记录也不会残留。
     * 重复拉取同一天不会产生重复行（主键冲突时 @Upsert 覆盖）。
     */
    @Transaction
    open suspend fun replaceDay(day: SalaryDayEntity, items: List<SalaryItemEntity>) {
        deleteItemsOfDay(day.workDate)
        upsertDay(day)
        upsertItems(items)
    }

    // ---------- 读取（阻塞式，供 RemoteViewsFactory.onDataSetChanged 等非主线程直接调用） ----------

    @Query("SELECT * FROM salary_item WHERE workDate >= :start AND workDate <= :end ORDER BY workDate DESC, billName ASC")
    abstract fun itemsBetween(start: String, end: String): List<SalaryItemEntity>

    @Query(
        "SELECT workDate, SUM(cents) AS totalCents, COUNT(*) AS itemCount FROM salary_item " +
            "WHERE workDate >= :start AND workDate <= :end GROUP BY workDate ORDER BY workDate DESC"
    )
    abstract fun dayTotalsBetween(start: String, end: String): List<SalaryDayTotal>

    @Query(
        "SELECT substr(workDate, 1, 7) AS yearMonth, SUM(cents) AS totalCents, " +
            "COUNT(DISTINCT workDate) AS dayCount FROM salary_item GROUP BY yearMonth ORDER BY yearMonth DESC"
    )
    abstract fun monthTotals(): List<SalaryMonthTotal>

    @Query("SELECT workDate FROM salary_day WHERE workDate >= :start AND workDate <= :end")
    abstract fun queriedDatesBetween(start: String, end: String): List<String>

    @Query("SELECT COUNT(*) FROM salary_item")
    abstract fun itemCount(): Int
}
