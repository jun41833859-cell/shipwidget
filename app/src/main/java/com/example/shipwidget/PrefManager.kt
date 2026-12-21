package com.example.shipwidget

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.text.SimpleDateFormat
import java.util.Locale

object PrefManager {
    private const val PREF = "ship_widget"
    private val gson = Gson()

    // ===== 视图模式（维度一）：由 seg_all 弹出菜单切换 =====
    /** 全部：维持现有行为，港区子筛选（外六/临港/太仓）可用 */
    const val MODE_ALL = "ALL"
    /** 明日计划：只渲染"下昼夜计划"数据，隐藏港区子筛选标签 */
    const val MODE_TOMORROW = "TOMORROW"
    /** 工资：数据来自 Room，由「全部」模式菜单进入 */
    const val MODE_SALARY = "SALARY"

    /**
     * 读取视图模式。
     * 优先读该 widget 实例自己的 key（widget_plan_mode_$widgetId）；
     * 找不到时回退到全局 key "widget_plan_mode"；都没有则默认 ALL。
     *
     * 这样既能保证同一桌面上多个 widget 各自独立，
     * 又能保证"移除后重新添加 widget"（会分配新的 widgetId）时模式不丢。
     */
    fun getPlanMode(ctx: Context, widgetId: Int): String {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return sp.getString("widget_plan_mode_$widgetId", null)
            ?: sp.getString("widget_plan_mode", MODE_ALL)
            ?: MODE_ALL
    }

    /**
     * 写入视图模式。
     * 同时写"实例级 key"与"全局 key"：
     *  - 实例级保证多 widget 互不干扰；
     *  - 全局级保证移除/重加 widget（widgetId 变化）后仍能沿用上次的模式。
     */
    fun savePlanMode(ctx: Context, widgetId: Int, mode: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("widget_plan_mode_$widgetId", mode)
            .putString("widget_plan_mode", mode)
            .apply()
    }

    /**
     * "明日计划"（下昼夜计划 / DayPlan Next）缓存 —— 存的是解析 HTML 得到的
     * **富结构** [NextDayPlanResponse]（汇总 + 每条记录的泊位/序号/船名/靠离泊/
     * 航次/品名数量/开工完工/vvyid），与"全部"标签的 [ShipApiResponse] 完全独立。
     *
     * 仅用于请求失败时保留最后一次成功数据显示；进入「明日计划」仍必须重新请求。
     * 缓存为空时返回 null，widget 侧展示空态文案。
     */
    fun getNextDayPlanResponse(ctx: Context): NextDayPlanResponse? {
        val json = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("next_day_plan_response", null) ?: return null
        return try {
            gson.fromJson(json, NextDayPlanResponse::class.java)
        } catch (e: Exception) { null }
    }

