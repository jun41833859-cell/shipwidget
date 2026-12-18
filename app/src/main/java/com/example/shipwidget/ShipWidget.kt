package com.example.shipwidget

import android.app.PendingIntent
import androidx.annotation.RequiresApi
import android.widget.RemoteViewsService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.app.AlarmManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.*

class ShipWidget : AppWidgetProvider() {

    enum class RefreshState { IDLE, LOADING, DONE, FAILED }

    companion object {
        const val UUID = "911ccce93cd2462f8c7e2e721ec8fa2e"
        const val ACTION_REFRESH = "com.example.shipwidget.REFRESH"
        const val ACTION_FILTER = "com.example.shipwidget.ACTION_FILTER"
        // 「全部」标签的模式菜单：展开/收起、选择视图模式（全部 / 明日计划）
        const val ACTION_TOGGLE_MODE_MENU = "com.example.shipwidget.ACTION_TOGGLE_MODE_MENU"
        const val ACTION_MODE_SELECT = "com.example.shipwidget.ACTION_MODE_SELECT"
        // 「明日计划」区域下拉菜单：展开/收起、选择区域、退出明日计划
        const val ACTION_TOGGLE_AREA_MENU = "com.example.shipwidget.ACTION_TOGGLE_AREA_MENU"
        const val ACTION_AREA_FILTER = "com.example.shipwidget.ACTION_AREA_FILTER"
        // 「工资」：翻月/翻日、展开日期明细、显示/隐藏金额
        /** 点击「菜单展开时的透明层」：收起所有下拉菜单（点非菜单区域自动折叠） */
        const val ACTION_DISMISS_MENUS = "com.example.shipwidget.ACTION_DISMISS_MENUS"
        const val ACTION_SALARY_NAV = "com.example.shipwidget.ACTION_SALARY_NAV"
        const val ACTION_SALARY_TOGGLE_DAY = "com.example.shipwidget.ACTION_SALARY_TOGGLE_DAY"
        const val ACTION_SALARY_TOGGLE_HIDE = "com.example.shipwidget.ACTION_SALARY_TOGGLE_HIDE"
        /** 工资界面展开的日期无操作 15 秒后自动折叠（由定时器触发） */
        const val ACTION_SALARY_AUTO_COLLAPSE = "com.example.shipwidget.ACTION_SALARY_AUTO_COLLAPSE"
        const val EXTRA_SALARY_DELTA = "salary_delta"
        const val EXTRA_SALARY_DAY = "salary_day"
        const val EXTRA_WIDGET_ID = "widget_id"
        const val EXTRA_FILTER_KEY = "filter_key"
        const val EXTRA_AREA_KEY = "area_key"
        const val EXTRA_MODE_KEY = "mode_key"
        /** 顶栏设置图标：弹出设置小窗口（不打开主程序界面）。 */
        const val ACTION_OPEN_SETTINGS = "com.example.shipwidget.ACTION_OPEN_SETTINGS"
        /** 刷新完成后的结果状态色（header 绿/红）到点（3 秒）自动恢复 */
        const val ACTION_CLEAR_REFRESH_STATUS = "com.example.shipwidget.ACTION_CLEAR_REFRESH_STATUS"

        /** 刷新任务按「实例 + 模式」登记：三个模式各自独立，互不取消、互不覆盖。 */
        data class JobKey(val widgetId: Int, val mode: String)

        private val refreshJobs = java.util.concurrent.ConcurrentHashMap<JobKey, Job>()

        // 「全部」模式菜单项 -> 视图模式（有序，决定菜单里从上到下的顺序）
        private val modeItems: List<Pair<Int, String>> = listOf(
            R.id.mode_item_all to PrefManager.MODE_ALL,
            R.id.mode_item_tomorrow to PrefManager.MODE_TOMORROW,
            R.id.mode_item_salary to PrefManager.MODE_SALARY
        )

        // 区域下拉菜单项 -> 区域（有序，决定菜单里从上到下的顺序）
        private val areaItems: List<Pair<Int, NextDayPlanArea>> = listOf(
            R.id.area_item_all to NextDayPlanArea.ALL,
            R.id.area_item_other to NextDayPlanArea.OTHER,
            R.id.area_item_lingang to NextDayPlanArea.LINGANG,
            R.id.area_item_taicang to NextDayPlanArea.TAICANG
        )

        // 「下昼夜计划」拉取任务（独立于主刷新，避免阻塞刷新按钮的 UI 状态）
        @Volatile private var nextPlanJob: Job? = null

        fun forceUpdate(context: Context) {
            try {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(ComponentName(context, ShipWidget::class.java))
                ids.forEach { updateUI(context, manager, it) }
            } catch (e: Exception) {
                Log.e("ShipWidget", "forceUpdate failed: ${e.message}")
            }
        }

        /**
         * 异步刷新「下昼夜计划」缓存（GET /DayPlan/Next，携带 openid 会话）。
         *
         * · manualWidgetId = -1：自动触发（切到「明日计划」、新增实例），不显示加载态；
         * · manualWidgetId = 实例 id：用户在「明日计划」下点刷新——刷新结束后 header 背景变绿（成功）或变红（失败），3 秒后恢复。
         *   这条链路只请求下昼夜计划，**不再请求船舶数据**，两者互不依赖。
         * 并发控制：新请求会取消上一次未完成的请求，保证只有最后一次能更新 widget。
         * 失败时**保留上一次成功数据**，只标记"更新失败"。
         */
        fun refreshNextDayPlan(context: Context, manualWidgetId: Int = -1) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val key = if (manualWidgetId != -1) JobKey(manualWidgetId, PrefManager.MODE_TOMORROW) else null
            // 自动触发不打断正在进行的请求，避免手动刷新被取消后按钮一直停在「停止」
            if (manualWidgetId == -1 && nextPlanJob?.isActive == true) return
            nextPlanJob?.cancel()
            if (manualWidgetId != -1) clearVisualRefreshState(appContext, manualWidgetId)

            val job = GlobalScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                val self = coroutineContext[Job]
                try {
                    val plan = try {
                        NextDayPlanRepository.fetch(appContext)
                    } catch (e: CancellationException) {
                        null
                    } catch (e: Exception) {
                        Log.e("ShipWidget", "refreshNextDayPlan failed: ${e.message}")
                        null
                    }
                    if (!isActive) return@launch
                    withContext(Dispatchers.Main) {
                        if (plan != null) {
                            // 存"下昼夜计划"富结构（汇总 + 每条记录的完整字段），
                            // 明日计划 UI 直接消费它，不再转成 ShipApiResponse
                            PrefManager.saveNextDayPlanResponse(appContext, plan)
                            PrefManager.setDayPlanFailed(appContext, false)
                            PrefManager.saveDayPlanLastOk(
                                appContext,
                                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                            )
                        } else {
                            // 不清空旧缓存，仅标记失败，widget 继续显示上次成功数据
                            PrefManager.setDayPlanFailed(appContext, true)
                        }
                        if (key != null) releaseJob(key, self)
                        rerenderTomorrowWidgets(appContext, skipId = manualWidgetId)
                        if (key != null) {
                            renderFinished(
                                appContext, manager, manualWidgetId, PrefManager.MODE_TOMORROW,
                                if (plan != null) RefreshState.DONE else RefreshState.FAILED
                            )
                        }
                    }
                } finally {
                    if (key != null) releaseJob(key, self)
                }
            }

