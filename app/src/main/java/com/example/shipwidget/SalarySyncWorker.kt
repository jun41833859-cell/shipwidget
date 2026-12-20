package com.example.shipwidget

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 工资同步任务（WorkManager）。
 *
 * 同步逻辑原在 ShipWidget.runSalarySync，桌面插件退役后移到这里，
 * 去掉插件界面刷新部分，只保留同步、落库状态和运行标记清理。
 * 软件内工资刷新直接调用 SalaryRepository，不经过本 Worker；
 * 本 Worker 目前没有入队入口，保留是为了将来需要后台同步时可直接启用，
 * 不需要时可整文件删除（连同 WorkManager 依赖）。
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
            runSalarySync(applicationContext, widgetId, manual, token)
            Result.success()
        } finally {
            // 兜底：无论正常结束还是被取消，都只清除属于自己的运行标记
            PrefManager.clearSalarySyncing(applicationContext, widgetId, token)
        }
    }

    private suspend fun runSalarySync(appContext: Context, widgetId: Int, manual: Boolean, token: String) {
        try {
            val range = PrefManager.getSalaryQuery(appContext, widgetId).dateRange()
            val summaries = ArrayList<SalaryRepository.SyncSummary>()
            if (manual) summaries.add(SalaryRepository.syncCurrentWindow(appContext))

            val n = PrefManager.getSalaryForceRefreshDays(appContext)
            val coveredByWindow = manual && range != null &&
                    !range.first.isBefore(SalaryRepository.currentWindowStart(forceRefreshDays = n))
            if (range != null && !coveredByWindow) {
                summaries.add(SalaryRepository.syncRange(appContext, range.first, range.second))
            }

            val ran = summaries.filter { !it.skippedBecauseRunning }
            val ok = ran.all { it.allOk }
            val error = ran.firstNotNullOfOrNull { s ->
                s.abortReason ?: if (s.failedDates.isNotEmpty()) "部分日期同步失败" else null
            }.orEmpty()

            withContext(Dispatchers.Main) {
                if (ran.any { it.succeeded > 0 } || (ok && ran.isNotEmpty())) {
                    PrefManager.saveSalaryLastSync(
                        appContext,
                        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()),
                        System.currentTimeMillis()
                    )
                }
                PrefManager.saveSalaryLastError(appContext, if (ok) "" else error)
                PrefManager.clearSalarySyncing(appContext, widgetId, token)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("SalarySyncWorker", "runSalarySync failed: ${e.message}")
            withContext(Dispatchers.Main) {
                PrefManager.saveSalaryLastError(appContext, "网络或解析错误")
                PrefManager.clearSalarySyncing(appContext, widgetId, token)
            }
        }
    }

    companion object {
        const val KEY_WIDGET_ID = "widget_id"
        const val KEY_MANUAL = "manual"

        fun uniqueName(widgetId: Int) = "salary_sync_$widgetId"
    }
}
