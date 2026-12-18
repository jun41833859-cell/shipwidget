package com.example.shipwidget

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * 工资同步任务（WorkManager）。
 *
 * 实际逻辑在 [ShipWidget.runSalarySync]；这里只负责被系统调度：
 *  · 进程被回收后，系统会重新拉起未完成的任务，补整月不会半途丢失；
 *  · 单次同步的失败由 runSalarySync 自己处理（落库 / 提示），这里不触发自动重试；
 *  · 被取消（用户点「停止」、被新任务替换）时，协程取消会一路传到 OkHttp 请求。
 */
class SalarySyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val widgetId = inputData.getInt(KEY_WIDGET_ID, -1)
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        if (widgetId == -1) return Result.failure()

        val token = id.toString()
        return try {
            ShipWidget.runSalarySync(applicationContext, widgetId, manual, token)
            Result.success()
        } finally {
            // 兜底：无论正常结束还是被取消，都只清除属于自己的运行标记
            PrefManager.clearSalarySyncing(applicationContext, widgetId, token)
        }
    }

    companion object {
        const val KEY_WIDGET_ID = "widget_id"
        const val KEY_MANUAL = "manual"

        /** 每个 widget 实例一个唯一任务名，同一实例同一时刻只有一个工资同步。 */
        fun uniqueName(widgetId: Int) = "salary_sync_$widgetId"
    }
}