            nextPlanJob = job
            if (key != null) {
                refreshJobs[key] = job
                applyRefreshState(
                    appContext, RemoteViews(appContext.packageName, R.layout.widget_layout),
                    manager, manualWidgetId, RefreshState.LOADING
                )
            }
            job.start()
        }

        /** 取消在途的「明日计划」请求（离开该标签时调用，避免后台继续请求）。 */
        fun cancelNextDayPlan() {
            nextPlanJob?.cancel()
            nextPlanJob = null
        }

        /** 只重渲染处于「明日计划」模式、且「明日计划」当前没有刷新在跑的实例（skipId 由调用方自行渲染）。 */
        private fun rerenderTomorrowWidgets(appContext: Context, skipId: Int = -1) {
            try {
                val manager = AppWidgetManager.getInstance(appContext)
                manager.getAppWidgetIds(ComponentName(appContext, ShipWidget::class.java))
                    .forEach { id ->
                        if (id == skipId) return@forEach
                        if (refreshJobs.containsKey(JobKey(id, PrefManager.MODE_TOMORROW))) return@forEach
                        if (PrefManager.getPlanMode(appContext, id) == PrefManager.MODE_TOMORROW) {
                            val views = RemoteViews(appContext.packageName, R.layout.widget_layout)
                            applyRefreshState(appContext, views, manager, id, RefreshState.IDLE)
                        }
                    }
            } catch (e: Exception) {
                Log.e("ShipWidget", "rerenderTomorrowWidgets failed: ${e.message}")
            }
        }

        private fun releaseJob(key: JobKey, job: Job?) {
            if (job != null) refreshJobs.remove(key, job)
        }

        /** 该实例「当前模式」的刷新是否在跑——决定刷新按钮显示「刷新」还是「停止」。 */
        private fun isRefreshing(context: Context, widgetId: Int): Boolean {
            val mode = PrefManager.getPlanMode(context, widgetId)
            return if (mode == PrefManager.MODE_SALARY) {
                PrefManager.isSalarySyncing(context, widgetId)   // 工资同步由 WorkManager 执行
            } else {
                refreshJobs.containsKey(JobKey(widgetId, mode))
            }
        }

        /**
         * 某模式的刷新任务结束后重绘：实例仍停留在该模式才显示结果状态色；
         * 用户已切到别的模式，就按当前模式正常重绘，不把别的模式的结果状态画到当前界面上。
         */
        private fun renderFinished(
            context: Context,
            manager: AppWidgetManager,
            widgetId: Int,
            mode: String,
            state: RefreshState
        ) {
            if (PrefManager.getPlanMode(context, widgetId) == mode) {
                // 三个模式通用：记录结果（header 变绿/红）并安排 3 秒后恢复
                if (state == RefreshState.DONE || state == RefreshState.FAILED) {
                    showRefreshStatus(context.applicationContext, widgetId, mode, state)
                }
                applyRefreshState(
                    context, RemoteViews(context.packageName, R.layout.widget_layout),
                    manager, widgetId, state
                )
            } else {
                updateUI(context, manager, widgetId)
            }
        }

        /** 「全部」模式的刷新：只请求船舶数据。 */
        private fun refreshShips(
            context: Context,
            widgetId: Int,
            pendingResult: android.content.BroadcastReceiver.PendingResult?
        ) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val key = JobKey(widgetId, PrefManager.MODE_ALL)
            refreshJobs[key]?.cancel()
            clearVisualRefreshState(appContext, widgetId)

            applyRefreshState(
                appContext, RemoteViews(appContext.packageName, R.layout.widget_layout),
                manager, widgetId, RefreshState.LOADING
            )

            val job = GlobalScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                val self = coroutineContext[Job]
                try {
                    val response = withTimeoutOrNull(9_000L) { ShipRepository.fetchData(UUID) }
                    withContext(Dispatchers.Main) {
                        if (response != null) {
                            PrefManager.saveApiData(appContext, response)
                            PrefManager.saveLastUpdate(
                                appContext,
                                SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date())
                            )
                            releaseJob(key, self)
                            renderFinished(appContext, manager, widgetId, PrefManager.MODE_ALL, RefreshState.DONE)
                        } else {
                            releaseJob(key, self)
                            renderFinished(appContext, manager, widgetId, PrefManager.MODE_ALL, RefreshState.FAILED)
                        }
                    }
                } catch (e: Exception) {
                    if (e !is CancellationException) {
                        withContext(Dispatchers.Main) {
                            releaseJob(key, self)
                            renderFinished(appContext, manager, widgetId, PrefManager.MODE_ALL, RefreshState.FAILED)
                        }
                    }
                } finally {
                    releaseJob(key, self)
                    pendingResult?.finish()
                    Log.d("ShipWidget", "refreshShips finished id=$widgetId")
                }
            }
            refreshJobs[key] = job
            job.start()
        }

        /** 新一轮刷新开始：旧的结果状态色立即作废（随后的 LOADING 推送会把 header 恢复为默认背景）。 */
        private fun clearVisualRefreshState(appContext: Context, widgetId: Int) {
            refreshResults.remove(widgetId)
            cancelStatusClear(appContext, widgetId)
        }

        // ===================== 刷新结果反馈（header 背景：成功绿 / 失败红，3 秒后恢复）=====================

        private const val STATUS_SHOW_MS = 3_000L

        private class RefreshResult(val state: RefreshState, val atMs: Long, val mode: String)

        /** 每个组件实例最近一次「实时」刷新结果；只放内存，进程被回收后标志由闹钟兜底清除。 */
        private val refreshResults = java.util.concurrent.ConcurrentHashMap<Int, RefreshResult>()
        private val statusRunnables = java.util.concurrent.ConcurrentHashMap<Int, Runnable>()
        private val statusHandler = Handler(Looper.getMainLooper())

        /** 仍在 3 秒显示期内的刷新结果，否则返回 null（用 elapsedRealtime，不受改系统时间影响）。 */
        private fun currentStatus(widgetId: Int, mode: String): RefreshState? {
            val r = refreshResults[widgetId] ?: return null
            if (r.mode != mode) return null   // 3 秒内切到别的模式：不把状态色带过去
            return if (SystemClock.elapsedRealtime() - r.atMs < STATUS_SHOW_MS) r.state else null
        }

        private fun statusClearPendingIntent(context: Context, widgetId: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                widgetId * 100 + 63,
                Intent(context, ShipWidget::class.java).apply {
                    action = ACTION_CLEAR_REFRESH_STATUS
                    putExtra(EXTRA_WIDGET_ID, widgetId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        private fun cancelStatusClear(appContext: Context, widgetId: Int) {
            statusRunnables.remove(widgetId)?.let { statusHandler.removeCallbacks(it) }
            try {
                val alarm = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                alarm.cancel(statusClearPendingIntent(appContext, widgetId))
            } catch (e: Exception) {
                Log.e("ShipWidget", "cancel status alarm failed: ${e.message}")
            }
        }

        /** 刷新结束时调用：记录结果，并安排 3 秒后恢复 header 背景（Handler 准时，闹钟兜底）。 */
        private fun showRefreshStatus(appContext: Context, widgetId: Int, mode: String, state: RefreshState) {
            refreshResults[widgetId] = RefreshResult(state, SystemClock.elapsedRealtime(), mode)
            cancelStatusClear(appContext, widgetId)

            val runnable = Runnable {
                statusRunnables.remove(widgetId)
                hideRefreshStatus(appContext, widgetId)
            }
            statusRunnables[widgetId] = runnable
            statusHandler.postDelayed(runnable, STATUS_SHOW_MS)

            // 进程被系统回收时 Handler 会丢失，不精确闹钟保证之后仍会清除（可能晚几秒）。
            try {
                val alarm = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                alarm.set(
                    AlarmManager.ELAPSED_REALTIME,
                    SystemClock.elapsedRealtime() + STATUS_SHOW_MS + 3_000L,
                    statusClearPendingIntent(appContext, widgetId)
                )
            } catch (e: Exception) {
                Log.e("ShipWidget", "schedule status alarm failed: ${e.message}")
            }
        }

        /** 到点恢复 header 默认背景：只做局部更新，不重建列表、不触发列表刷新。 */
        fun hideRefreshStatus(context: Context, widgetId: Int) {
            val appContext = context.applicationContext
            refreshResults.remove(widgetId)
            cancelStatusClear(appContext, widgetId)
            try {
                val t: ITheme = if (ThemeUtils.isDarkMode(appContext)) WidgetTheme.Dark else WidgetTheme.Light
                val views = RemoteViews(appContext.packageName, R.layout.widget_layout)
                views.setInt(R.id.header_layout, "setBackgroundResource", t.HEADER_BG)
                AppWidgetManager.getInstance(appContext).partiallyUpdateAppWidget(widgetId, views)
            } catch (e: Exception) {
                Log.e("ShipWidget", "hideRefreshStatus failed: ${e.message}")
            }
        }

        fun updateUI(context: Context, manager: AppWidgetManager, widgetId: Int) {
            try {
                val views = RemoteViews(context.packageName, R.layout.widget_layout)
                val mode = PrefManager.getPlanMode(context, widgetId)

                // 任务仍在运行：刷新图标继续旋转；否则静止
                val state = if (isRefreshing(context, widgetId)) RefreshState.LOADING else RefreshState.IDLE
                applyRefreshState(context, views, manager, widgetId, state)
            } catch (e: Exception) {
                Log.e("ShipWidget", "updateUI failed: ${e.message}")
            }
        }
        /**
         * 把当前模式的列表数据一次性构建成 RemoteCollectionItems（Android 12+）。
         * 三种模式都走这里，复用各自工厂的 getViewAt。
         * 工资数据在 Room 里，必须在后台线程读取，所以工资模式切到 IO 线程执行。
         */
        @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
        private fun buildCollectionItems(
            context: Context, widgetId: Int, planMode: String
        ): RemoteViews.RemoteCollectionItems? {
            val factory: RemoteViewsService.RemoteViewsFactory = when (planMode) {
                PrefManager.MODE_TOMORROW -> NextDayPlanRemoteViewsFactory(context, widgetId)
                PrefManager.MODE_SALARY -> SalaryRemoteViewsFactory(context, widgetId)
                PrefManager.MODE_ALL -> ShipRemoteViewsFactory(context, widgetId)
                else -> return null
            }

            val build: () -> RemoteViews.RemoteCollectionItems = {
                factory.onCreate()
                factory.onDataSetChanged()
                Log.d("ShipWidget", "items mode=$planMode count=${factory.getCount()}")
                val version = SystemClock.elapsedRealtime()
                val builder = RemoteViews.RemoteCollectionItems.Builder()
                    .setHasStableIds(true)
                    .setViewTypeCount(4)
                for (i in 0 until factory.getCount()) {
                    builder.addItem(version * 1000L + i, factory.getViewAt(i))
                }
                factory.onDestroy()
                builder.build()
            }

            return try {
                if (planMode == PrefManager.MODE_SALARY) {
                    runBlocking(Dispatchers.IO) { build() }
                } else {
                    build()
                }
            } catch (e: Exception) {
                Log.e("ShipWidget", "buildCollectionItems failed: ${e.message}")
                null
            }
        }

        /**
         * 只重载列表数据（不改其它界面）。
         * 用于展开/折叠日期、自动折叠等"只有数据变了"的场合。
         * 新路径下数据放在更新里，所以不能再只靠 notify。
         */
        fun reloadListItems(context: Context, appWidgetId: Int) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val planMode = PrefManager.getPlanMode(appContext, appWidgetId)
                    val items = buildCollectionItems(appContext, appWidgetId, planMode)
                    if (items != null) {
                        val views = RemoteViews(appContext.packageName, R.layout.widget_layout)
                        views.setRemoteAdapter(R.id.list_view, items)
                        manager.partiallyUpdateAppWidget(appWidgetId, views)
                        return
                    }
                }
                manager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.list_view)
            } catch (e: Exception) {
                Log.e("ShipWidget", "reloadListItems failed: ${e.message}")
            }
        }

        fun applyRefreshState(
            context: Context,
            views: RemoteViews,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            state: RefreshState
        ) {
            try {
                val isLight = !ThemeUtils.isDarkMode(context)
                val filterKey = PrefManager.getWidgetFilter(context, appWidgetId)
                val planMode = PrefManager.getPlanMode(context, appWidgetId)
                
                // 应用基础主题
                applyTheme(views, isLight)
                // 明日计划：区域筛选与下拉菜单展开状态（均按 widget 实例独立保存）
                val tomorrow = planMode == PrefManager.MODE_TOMORROW
                val area = NextDayPlanArea.fromKey(PrefManager.getNextDayArea(context, appWidgetId))
                val areaMenuExpanded = planMode != PrefManager.MODE_SALARY &&
                    PrefManager.isAreaMenuExpanded(context, appWidgetId)
                // 「全部」模式菜单：仅非明日计划（即「全部」）模式下可能展开；与区域菜单互斥
                val modeMenuExpanded = PrefManager.isModeMenuExpanded(context, appWidgetId)
                // 应用分段控件状态（含视图模式：ALL / TOMORROW）
                applySegment(views, filterKey, planMode, area, areaMenuExpanded, modeMenuExpanded, isLight)
                // 应用「全部」模式菜单（仅「全部」模式下显示）
                applyModeMenu(views, planMode, modeMenuExpanded, isLight)
                // 应用区域下拉菜单（仅明日计划模式下显示）
                applyAreaMenu(views, planMode, areaMenuExpanded, if (tomorrow) area.label else filterKey, isLight)
                // 工资查询栏（仅「工资」模式显示）
                applySalaryBar(context, views, appWidgetId, planMode, isLight)

                // 空态文案随模式变化；明日计划请求失败时给出可读提示（保留上次成功数据）
                val planFailed = planMode == PrefManager.MODE_TOMORROW &&
                    PrefManager.isDayPlanFailed(context)
                views.setTextViewText(
                    R.id.tv_empty,
                    when {
                        planMode == PrefManager.MODE_SALARY -> salaryEmptyText(context, appWidgetId)
                        planMode != PrefManager.MODE_TOMORROW -> "暂无数据，请点击↺刷新"
                        planFailed -> "网络请求失败\n上次更新：${PrefManager.getDayPlanLastOk(context)}\n切换到「明日计划」可重试"
                        area == NextDayPlanArea.ALL -> "暂无明日计划"
                        else -> "暂无${area.label}计划"
                    }
                )

                val lastUpdateTime = PrefManager.getLastUpdate(context)
                val salaryLast = PrefManager.getSalaryLastSync(context)
                val dayPlanLastOk = PrefManager.getDayPlanLastOk(context)
                val timeNow = if (planMode == PrefManager.MODE_SALARY && salaryLast.isNotEmpty()) {
                    salaryLast
                } else if (planMode == PrefManager.MODE_TOMORROW && dayPlanLastOk.isNotEmpty()) {
                    dayPlanLastOk
                } else if (lastUpdateTime.isNotEmpty() && lastUpdateTime.contains(":")) {
                    lastUpdateTime.split(" ").last()
                } else {
                    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                }

                val t = if (isLight) WidgetTheme.Light else WidgetTheme.Dark

                // 刷新反馈只剩一个：刷新图标在刷新期间旋转。不再显示成功/失败/加载文字，也没有「停止」。
                val loading = state == RefreshState.LOADING
                views.setTextViewText(R.id.tv_timestamp, timeNow)
                views.setThemedTextColor(R.id.tv_timestamp, WC.TEXT_TIMESTAMP, !isLight)

                // 刷新结果：header 背景变色（成功绿 / 失败红），3 秒后由 hideRefreshStatus 恢复；
                // 刷新中不显示。默认背景已由上面的 applyTheme 设置。
                val status = if (!loading) currentStatus(appWidgetId, planMode) else null
                when (status) {
                    RefreshState.DONE ->
                        views.setInt(R.id.header_layout, "setBackgroundResource", R.drawable.bg_widget_header_ok)
                    RefreshState.FAILED ->
                        views.setInt(R.id.header_layout, "setBackgroundResource", R.drawable.bg_widget_header_fail)
                    else -> Unit
                }
                // 不再显示 ✔/✖ 文字标志
                views.setViewVisibility(R.id.tv_refresh_status, View.GONE)
                views.setViewVisibility(R.id.iv_refresh, if (loading) View.GONE else View.VISIBLE)
                views.setViewVisibility(R.id.pb_refresh, if (loading) View.VISIBLE else View.GONE)

                // 刷新按钮始终只绑定「刷新」；刷新中再点会在 onReceive 里被忽略
                val refreshIntent = Intent(context, ShipWidget::class.java).apply {
                    action = ACTION_REFRESH
                    putExtra(EXTRA_WIDGET_ID, appWidgetId)
                }
                val refreshPi = PendingIntent.getBroadcast(
                    context, appWidgetId, refreshIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                views.setOnClickPendingIntent(R.id.btn_refresh, refreshPi)

                // 设置快捷入口：「实时」「计划」「工资」三个模式都显示；刷新中也保持显示。
                // 点击只弹出设置小窗口（透明 Activity 承载弹窗），不显示主程序界面。
                val showSettings = true
                views.setViewVisibility(
                    R.id.btn_widget_settings,
                    if (showSettings) View.VISIBLE else View.GONE
                )
                if (showSettings) {
                    views.setThemedColorFilter(R.id.btn_widget_settings, WC.TEXT_SECONDARY, !isLight)
                    val openIntent = Intent(context, WidgetSettingsActivity::class.java).apply {
                        action = ACTION_OPEN_SETTINGS
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    }
                    views.setOnClickPendingIntent(
                        R.id.btn_widget_settings,
                        PendingIntent.getActivity(
                            context, appWidgetId * 100 + 70, openIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                    )
                }

                // seg_all：ALL 模式 -> 开关「全部 / 明日计划」模式菜单；
                //          TOMORROW 模式 -> 开关「区域」下拉菜单（均为纯 Widget 内嵌面板）
                bindModeMenuClick(context, views, appWidgetId)
                bindAreaButtonClick(context, views, appWidgetId)
                applyMenuDismissOverlay(context, views, appWidgetId, modeMenuExpanded || areaMenuExpanded)
                // 「全部」模式菜单项（全部 / 明日计划）
                bindModeMenuClicks(context, views, appWidgetId)
                // 港区 / 区域下拉菜单项（全部/外六/临港/太仓）：
                // 「全部」模式筛选船舶港区，「明日计划」模式筛选计划区域
                bindAreaMenuClicks(context, views, appWidgetId, planMode)

                // 列表适配器：按视图模式选用**不同**的数据源与布局（三条链路彻底分离）

                val serviceClass = when (planMode) {
                    PrefManager.MODE_TOMORROW -> NextDayPlanRemoteViewsService::class.java
                    PrefManager.MODE_SALARY -> SalaryRemoteViewsService::class.java
                    else -> ShipRemoteViewsService::class.java
                }
                val adapterToken = when (planMode) {
                    PrefManager.MODE_TOMORROW -> "T"
                    PrefManager.MODE_SALARY -> "S"
                    else -> "A"
                }
                val serviceIntent = Intent(context, serviceClass).apply {
                    putExtra(EXTRA_WIDGET_ID, appWidgetId)
                    data = Uri.fromParts("content", "$appWidgetId:$adapterToken", null)
                }
                // Android 12+：实时 / 计划把列表项直接放进同一次更新（RemoteCollectionItems），
                // 不再经过 RemoteViewsService，也不需要 notify。工资模式与 Android 12 以下仍走旧路径。
                var usedItems = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val items = buildCollectionItems(context, appWidgetId, planMode)
                    if (items != null) {
                        views.setRemoteAdapter(R.id.list_view, items)
                        usedItems = true
                    }
                }
                if (!usedItems) {
                    views.setRemoteAdapter(R.id.list_view, serviceIntent)
                }
                Log.d("ShipWidget", "adapter=${if (usedItems) "items" else "service"} mode=$planMode")
                views.setEmptyView(R.id.list_view, R.id.tv_empty)
                if (planMode == PrefManager.MODE_SALARY) bindSalaryRowTemplate(context, views, appWidgetId)

                Log.d("ShipWidget", "applyRefreshState id=$appWidgetId state=$state mode=$planMode")
                appWidgetManager.updateAppWidget(appWidgetId, views)
                // 只有旧路径（工资模式 / Android 12 以下）才需要通知列表重新加载
                if (!usedItems && state != RefreshState.LOADING) {
                    appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.list_view)
                }
                Log.d("ShipWidget", "updateAppWidget done id=$appWidgetId state=$state")
            } catch (e: Exception) {
                Log.e("ShipWidget", "applyRefreshState failed: ${e.message}")
            }
        }

        /**
         * 仅切换下拉菜单的展开/收起（局部更新）。
         *
         * 不调用 setRemoteAdapter / setEmptyView / notifyAppWidgetViewDataChanged，
         * 避免每次点菜单都让桌面重建整个列表（那会造成闪动和形变）。
         * 只更新：「全部 ▾/▲」标签文字、两个菜单面板及其点击绑定。
         */
        fun updateMenuOnly(context: Context, manager: AppWidgetManager, widgetId: Int) {
            try {
                val isLight = !ThemeUtils.isDarkMode(context)
                val filterKey = PrefManager.getWidgetFilter(context, widgetId)
                val planMode = PrefManager.getPlanMode(context, widgetId)
                val tomorrow = planMode == PrefManager.MODE_TOMORROW
                val area = NextDayPlanArea.fromKey(PrefManager.getNextDayArea(context, widgetId))
                val areaMenuExpanded = planMode != PrefManager.MODE_SALARY &&
                    PrefManager.isAreaMenuExpanded(context, widgetId)
                val modeMenuExpanded = PrefManager.isModeMenuExpanded(context, widgetId)

                val views = RemoteViews(context.packageName, R.layout.widget_layout)
                applySegment(views, filterKey, planMode, area, areaMenuExpanded, modeMenuExpanded, isLight)
                applyModeMenu(views, planMode, modeMenuExpanded, isLight)
                applyAreaMenu(views, planMode, areaMenuExpanded, if (tomorrow) area.label else filterKey, isLight)
                bindModeMenuClick(context, views, widgetId)
                bindAreaButtonClick(context, views, widgetId)
                applyMenuDismissOverlay(context, views, widgetId, modeMenuExpanded || areaMenuExpanded)
                bindModeMenuClicks(context, views, widgetId)
                bindAreaMenuClicks(context, views, widgetId, planMode)

                manager.partiallyUpdateAppWidget(widgetId, views)
            } catch (e: Exception) {
                Log.e("ShipWidget", "updateMenuOnly failed: ${e.message}")
            }
        }

        // ===================== 「工资」 =====================

        private fun salaryEmptyText(context: Context, widgetId: Int): String {
            if (!SalaryCredentials.isConfigured(context)) {
                return "${SalaryCredentials.NEED_PARAMS_HINT}\n请打开应用 → 右上角设置 → 工资账号"
            }
            val err = PrefManager.getSalaryLastError(context)
            val q = PrefManager.getSalaryQuery(context, widgetId)
            return if (err.isNotEmpty()) "工资同步失败：$err\n点击刷新重试"
            else "${q.label()}暂无工资数据\n点击刷新同步"
        }

        /** 工资查询栏：翻月/翻日、当前查询标签、显示/隐藏金额。不访问数据库（可能在主线程调用）。 */
        fun applySalaryBar(
            context: Context,
            views: RemoteViews,
            appWidgetId: Int,
            planMode: String,
            isLight: Boolean
        ) {
            try {
                val salary = planMode == PrefManager.MODE_SALARY
                views.setViewVisibility(R.id.salary_bar, if (salary) View.VISIBLE else View.GONE)
                if (!salary) return

                val t = if (isLight) WidgetTheme.Light else WidgetTheme.Dark
                val q = PrefManager.getSalaryQuery(context, appWidgetId)
                val hidden = PrefManager.isSalaryHidden(context, appWidgetId)

                views.setTextViewText(R.id.salary_month_label, "${q.label()} ▾")
                views.setThemedTextColor(R.id.salary_month_label, WC.TEXT_PRIMARY, !isLight)
                views.setInt(R.id.salary_month_label, "setBackgroundResource", t.SEG_CONTAINER_BG)

                val canPrev = q.shifted(-1) != null
                val canNext = q.shifted(1) != null
                views.setThemedTextColor(R.id.salary_prev, if (canPrev) WC.TEXT_PRIMARY else WC.TEXT_SECONDARY, !isLight)
                views.setThemedTextColor(R.id.salary_next, if (canNext) WC.TEXT_PRIMARY else WC.TEXT_SECONDARY, !isLight)

                views.setTextViewText(R.id.salary_eye, if (hidden) "显示" else "隐藏")
                views.setThemedTextColor(R.id.salary_eye, WC.SEG_ACTIVE_TEXT, !isLight)
                views.setInt(R.id.salary_eye, "setBackgroundResource", t.SEG_ACTIVE_BG)

                fun pi(code: Int, build: Intent.() -> Unit): PendingIntent =
                    PendingIntent.getBroadcast(
                        context, appWidgetId * 100 + code,
                        Intent(context, ShipWidget::class.java).apply {
                            putExtra(EXTRA_WIDGET_ID, appWidgetId)
                            build()
                        },
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )

                views.setOnClickPendingIntent(R.id.salary_prev, pi(50) {
                    action = ACTION_SALARY_NAV; putExtra(EXTRA_SALARY_DELTA, -1)
                })
                views.setOnClickPendingIntent(R.id.salary_next, pi(51) {
                    action = ACTION_SALARY_NAV; putExtra(EXTRA_SALARY_DELTA, 1)
                })
                views.setOnClickPendingIntent(
                    R.id.salary_month_label,
                    PendingIntent.getActivity(
                        context, appWidgetId * 100 + 53,
                        Intent(context, SalaryPickerActivity::class.java)
                            .putExtra(EXTRA_WIDGET_ID, appWidgetId),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                )
                views.setOnClickPendingIntent(R.id.salary_eye, pi(52) {
                    action = ACTION_SALARY_TOGGLE_HIDE
                })
            } catch (e: Exception) {
                Log.e("ShipWidget", "applySalaryBar failed: ${e.message}")
            }
        }

        /** 列表行点击模板：日期行通过 fillInIntent 带上日期。模板需要 MUTABLE（且必须是显式 Intent）。 */
        private fun bindSalaryRowTemplate(context: Context, views: RemoteViews, appWidgetId: Int) {
            val template = Intent(context, ShipWidget::class.java).apply {
                action = ACTION_SALARY_TOGGLE_DAY
                putExtra(EXTRA_WIDGET_ID, appWidgetId)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            views.setPendingIntentTemplate(
                R.id.list_view,
                PendingIntent.getBroadcast(context, appWidgetId * 100 + 59, template, flags)
            )
        }

        /** 仅刷新工资查询栏 + 列表数据（翻月、显示/隐藏金额用），不重建适配器。 */
        fun refreshSalaryView(context: Context, manager: AppWidgetManager, widgetId: Int) {
            try {
                val views = RemoteViews(context.packageName, R.layout.widget_layout)
                val isLight = !ThemeUtils.isDarkMode(context)
                applySalaryBar(context, views, widgetId, PrefManager.MODE_SALARY, isLight)
                var usedItems = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val items = buildCollectionItems(context, widgetId, PrefManager.MODE_SALARY)
                    if (items != null) {
                        views.setRemoteAdapter(R.id.list_view, items)
                        usedItems = true
                    }
                }
                manager.partiallyUpdateAppWidget(widgetId, views)
                if (!usedItems) manager.notifyAppWidgetViewDataChanged(widgetId, R.id.list_view)
            } catch (e: Exception) {
                Log.e("ShipWidget", "refreshSalaryView failed: ${e.message}")
            }
        }
        // ===================== 工资：展开的日期无操作自动折叠 =====================

        /** 每个组件实例一个待执行的折叠任务：Handler 负责准时，AlarmManager 负责进程被回收后的兜底。 */
        private val salaryCollapseRunnables = java.util.concurrent.ConcurrentHashMap<Int, Runnable>()
        private val salaryCollapseHandler = Handler(Looper.getMainLooper())

        private fun salaryCollapsePendingIntent(context: Context, widgetId: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                widgetId * 100 + 62,
                Intent(context, ShipWidget::class.java).apply {
                    action = ACTION_SALARY_AUTO_COLLAPSE
                    putExtra(EXTRA_WIDGET_ID, widgetId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        /**
         * 记录一次「工资界面的操作」，并按需重新计时：
         * 有展开的日期 → 此后 15 秒内再无操作就自动折叠；没有展开项 → 取消计时。
         * 查询方式为「按日期」时那一天本来就固定展开，不参与自动折叠。
         */
        fun scheduleSalaryAutoCollapse(context: Context, widgetId: Int) {
            val appContext = context.applicationContext
            PrefManager.markSalaryActivity(appContext, widgetId)
            cancelSalaryAutoCollapse(appContext, widgetId)

            val query = PrefManager.getSalaryQuery(appContext, widgetId)
            if (!salaryHasExpanded(appContext, widgetId, query)) return
            startSalaryCollapseTimer(appContext, widgetId, SalaryConfig.AUTO_COLLAPSE_MS)
        }

        /**
         * 当前是否有明细处于展开态：
         * 「按日」查询的那一天默认展开，只要没被手动收起就算展开；其余查询看 expandedSet。
         */
        private fun salaryHasExpanded(ctx: Context, widgetId: Int, query: SalaryQuery): Boolean =
            if (query.type == SalaryQueryType.DAY)
                PrefManager.getSalaryCollapsedDays(ctx, widgetId).isEmpty()
            else
                PrefManager.getSalaryExpandedDays(ctx, widgetId).isNotEmpty()

        private fun startSalaryCollapseTimer(appContext: Context, widgetId: Int, delayMs: Long) {
            // 第一重：Handler，进程存活时最准时
            val runnable = Runnable {
                salaryCollapseRunnables.remove(widgetId)
                performSalaryAutoCollapse(appContext, widgetId)
            }
            salaryCollapseRunnables[widgetId] = runnable
            salaryCollapseHandler.postDelayed(runnable, delayMs)

            // 第二重：AlarmManager 兜底，不精确闹钟，不需要额外权限，也不唤醒设备。
            // 进程被系统回收时 Handler 会丢失，闹钟保证之后仍会触发（可能晚几秒到十几秒）。
            try {
                val alarm = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                alarm.set(
                    AlarmManager.ELAPSED_REALTIME,
                    SystemClock.elapsedRealtime() + delayMs + 3_000L,
                    salaryCollapsePendingIntent(appContext, widgetId)
                )
            } catch (e: Exception) {
                Log.e("ShipWidget", "schedule collapse alarm failed: ${e.message}")
            }
        }

        fun cancelSalaryAutoCollapse(context: Context, widgetId: Int) {
            val appContext = context.applicationContext
            salaryCollapseRunnables.remove(widgetId)?.let { salaryCollapseHandler.removeCallbacks(it) }
            try {
                val alarm = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                alarm.cancel(salaryCollapsePendingIntent(appContext, widgetId))
            } catch (e: Exception) {
                Log.e("ShipWidget", "cancel collapse alarm failed: ${e.message}")
            }
        }

        /** 计时到点（Handler 或闹钟触发）：确认确实已 ≥15 秒无操作，再折叠。 */
        fun performSalaryAutoCollapse(context: Context, widgetId: Int) {
            val appContext = context.applicationContext
            val query = PrefManager.getSalaryQuery(appContext, widgetId)
            if (!salaryHasExpanded(appContext, widgetId, query)) return

            val idle = System.currentTimeMillis() - PrefManager.getSalaryLastActionMs(appContext, widgetId)
            if (idle < SalaryConfig.AUTO_COLLAPSE_MS - 500L) {
                // 计时期间又有过操作（例如旧闹钟迟到）：只补足剩余时间
                cancelSalaryAutoCollapse(appContext, widgetId)
                startSalaryCollapseTimer(appContext, widgetId, SalaryConfig.AUTO_COLLAPSE_MS - idle)
                return
            }

            // 「按日」查询：默认展开的那一天改为标记折叠；其余查询：清空展开集合
            if (query.type == SalaryQueryType.DAY) {
                PrefManager.collapseSalaryDay(appContext, widgetId, query.value)
            } else {
                PrefManager.clearSalaryExpandedDays(appContext, widgetId)
            }
            cancelSalaryAutoCollapse(appContext, widgetId)
            // 只有当前正在看「工资」时才需要刷新列表；否则只清状态，下次进入时已是折叠的
            if (PrefManager.getPlanMode(appContext, widgetId) == PrefManager.MODE_SALARY) {
                reloadListItems(appContext, widgetId)
            }
        }
        /**
         * 工资同步入口（独立于船舶 / 明日计划刷新），实际工作交给 WorkManager 执行：
         * 进程被系统回收后任务会自动恢复，补整月这类较长的同步不会半途丢失。
         *  · manual=true（点刷新 / 进入工资模式）：直接入队；
         *  · manual=false（翻月 / 选择器）：先在后台查一下目标范围是否已有数据，没有才入队，
         *    避免无谓的重绘和后台任务。
         * 「正在同步」用 [PrefManager.markSalarySyncing] 标记，刷新按钮据此显示「停止」。
         */
        fun refreshSalary(context: Context, widgetId: Int, manual: Boolean) {
            val appContext = context.applicationContext
            if (PrefManager.isSalarySyncing(appContext, widgetId)) return
            // 没填工资账号（OPENID / UNIONID）：不入队同步任务，也不弹提示（空态文案会说明）。
            if (!SalaryCredentials.isConfigured(appContext)) return
            if (manual) {
                enqueueSalarySync(appContext, widgetId, manual = true)
                return
            }
            GlobalScope.launch(Dispatchers.IO) {
                try {
                    val range = PrefManager.getSalaryQuery(appContext, widgetId).dateRange()
                        ?: return@launch
                    val hasData = SalaryRepository.dao(appContext)
                        .queriedDatesBetween(range.first.toString(), range.second.toString())
                        .isNotEmpty()
                    if (!hasData) {
                        withContext(Dispatchers.Main) {
                            if (!PrefManager.isSalarySyncing(appContext, widgetId)) {
                                enqueueSalarySync(appContext, widgetId, manual = false)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e("ShipWidget", "refreshSalary precheck failed: ${e.message}")
                }
            }
        }

        private fun enqueueSalarySync(appContext: Context, widgetId: Int, manual: Boolean) {
            val request = OneTimeWorkRequestBuilder<SalarySyncWorker>()
                .setInputData(
                    workDataOf(
                        SalarySyncWorker.KEY_WIDGET_ID to widgetId,
                        SalarySyncWorker.KEY_MANUAL to manual
                    )
                )
                .build()
            PrefManager.markSalarySyncing(appContext, widgetId, request.id.toString())
            clearVisualRefreshState(appContext, widgetId)
            // REPLACE：只有在"没有在跑的同步"时才会走到这里，若残留一个失效的旧任务，直接顶替掉
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                SalarySyncWorker.uniqueName(widgetId), ExistingWorkPolicy.REPLACE, request
            )
            applyRefreshState(
                appContext, RemoteViews(appContext.packageName, R.layout.widget_layout),
                AppWidgetManager.getInstance(appContext), widgetId, RefreshState.LOADING
            )
        }

        /**
         * 工资同步的实际工作，由 [SalarySyncWorker] 在 WorkManager 中调用（不要直接在界面线程调用）。
         *  · manual=true：先同步「日常窗口」（本月 1 日~今天 + 最近 N 天），再补查当前查看的范围；
         *    查看范围已被日常窗口覆盖时不重复请求；
         *  · manual=false：只补查当前查看的范围。
         * 结束时先清掉「正在同步」标记再重绘，保证按钮回到「刷新」。
         */
        suspend fun runSalarySync(appContext: Context, widgetId: Int, manual: Boolean, token: String) {
            val manager = AppWidgetManager.getInstance(appContext)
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
                    val state = when {
                        ran.isEmpty() && manual -> RefreshState.IDLE
                        ok -> if (manual) RefreshState.DONE else RefreshState.IDLE
                        else -> RefreshState.FAILED
                    }
                    renderFinished(appContext, manager, widgetId, PrefManager.MODE_SALARY, state)
                }
            } catch (e: CancellationException) {
                throw e   // 用户点了「停止」或任务被替换：界面已由停止逻辑复位
            } catch (e: Exception) {
                Log.e("ShipWidget", "runSalarySync failed: ${e.message}")
                withContext(Dispatchers.Main) {
                    PrefManager.saveSalaryLastError(appContext, "网络或解析错误")
                    PrefManager.clearSalarySyncing(appContext, widgetId, token)
                    renderFinished(appContext, manager, widgetId, PrefManager.MODE_SALARY, RefreshState.FAILED)
                }
            }
        }

        fun applyTheme(
            views: RemoteViews,
            isLight: Boolean
        ) {
            try {
                val t: ITheme = if (isLight) WidgetTheme.Light else WidgetTheme.Dark
                // 圆角只能用 drawable：RemoteViews 不支持裁剪内容（无 clipToOutline），
                // 用 setBackgroundColor 会把圆角重新涂成直角。
                // 圆角半径见 @dimen/radius_widget_root；root 的左右 padding 必须 >= 该半径，
                // 否则 ListView 的行会顶掉四角（见 widget_layout.xml）。
                views.setInt(R.id.root_layout, "setBackgroundResource", t.ROOT_BG)
                views.setInt(R.id.header_layout, "setBackgroundResource", t.HEADER_BG)
                views.setThemedTextColor(R.id.tv_timestamp, WC.TEXT_TIMESTAMP, !isLight)

                views.setInt(R.id.main_divider, "setBackgroundResource", R.drawable.bg_w_divider)
            } catch (e: Exception) {
                Log.e("ShipWidget", "applyTheme failed: ${e.message}")
            }
        }

        fun applySegment(
            views: RemoteViews,
            selectedKey: String,
            planMode: String,
            area: NextDayPlanArea,
            areaMenuExpanded: Boolean,
            modeMenuExpanded: Boolean,
            isLight: Boolean
        ) {
            try {
                val t = if (isLight) WidgetTheme.Light else WidgetTheme.Dark
                val tomorrow = planMode == PrefManager.MODE_TOMORROW
                val salary = planMode == PrefManager.MODE_SALARY

                // seg_all：视图模式入口。「全部 / 明日计划 / 工资」三个模式下都是它，
                // 始终用高亮底色；点击展开/收起模式菜单。
                val segAllText = when {
                    salary -> "工资"
                    else -> if (tomorrow) "计划" else "实时"
                }

                views.setTextViewText(R.id.seg_all, segAllText)

                views.setImageViewResource(
                    R.id.seg_all_arrow,
                    if (modeMenuExpanded) R.drawable.ic_arrow_up
                    else R.drawable.ic_arrow_down
                )
                views.setTextViewText(R.id.seg_all, segAllText)

                // seg_area：「全部」与「明日计划」模式显示（工资模式隐藏），位于模式标签右侧。
                //  · 全部      -> 显示当前港区筛选（全部/外六/临港/太仓），点击展开下拉菜单
                //  · 明日计划  -> 显示当前计划区域（全部/外六/临港/太仓），点击展开下拉菜单
                // 已选了具体港区/区域时用高亮底色提示"正在筛选"。
                if (salary) {
                    views.setViewVisibility(R.id.seg_area_container, View.GONE)
                } else {
                    val currentLabel = if (tomorrow) area.label else selectedKey
                    val filtered = currentLabel != NextDayPlanArea.ALL.label
                    views.setViewVisibility(R.id.seg_area_container, View.VISIBLE)

                    views.setTextViewText(
                        R.id.seg_area,
                        currentLabel
                    )

                    views.setImageViewResource(
                        R.id.seg_area_arrow,
                        if (areaMenuExpanded) R.drawable.ic_arrow_up
                        else R.drawable.ic_arrow_down
                    )

                }
            } catch (e: Exception) {
                Log.e("ShipWidget", "applySegment failed: ${e.message}")
            }
        }

        /**
         * 「全部」模式菜单：紧贴「全部」标签正下方展开的面板（RemoteViews 内嵌，非 Dialog /
         * PopupWindow），由布局流决定位置，不使用任何固定坐标。
         *
         * 只有「全部」模式才可能显示；收起时 GONE，完全不影响原有布局。
         * 当前选中模式用「底色高亮 + ✓」双重标识。与「明日计划」区域菜单互斥。
         */
        fun applyModeMenu(
            views: RemoteViews,
            planMode: String,
            expanded: Boolean,
            isLight: Boolean
        ) {
            try {
                if (!expanded) {
                    views.setViewVisibility(R.id.mode_menu_panel, View.GONE)
                    return
                }
                val t = if (isLight) WidgetTheme.Light else WidgetTheme.Dark
                views.setViewVisibility(R.id.mode_menu_panel, View.VISIBLE)
                views.setInt(R.id.mode_menu_panel, "setBackgroundResource", t.AREA_MENU_BG)

                modeItems.forEach { (id, itemMode) ->
                    val active = itemMode == planMode
                    val label = when (itemMode) {
                        PrefManager.MODE_TOMORROW -> "计划"
                        PrefManager.MODE_SALARY -> "工资"
                        else -> "实时"
                    }
                    // 当前项：文字 + 对号；不再有彩色胶囊底色
                    views.setTextViewText(id, if (active) "$label ✓" else label)
                    views.setThemedTextColor(id, WC.MENU_ITEM, !isLight)
                }
            } catch (e: Exception) {
                Log.e("ShipWidget", "applyModeMenu failed: ${e.message}")
            }
        }

        /**
         * 「明日计划」区域下拉菜单：紧贴标签栏正下方展开的面板（RemoteViews 内嵌，非 Dialog）。
         *
         * 只有 TOMORROW 模式才可能显示；收起时 GONE，完全不影响原有布局。
         * 当前选中项用「文字 + ✓」标识。
         */
        fun applyAreaMenu(
            views: RemoteViews,
            planMode: String,
            expanded: Boolean,
            activeLabel: String,
            isLight: Boolean
        ) {
            try {
                if (planMode == PrefManager.MODE_SALARY || !expanded) {
                    views.setViewVisibility(R.id.area_menu_panel, View.GONE)
                    return
                }
                val t = if (isLight) WidgetTheme.Light else WidgetTheme.Dark
                views.setViewVisibility(R.id.area_menu_panel, View.VISIBLE)
                views.setInt(R.id.area_menu_panel, "setBackgroundResource", t.AREA_MENU_BG)

                areaItems.forEach { (id, itemArea) ->
                    val active = itemArea.label == activeLabel
                    // 当前项：文字 + 对号；不再有彩色胶囊底色
                    views.setTextViewText(id, if (active) "${itemArea.label} ✓" else itemArea.label)
                    views.setThemedTextColor(id, WC.MENU_ITEM, !isLight)
                }
            } catch (e: Exception) {
                Log.e("ShipWidget", "applyAreaMenu failed: ${e.message}")
            }
        }

        /**
         * seg_all 点击行为（widget 内嵌面板，不弹 Activity、不依赖屏幕坐标）：
         * 三个模式（全部 / 明日计划 / 工资）下都是开关模式菜单（mode_menu_panel）；
         * 「明日计划」的区域下拉由右侧的 seg_area 负责，见 [bindAreaButtonClick]。
         * 用 requestCode 区分不同 widget 的 PendingIntent，避免被系统合并。
         */
        fun bindModeMenuClick(
            context: Context,
            views: RemoteViews,
            appWidgetId: Int
        ) {
            try {
                val intent = Intent(context, ShipWidget::class.java).apply {
                    this.action = ACTION_TOGGLE_MODE_MENU
                    putExtra(EXTRA_WIDGET_ID, appWidgetId)
                }
                val pi = PendingIntent.getBroadcast(
                    context,
                    appWidgetId * 10 + 8,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                views.setOnClickPendingIntent(R.id.seg_all_container, pi)
            } catch (e: Exception) {
                Log.e("ShipWidget", "bindModeMenuClick failed: ${e.message}")
            }
        }

        /**
         * 菜单展开时的透明点击层：有任何菜单展开才显示；点击它（即点击任何非菜单区域）收起所有菜单。
         * 按产品决定：菜单展开时点「刷新」等按钮，只收起菜单，不执行该按钮的动作。
         * 注意：桌面组件收不到"点组件外面"的事件，那种情况菜单会保留到下一次点击组件。
         */
        fun applyMenuDismissOverlay(
            context: Context,
            views: RemoteViews,
            appWidgetId: Int,
            anyMenuExpanded: Boolean
        ) {
            try {
                views.setViewVisibility(
                    R.id.menu_dismiss_overlay,
                    if (anyMenuExpanded) View.VISIBLE else View.GONE
                )
                val intent = Intent(context, ShipWidget::class.java).apply {
                    action = ACTION_DISMISS_MENUS
                    putExtra(EXTRA_WIDGET_ID, appWidgetId)
                }
                views.setOnClickPendingIntent(
                    R.id.menu_dismiss_overlay,
                    PendingIntent.getBroadcast(
                        context,
                        appWidgetId * 100 + 61,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                )
            } catch (e: Exception) {
                Log.e("ShipWidget", "applyMenuDismissOverlay failed: ${e.message}")
            }
        }

        /** seg_area（「明日计划」右侧的区域按钮）点击：开关区域下拉菜单。纯 UI 状态，不联网。 */
        fun bindAreaButtonClick(
            context: Context,
            views: RemoteViews,
            appWidgetId: Int
        ) {
            try {
                val intent = Intent(context, ShipWidget::class.java).apply {
                    action = ACTION_TOGGLE_AREA_MENU
                    putExtra(EXTRA_WIDGET_ID, appWidgetId)
                }
                val pi = PendingIntent.getBroadcast(
                    context,
                    appWidgetId * 100 + 60,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                views.setOnClickPendingIntent(R.id.seg_area_container, pi)
            } catch (e: Exception) {
                Log.e("ShipWidget", "bindAreaButtonClick failed: ${e.message}")
            }
        }

        /** 「全部」模式菜单项点击：切换视图模式（全部 / 明日计划 / 工资），随后收起菜单。 */
        fun bindModeMenuClicks(
            context: Context,
            views: RemoteViews,
            appWidgetId: Int
        ) {
            try {
                modeItems.forEachIndexed { index, (id, mode) ->
                    val intent = Intent(context, ShipWidget::class.java).apply {
                        action = ACTION_MODE_SELECT
                        putExtra(EXTRA_WIDGET_ID, appWidgetId)
                        putExtra(EXTRA_MODE_KEY, mode)
                    }
                    val pi = PendingIntent.getBroadcast(
                        context,
                        appWidgetId * 100 + 40 + index,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    views.setOnClickPendingIntent(id, pi)
                }
            } catch (e: Exception) {
                Log.e("ShipWidget", "bindModeMenuClicks failed: ${e.message}")
            }
        }

        /** 区域下拉菜单项点击：切换本地区域筛选（全部 / 外六 / 临港 / 太仓）。不发网络请求。 */
        fun bindAreaMenuClicks(
            context: Context,
            views: RemoteViews,
            appWidgetId: Int,
            planMode: String
        ) {
            try {
                // 同一个下拉面板服务两个模式：
                //  · 「明日计划」：选择的是计划区域（ACTION_AREA_FILTER，存 next_day_area）
                //  · 其他（全部）：选择的是船舶港区筛选（ACTION_FILTER，存 filter）
                val tomorrow = planMode == PrefManager.MODE_TOMORROW
                areaItems.forEachIndexed { index, (id, area) ->
                    val intent = Intent(context, ShipWidget::class.java).apply {
                        if (tomorrow) {
                            action = ACTION_AREA_FILTER
                            putExtra(EXTRA_AREA_KEY, area.key)
                        } else {
                            action = ACTION_FILTER
                            putExtra(EXTRA_FILTER_KEY, area.label)
                        }
                        putExtra(EXTRA_WIDGET_ID, appWidgetId)
                    }
                    val pi = PendingIntent.getBroadcast(
                        context,
                        appWidgetId * 100 + 20 + index,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    views.setOnClickPendingIntent(id, pi)
                }
            } catch (e: Exception) {
                Log.e("ShipWidget", "bindAreaMenuClicks failed: ${e.message}")
            }
        }
    }

    /**
     * 组件被移除：取消该实例在途的刷新 / 工资同步任务，并清掉它按 widgetId 保存的全部偏好，
     * 避免残留数据和后台任务一直累积。
     */
    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        val appContext = context.applicationContext
        val workManager = WorkManager.getInstance(appContext)
        appWidgetIds.forEach { id ->
            refreshJobs.keys.filter { it.widgetId == id }.forEach { key ->
                refreshJobs.remove(key)?.cancel()
            }
            workManager.cancelUniqueWork(SalarySyncWorker.uniqueName(id))
            cancelSalaryAutoCollapse(appContext, id)
            refreshResults.remove(id)
            cancelStatusClear(appContext, id)
            PrefManager.clearWidgetData(appContext, id)
        }
    }

    /** 最后一个组件被移除：停止后台请求。 */
    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        cancelNextDayPlan()
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle?
    ) {
        super.onAppWidgetOptionsChanged(context, manager, appWidgetId, newOptions)
        // 桌面调整大小等时重新推送一次。
        // 注意：切换深浅色不一定会走到这里，所以颜色不能依赖它——
        // 文字色用成对颜色（setThemedTextColor），背景用 drawable，由桌面在应用时按主题解析。
        updateUI(context, manager, appWidgetId)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { updateUI(context, manager, it) }
        // 新增实例若正处于「明日计划」且尚无缓存，补拉一次，避免空白
        if (ids.any { PrefManager.getPlanMode(context, it) == PrefManager.MODE_TOMORROW }
            && !PrefManager.hasNextDayPlan(context)
        ) {
            refreshNextDayPlan(context)
        }
    }


    override fun onReceive(context: Context, intent: Intent) {
        try {
            super.onReceive(context, intent)
            val widgetId = intent.getIntExtra(EXTRA_WIDGET_ID, -1)
            Log.d("ShipWidget", "onReceive action=${intent.action} id=$widgetId mode=${intent.getStringExtra(EXTRA_MODE_KEY)} filter=${intent.getStringExtra(EXTRA_FILTER_KEY)} area=${intent.getStringExtra(EXTRA_AREA_KEY)}")

            when (intent.action) {
                ACTION_REFRESH -> {
                    // 刷新中再点无效（已取消「停止」）
                    if (widgetId != -1 && !isRefreshing(context, widgetId)) {
                        // 三个模式各自独立：点「刷新」只执行当前模式自己的数据任务
                        when (PrefManager.getPlanMode(context, widgetId)) {
                            PrefManager.MODE_SALARY -> {
                                refreshSalary(context, widgetId, manual = true)
                                scheduleSalaryAutoCollapse(context, widgetId)
                            }
                            PrefManager.MODE_TOMORROW -> refreshNextDayPlan(context, widgetId)
                            else -> refreshShips(context, widgetId, goAsync())
                        }
                    }
                }
                ACTION_FILTER -> {
                    val filterKey = intent.getStringExtra(EXTRA_FILTER_KEY)
                    if (widgetId != -1 && filterKey != null) {
                        PrefManager.saveWidgetFilter(context, widgetId, filterKey)
                        PrefManager.setAreaMenuExpanded(context, widgetId, false)
                        updateUI(context, AppWidgetManager.getInstance(context), widgetId)
                    }
                }
                ACTION_MODE_SELECT -> {
                    // 切换模式只改变显示，不自动刷新数据
                    val mode = intent.getStringExtra(EXTRA_MODE_KEY)

                    if (widgetId != -1 && mode != null) {
                        PrefManager.savePlanMode(context, widgetId, mode)

                        // 两个菜单互斥：切模式时一并收起
                        PrefManager.setModeMenuExpanded(context, widgetId, false)
                        PrefManager.setAreaMenuExpanded(context, widgetId, false)

                        updateUI(
                            context,
                            AppWidgetManager.getInstance(context),
                            widgetId
                        )

                        // 离开「明日计划」时，取消尚未完成的请求
                        // 但切换到任何模式都不主动发起新的网络请求
                        if (mode != PrefManager.MODE_TOMORROW) {
                            cancelNextDayPlan()
                        }
                    }
                }
                ACTION_TOGGLE_MODE_MENU -> {
                    // 点击「全部」标签：展开/收起「全部 / 明日计划」模式菜单（Tab 下方内嵌面板）。
                    // 纯 UI 状态切换 —— 不请求网络、不改动已获取的数据。
                    if (widgetId != -1) {
                        val expanded = PrefManager.isModeMenuExpanded(context, widgetId)
                        val next = !expanded
                        PrefManager.setModeMenuExpanded(context, widgetId, next)
                        // 互斥：展开「全部」菜单时收起「明日计划」区域菜单
                        if (next) PrefManager.setAreaMenuExpanded(context, widgetId, false)
                        updateMenuOnly(context, AppWidgetManager.getInstance(context), widgetId)
                    }
                }
                ACTION_TOGGLE_AREA_MENU -> {
                    // 点击区域按钮（seg_area）：展开/收起港区 / 区域下拉菜单（「全部」「明日计划」模式）。
                    // 纯 UI 状态切换 —— 不请求网络、不改动已获取的数据。
                    if (widgetId != -1) {
                        val expanded = PrefManager.isAreaMenuExpanded(context, widgetId)
                        val next = !expanded
                        PrefManager.setAreaMenuExpanded(context, widgetId, next)
                        // 互斥：展开区域菜单时收起「全部」模式菜单
                        if (next) PrefManager.setModeMenuExpanded(context, widgetId, false)
                        updateMenuOnly(context, AppWidgetManager.getInstance(context), widgetId)
                    }
                }
                ACTION_AREA_FILTER -> {
                    // 选择「全部/太仓/临港/外六」：只写偏好 + 收起菜单 + 本地重渲染。
                    // **不重新请求 /DayPlan/Next**（数据已在缓存里，仅做本地过滤）
                    val areaKey = intent.getStringExtra(EXTRA_AREA_KEY)
                    if (widgetId != -1 && areaKey != null) {
                        PrefManager.saveNextDayArea(context, widgetId, areaKey)
                        PrefManager.setAreaMenuExpanded(context, widgetId, false)
                        updateUI(context, AppWidgetManager.getInstance(context), widgetId)
                    }
                }
                ACTION_DISMISS_MENUS -> {
                    if (widgetId != -1) {
                        PrefManager.setModeMenuExpanded(context, widgetId, false)
                        PrefManager.setAreaMenuExpanded(context, widgetId, false)
                        updateMenuOnly(context, AppWidgetManager.getInstance(context), widgetId)
                    }
                }
                ACTION_SALARY_AUTO_COLLAPSE -> {
                    // 定时器到点：展开的日期已无操作 15 秒，自动折叠
                    if (widgetId != -1) performSalaryAutoCollapse(context, widgetId)
                }
                ACTION_CLEAR_REFRESH_STATUS -> {
                    // 刷新结果状态色到点（3 秒）：恢复 header 默认背景
                    if (widgetId != -1) hideRefreshStatus(context, widgetId)
                }
                ACTION_SALARY_NAV -> {
                    // 翻月 / 翻日：改查询条件，刷新查询栏与列表；目标范围无数据时自动补查
                    val delta = intent.getIntExtra(EXTRA_SALARY_DELTA, 0)
                    if (widgetId != -1 && delta != 0) {
                        val next = PrefManager.getSalaryQuery(context, widgetId).shifted(delta)
                        if (next != null) {
                            PrefManager.saveSalaryQuery(context, widgetId, next)
                            PrefManager.clearSalaryExpandedDays(context, widgetId)
                            refreshSalaryView(context, AppWidgetManager.getInstance(context), widgetId)
                            scheduleSalaryAutoCollapse(context, widgetId)   // 明细已清空：取消计时
                            refreshSalary(context, widgetId, manual = false)
                        }
                    }
                }
                ACTION_SALARY_TOGGLE_DAY -> {
                    // 点击日期行：展开/收起该日明细（只刷新列表数据）
                    //
                    // 注意：下面这个 toggle **只能调用一次**——它是取反语义，
                    // 连调两次会互相抵消，明细永远展不开（历史 bug）。
                    //
                    // 「按日」查询下那一天本来就默认展开，此时点击要记的是「折叠」，
                    // 否则工厂里的 autoExpand 会把展开状态硬顶回去、点了收不起来。
                    val day = intent.getStringExtra(EXTRA_SALARY_DAY)
                    if (widgetId != -1 && day != null) {
                        if (PrefManager.getSalaryQuery(context, widgetId).type == SalaryQueryType.DAY) {
                            PrefManager.toggleSalaryCollapsedDay(context, widgetId, day)
                        } else {
                            PrefManager.toggleSalaryExpandedDay(context, widgetId, day)
                        }
                        reloadListItems(context, widgetId)
                        scheduleSalaryAutoCollapse(context, widgetId)   // 重新计时 15 秒（收起则取消）
                    }
                }
                ACTION_SALARY_TOGGLE_HIDE -> {
                    if (widgetId != -1) {
                        PrefManager.setSalaryHidden(
                            context, widgetId, !PrefManager.isSalaryHidden(context, widgetId)
                        )
                        refreshSalaryView(context, AppWidgetManager.getInstance(context), widgetId)
                        scheduleSalaryAutoCollapse(context, widgetId)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("ShipWidget", "onReceive failed: ${e.message}")
        }
    }
}