    fun saveNextDayPlanResponse(ctx: Context, response: NextDayPlanResponse) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("next_day_plan_response", gson.toJson(response))
            .apply()
        // 明日计划刷新成功：靠离泊只新增/覆盖进独立缓存，绝不删除。
        upsertBerthTimes(ctx, response.plans)
    }

    // ===== 靠离泊缓存：给现场作业点船展开用，与明日计划整表缓存独立 =====
    // 明日计划刷新成功只新增/覆盖；现场作业刷新成功后，
    // 删除“曾在现场出现过、但本次现场已没有”的记录（按船名+航次）。
    // 从没在现场出现过的记录（还没靠泊的船）保留，直到它在现场出现过一次。
    data class BerthTimeRecord(
        val shipName: String = "",
        val voyage: String = "",
        val arrivalTime: String = "",
        val departureTime: String = "",
        val seenInLive: Boolean = false,
        val updatedAt: Long = 0L
    )

    private const val KEY_BERTH_TIME_CACHE = "berth_time_cache"

    /** 去掉所有空白（含全角空格）和不可见字符，避免两边船名看着一样却比不相等。 */
    fun normalizeShipName(s: String): String =
        s.filter { !it.isWhitespace() && !it.isISOControl() && it != '\u3000' && it != '\u00A0' && it != '\uFEFF' }

    fun normalizeVoyage(s: String): String = s.replace(" ", "")
        .substringBefore("(").substringBefore("（").trim().uppercase()

    private fun berthKey(shipName: String, voyage: String): String =
        normalizeShipName(shipName) + "|" + normalizeVoyage(voyage)

    @Synchronized
    private fun loadBerthCache(ctx: Context): MutableMap<String, BerthTimeRecord> {
        val json = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_BERTH_TIME_CACHE, null)
        if (json == null) {
            // 首次升级播种：用现有明日计划缓存填充，全部记为未在现场出现，
            // 避免升级后第一次现场刷新误删。
            val seeded = mutableMapOf<String, BerthTimeRecord>()
            getNextDayPlanResponse(ctx)?.plans.orEmpty().forEach { plan ->
                seeded[berthKey(plan.shipName, plan.voyage)] = BerthTimeRecord(
                    shipName = plan.shipName,
                    voyage = normalizeVoyage(plan.voyage),
                    arrivalTime = plan.arrivalTime,
                    departureTime = plan.departureTime,
                    seenInLive = false,
                    updatedAt = System.currentTimeMillis()
                )
            }
            saveBerthCache(ctx, seeded)
            return seeded
        }
        val parsed = try {
            gson.fromJson<Map<String, BerthTimeRecord>>(
                json, object : TypeToken<Map<String, BerthTimeRecord>>() {}.type
            )
        } catch (e: Exception) { null }
        // 按当前规范化规则重建键，兼容旧版本存下的键，避免清理时误判已离开现场。
        val rebuilt = mutableMapOf<String, BerthTimeRecord>()
        parsed?.values?.forEach { record ->
            rebuilt[berthKey(record.shipName, record.voyage)] = record
        }
        return rebuilt
    }

    private fun saveBerthCache(ctx: Context, cache: Map<String, BerthTimeRecord>) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY_BERTH_TIME_CACHE, gson.toJson(cache))
            .apply()
    }

    /** 离泊已过去超过 3 天的记录强制清理，防止从没进过现场的船无限累积。 */
    private const val BERTH_EXPIRE_MS = 3L * 24 * 60 * 60 * 1000

    private fun parsePlanTime(value: String): Long? {
        val v = value.trim()
        if (v.length < 16) return null
        return try {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).apply { isLenient = false }
                .parse(v.substring(0, 16))?.time
        } catch (e: Exception) { null }
    }

    /**
     * 删除过期记录：以离泊时间为准，离泊为空/无法解析时用靠泊，
     * 都没有时用记录更新时间；超过 3 天即删，不管是否在现场出现过。
     */
    private fun purgeExpiredBerthTimes(cache: MutableMap<String, BerthTimeRecord>) {
        val threshold = System.currentTimeMillis() - BERTH_EXPIRE_MS
        val iterator = cache.entries.iterator()
        while (iterator.hasNext()) {
            val record = iterator.next().value
            val base = parsePlanTime(record.departureTime)
                ?: parsePlanTime(record.arrivalTime)
                ?: record.updatedAt
            if (base in 1 until threshold) iterator.remove()
        }
    }

    /** 明日计划刷新成功后合并靠离泊：只新增/覆盖，保留已有的 seenInLive 标记。 */
    @Synchronized
    private fun upsertBerthTimes(ctx: Context, plans: List<NextDayPlan>) {
        if (plans.isEmpty()) return
        val cache = loadBerthCache(ctx)
        val now = System.currentTimeMillis()
        plans.forEach { plan ->
            val key = berthKey(plan.shipName, plan.voyage)
            cache[key] = BerthTimeRecord(
                shipName = plan.shipName,
                voyage = normalizeVoyage(plan.voyage),
                arrivalTime = plan.arrivalTime,
                departureTime = plan.departureTime,
                seenInLive = cache[key]?.seenInLive ?: false,
                updatedAt = now
            )
        }
        purgeExpiredBerthTimes(cache)
        saveBerthCache(ctx, cache)
    }

    /**
     * 现场作业刷新成功后清理靠离泊缓存：
     * 本次现场出现的船标记 seenInLive；曾出现过但本次已没有的删除；
     * 从没出现过的保留。现场返回为空时不清理，防止异常空表误删全部。
     */
    @Synchronized
    private fun pruneBerthTimes(ctx: Context, response: ShipApiResponse) {
        val liveKeys = response.data.orEmpty()
            .flatMap { it.statisticsList.orEmpty() }
            .mapNotNull { ship ->
                val desc = ship.spmVvyDesc ?: return@mapNotNull null
                berthKey(desc.substringBefore("/"), desc.substringAfter("/", ""))
            }
            .toSet()
        if (liveKeys.isEmpty()) return
        val cache = loadBerthCache(ctx)
        val iterator = cache.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            when {
                entry.key in liveKeys ->
                    entry.setValue(entry.value.copy(seenInLive = true))
                entry.value.seenInLive -> iterator.remove()
                else -> Unit // 还没在现场出现过，保留（过期另由日期规则清理）
            }
        }
        purgeExpiredBerthTimes(cache)
        saveBerthCache(ctx, cache)
    }

    /** 现场作业点船展开时读取的靠离泊记录。 */
    fun getBerthTimes(ctx: Context): List<BerthTimeRecord> =
        loadBerthCache(ctx).values.toList()

    /** 自愈补回：点击时从明日计划整表找到记录后，合并回靠离泊缓存。 */
    fun backfillBerthTime(ctx: Context, plan: NextDayPlan) {
        upsertBerthTimes(ctx, listOf(plan))
    }

    /** 是否已有可用的"下昼夜计划"缓存（widget 明日计划模式据此决定是否显示空态）。 */
    fun hasNextDayPlan(ctx: Context): Boolean =
        getNextDayPlanResponse(ctx)?.plans?.isNotEmpty() == true

    // ===== hex 缓存（32 位有符号整数，5 分钟有效期）=====
    /** @return (hex, 生成时间)；未生成过返回 null */
    fun getDayPlanHex(ctx: Context): Pair<Int, Long>? {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val at = sp.getLong("day_plan_hex_at", 0L)
        if (at == 0L) return null
        return sp.getInt("day_plan_hex", 0) to at
    }

    fun saveDayPlanHex(ctx: Context, hex: Int, createdAt: Long) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putInt("day_plan_hex", hex)
            .putLong("day_plan_hex_at", createdAt)
            .apply()
    }

    /**
     * 「明日计划」区域筛选（仅 UI 局部过滤，不触发任何网络请求）与下拉菜单展开状态。
     * 均按 widget 实例存储，保证多实例各自独立（规格 §二十九）。
     */
    fun getNextDayArea(ctx: Context, widgetId: Int): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("next_day_area_$widgetId", NextDayPlanArea.ALL.key)
            ?: NextDayPlanArea.ALL.key

    fun saveNextDayArea(ctx: Context, widgetId: Int, areaKey: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("next_day_area_$widgetId", areaKey)
            .apply()
    }

    fun isAreaMenuExpanded(ctx: Context, widgetId: Int): Boolean =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean("area_menu_open_$widgetId", false)

    fun setAreaMenuExpanded(ctx: Context, widgetId: Int, expanded: Boolean) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean("area_menu_open_$widgetId", expanded)
            .apply()
    }

    /**
     * 「全部」标签的模式菜单（全部 / 明日计划）展开状态，按 widget 实例独立存储。
     *
     * 该菜单与「明日计划」区域菜单 [isAreaMenuExpanded] 互斥：
     * 展开任一个时必须收起另一个，保证两个菜单不会同时出现。
     */
    fun isModeMenuExpanded(ctx: Context, widgetId: Int): Boolean =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean("mode_menu_open_$widgetId", false)

    fun setModeMenuExpanded(ctx: Context, widgetId: Int, expanded: Boolean) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean("mode_menu_open_$widgetId", expanded)
            .apply()
    }

    // ===== 明日计划请求结果（用于失败时保留上次数据 + 提示）=====
    fun isDayPlanFailed(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean("day_plan_failed", false)

    fun setDayPlanFailed(ctx: Context, failed: Boolean) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean("day_plan_failed", failed)
            .apply()
    }

    fun getDayPlanLastOk(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("day_plan_last_ok", "--") ?: "--"

    fun saveDayPlanLastOk(ctx: Context, time: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("day_plan_last_ok", time)
            .apply()
    }

    // 保存接口原始数据
    fun saveApiData(ctx: Context, response: ShipApiResponse) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("api_data", gson.toJson(response))
            .apply()
        // 现场作业刷新成功：标记出现过的船，并清理已离开现场的靠离泊记录。
        pruneBerthTimes(ctx, response)
    }

    fun getApiData(ctx: Context): ShipApiResponse? {
        val json = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("api_data", null) ?: return null
        return try { gson.fromJson(json, ShipApiResponse::class.java) } catch (e: Exception) { null }
    }

    // 勾选显示的码头集合（null=未设置过，默认全显示）
    fun getEnabledPorts(ctx: Context): Set<String>? {
        val json = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("enabled_ports", null) ?: return null
        return try {
            gson.fromJson<Set<String>>(json, object : TypeToken<Set<String>>() {}.type)
        } catch (e: Exception) { null }
    }

    // 明日计划勾选显示的区域 key 集合（null=未设置过，默认全显示）
    fun getEnabledTomorrowAreas(ctx: Context): Set<String>? {
        val json = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("enabled_tomorrow_areas", null) ?: return null
        return try {
            gson.fromJson<Set<String>>(json, object : TypeToken<Set<String>>() {}.type)
        } catch (e: Exception) { null }
    }

    fun saveEnabledTomorrowAreas(ctx: Context, areas: Set<String>) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("enabled_tomorrow_areas", gson.toJson(areas))
            .apply()
    }

    fun saveEnabledPorts(ctx: Context, ports: Set<String>) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("enabled_ports", gson.toJson(ports))
            .apply()
    }

    // Widget 每个实例的码头筛选
    fun getWidgetFilter(ctx: Context, widgetId: Int): String {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("filter_$widgetId", "全部") ?: "全部"
    }

    fun saveWidgetFilter(ctx: Context, widgetId: Int, filter: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("filter_$widgetId", filter)
            .apply()
    }

    fun getLastUpdate(ctx: Context): String {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("last_update", "--") ?: "--"
    }

    fun saveLastUpdate(ctx: Context, time: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("last_update", time)
            .apply()
    }

    /**
     * 组件被移除时，清掉该实例所有按 widgetId 保存的偏好。
     * 约定：按实例保存的键都以 "_<widgetId>" 结尾（全局键均不以 "_数字" 结尾，不会被误删）。
     */
    fun clearWidgetData(ctx: Context, widgetId: Int) {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val suffix = "_$widgetId"
        val editor = sp.edit()
        sp.all.keys.filter { it.endsWith(suffix) }.forEach { editor.remove(it) }
        editor.apply()
    }

    // ===== 工资 =====
    /** 工资查询条件（按月 / 按日 / 全部），按 widget 实例保存；默认当月。 */
    fun getSalaryQuery(ctx: Context, widgetId: Int): SalaryQuery {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return try {
            val type = SalaryQueryType.valueOf(
                sp.getString("salary_query_type_$widgetId", null) ?: return SalaryQuery.currentMonth()
            )
            SalaryQuery(type, sp.getString("salary_query_value_$widgetId", "") ?: "")
        } catch (e: Exception) {
            SalaryQuery.currentMonth()
        }
    }

    fun saveSalaryQuery(ctx: Context, widgetId: Int, query: SalaryQuery) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("salary_query_type_$widgetId", query.type.name)
            .putString("salary_query_value_$widgetId", query.value)
            .apply()
    }

    /** 金额是否隐藏（默认隐藏，桌面上不直接露出工资）。 */
    fun isSalaryHidden(ctx: Context, widgetId: Int): Boolean =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean("salary_hidden_$widgetId", true)

    fun setSalaryHidden(ctx: Context, widgetId: Int, hidden: Boolean) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean("salary_hidden_$widgetId", hidden)
            .apply()
    }

    /** 已展开明细的日期集合（yyyy-MM-dd）。 */
    fun getSalaryExpandedDays(ctx: Context, widgetId: Int): Set<String> =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getStringSet("salary_expanded_$widgetId", emptySet())?.toSet() ?: emptySet()

    /**
     * 点击日期行：手风琴式展开。展开新的一天时，之前展开的自动收起；
     * 再点已展开的那一天则收起（此时没有任何展开）。
     */
    fun toggleSalaryExpandedDay(ctx: Context, widgetId: Int, day: String) {
        val next: Set<String> =
            if (day in getSalaryExpandedDays(ctx, widgetId)) emptySet() else setOf(day)
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putStringSet("salary_expanded_$widgetId", next)
            .apply()
    }
    /**
     * 「按日」查询下被手动收起的日期集合（yyyy-MM-dd）。
     *
     * 该模式下那一天默认就是展开的，所以点击记录的是「折叠」而不是「展开」——
     * 若仍走 [toggleSalaryExpandedDay]，[SalaryRemoteViewsFactory] 的 autoExpand 会把
     * 展开状态硬顶回去，表现为「点了收不起来」。
     */
    fun getSalaryCollapsedDays(ctx: Context, widgetId: Int): Set<String> =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getStringSet("salary_collapsed_$widgetId", emptySet())?.toSet() ?: emptySet()

    /** 手风琴式：收起新的一天时，之前收起的自动恢复展开。 */
    fun toggleSalaryCollapsedDay(ctx: Context, widgetId: Int, day: String) {
        val next: Set<String> =
            if (day in getSalaryCollapsedDays(ctx, widgetId)) emptySet() else setOf(day)
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putStringSet("salary_collapsed_$widgetId", next)
            .apply()
    }

    /** 自动折叠计时到点：直接把该日标记为折叠（幂等，不做取反）。 */
    fun collapseSalaryDay(ctx: Context, widgetId: Int, day: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putStringSet("salary_collapsed_$widgetId", setOf(day))
            .apply()
    }

    /** 记录最近一次「工资界面操作」的时间，供"无操作自动折叠"判断。 */
    fun markSalaryActivity(ctx: Context, widgetId: Int) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putLong("salary_last_action_$widgetId", System.currentTimeMillis())
            .apply()
    }

    fun getSalaryLastActionMs(ctx: Context, widgetId: Int): Long =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getLong("salary_last_action_$widgetId", 0L)
    /** 收起全部日期明细（翻月 / 换查询条件时调用）；「按日」模式的折叠标记一并清掉。 */
    fun clearSalaryExpandedDays(ctx: Context, widgetId: Int) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .remove("salary_expanded_$widgetId")
            .remove("salary_collapsed_$widgetId")
            .apply()
    }

    /** 最近一次成功同步的时间（HH:mm 展示用 + 毫秒时间戳节流用）。 */
    fun getSalaryLastSync(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("salary_last_sync", "") ?: ""

    fun getSalaryLastSyncMs(ctx: Context): Long =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getLong("salary_last_sync_ms", 0L)

    fun saveSalaryLastSync(ctx: Context, hhmm: String, ms: Long) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("salary_last_sync", hhmm)
            .putLong("salary_last_sync_ms", ms)
            .apply()
    }

    /** 最近一次同步失败原因；成功后清空。仅用于空列表时的提示。 */
    fun getSalaryLastError(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("salary_last_error", "") ?: ""

    fun saveSalaryLastError(ctx: Context, message: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("salary_last_error", message)
            .apply()
    }

    // ----- 工资同步运行标记（供 WorkManager 任务与 widget 的「刷新 / 停止」按钮共用）-----
    // 以任务 id 作令牌：旧任务（已被停止/替换）的收尾不会误清新任务的标记；超过 15 分钟视为失效。
    private const val SALARY_SYNC_STALE_MS = 15 * 60 * 1000L

    fun markSalarySyncing(ctx: Context, widgetId: Int, token: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("salary_sync_token_$widgetId", token)
            .putLong("salary_sync_since_$widgetId", System.currentTimeMillis())
            .apply()
    }

    /** token = null：无条件清除（用户点「停止」）；否则只在令牌一致时清除。 */
    fun clearSalarySyncing(ctx: Context, widgetId: Int, token: String? = null) {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (token != null && sp.getString("salary_sync_token_$widgetId", "") != token) return
        sp.edit()
            .remove("salary_sync_token_$widgetId")
            .remove("salary_sync_since_$widgetId")
            .apply()
    }

    fun isSalarySyncing(ctx: Context, widgetId: Int): Boolean {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val token = sp.getString("salary_sync_token_$widgetId", "") ?: ""
        val since = sp.getLong("salary_sync_since_$widgetId", 0L)
        return token.isNotEmpty() && since > 0 && System.currentTimeMillis() - since < SALARY_SYNC_STALE_MS
    }
    // ----- 工资：近 N 天强制重查（全局，默认 3）-----
    private const val KEY_SALARY_FORCE_REFRESH_DAYS = "salary_force_refresh_days"
    private const val DEFAULT_FORCE_REFRESH_DAYS = 3
    private const val MIN_FORCE_REFRESH_DAYS = 1
    private const val MAX_FORCE_REFRESH_DAYS = 30

    /** 近 N 天每次同步强制重拉；范围 1～30，默认 3。 */
    fun getSalaryForceRefreshDays(ctx: Context): Int {
        val v = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getInt(KEY_SALARY_FORCE_REFRESH_DAYS, DEFAULT_FORCE_REFRESH_DAYS)
        return v.coerceIn(MIN_FORCE_REFRESH_DAYS, MAX_FORCE_REFRESH_DAYS)
    }

    fun setSalaryForceRefreshDays(ctx: Context, days: Int) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putInt(
                KEY_SALARY_FORCE_REFRESH_DAYS,
                days.coerceIn(MIN_FORCE_REFRESH_DAYS, MAX_FORCE_REFRESH_DAYS)
            )
            .apply()
    }

    // ===== 实时页「实际文字配置」：船名 / 实际 / 计划 / 剩余 的自定义文字颜色 =====
    // field: "ship" | "actual" | "plan" | "diff"；浅色 / 深色模式分开保存。
    // 值为 "#RRGGBB"；没有记录表示使用默认色。
    // 键名以 _ship / _actual / _plan / _diff 结尾，不会被 clearWidgetData 误删。
    private fun realtimeColorKey(dark: Boolean, field: String) =
        "rt_text_color_${if (dark) "dark" else "light"}_$field"

    fun getRealtimeTextColor(ctx: Context, dark: Boolean, field: String): String? =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(realtimeColorKey(dark, field), null)

    // ===== 数据字体大小：现场作业 / 明日计划 / 工资 三个界面各设一个 =====
    // scope: "live" | "tomorrow" | "salary"；单位 sp，默认 13，范围 10～20。
    const val DEFAULT_FONT_SIZE = 13
    const val MIN_FONT_SIZE = 10
    const val MAX_FONT_SIZE = 20

    fun getFontSize(ctx: Context, scope: String): Int =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getInt("font_size_$scope", DEFAULT_FONT_SIZE)
            .coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)

    fun setFontSize(ctx: Context, scope: String, size: Int) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putInt("font_size_$scope", size.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE))
            .apply()
    }

    /** hex = null：恢复默认（删除记录）。 */
    fun saveRealtimeTextColor(ctx: Context, dark: Boolean, field: String, hex: String?) {
        val editor = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
        if (hex == null) editor.remove(realtimeColorKey(dark, field))
        else editor.putString(realtimeColorKey(dark, field), hex)
        editor.apply()
    }
}
