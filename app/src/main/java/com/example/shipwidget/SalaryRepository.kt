package com.example.shipwidget

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonParseException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 「工资」抓取 + 入库。
 *
 * 接口只能按单日查询，因此同步 = 逐日请求 → 以「天」为单位整体替换入库（见 [SalaryDao.replaceDay]）。
 *
 * 同步范围：
 *  · 缺失：窗口内还没有「已成功查询」标记（salary_day 行）的日期；
 *  · 强制：今天及往前共 [SalaryConfig.FORCE_REFRESH_DAYS] 天，无论是否查过都重查。
 * 失败的日期不会写 salary_day，下次同步自然会重试（原 Python 脚本里失败日期会被永久跳过，这里修正了）。
 * 日期范围与"月份"无关，月初也能正确刷新上月最后几天。
 */
object SalaryRepository {

    private const val TAG = "SalaryRepo"

    // ---------------- 结果类型 ----------------

    sealed class DayFetch {
        data class Success(
            val workDate: String,
            val serverTime: String?,
            val apiTotalCents: Long,
            val items: List<SalaryItemEntity>
        ) : DayFetch()

        /** retryable=false 表示业务失败 / 解析失败 / 4xx，重试没意义。 */
        data class Failure(
            val workDate: String,
            val reason: String,
            val retryable: Boolean
        ) : DayFetch()
    }

    data class SyncSummary(
        val requested: Int,
        val succeeded: Int,
        val failedDates: List<String>,
        val aborted: Boolean = false,
        val abortReason: String? = null,
        val skippedBecauseRunning: Boolean = false
    ) {
        val allOk: Boolean get() = !aborted && !skippedBecauseRunning && failedDates.isEmpty()
    }

    // ---------------- 网络 ----------------

    private val gson = Gson()
    private val jsonType = "application/json;charset=UTF-8".toMediaType()
    private val syncMutex = Mutex()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(SalaryConfig.CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
        .readTimeout(SalaryConfig.READ_TIMEOUT_S, TimeUnit.SECONDS)
        .callTimeout(SalaryConfig.CALL_TIMEOUT_S, TimeUnit.SECONDS)
        .build()

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { runCatching { cancel() } }
        enqueue(object : Callback {
            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }

            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }
        })
    }

    private fun buildRequest(context: Context, workDate: String): Request {
        val account = SalaryCredentials.get(context)
        val body = """{"where":[{"modelName":"workDate","modelValue":"$workDate"}]}"""
            .toRequestBody(jsonType)
        return Request.Builder()
            .url(SalaryConfig.URL)
            .post(body)
            .header("openid", account.openId)
            .header("unionid", account.unionId)
            .header("stationno", account.stationNo)
            .header("user-agent", SalaryConfig.USER_AGENT)
            .header("referer", SalaryConfig.REFERER)
            .header("accept", "*/*")
            .header("xweb_xhr", "1")
            .build()
    }

    /** 查询某一天（含重试）。只做网络 + 解析，不碰数据库。 */
    suspend fun fetchDay(context: Context, workDate: String): DayFetch {
        var last: DayFetch = DayFetch.Failure(workDate, "未执行", true)
        for (attempt in 1..SalaryConfig.RETRY_TIMES) {
            val r = fetchDayOnce(context, workDate)
            last = r
            if (r !is DayFetch.Failure) return r
            if (!r.retryable || attempt == SalaryConfig.RETRY_TIMES) break
            Log.w(TAG, "[$workDate] 第 $attempt 次失败：${r.reason}，稍后重试")
            delay(SalaryConfig.RETRY_DELAY_MS)
        }
        return last
    }

    private suspend fun fetchDayOnce(context: Context, workDate: String): DayFetch {
        return try {
            client.newCall(buildRequest(context, workDate)).await().use { resp ->
                if (!resp.isSuccessful) {
                    val retryable = resp.code >= 500 || resp.code == 429
                    return DayFetch.Failure(workDate, "HTTP ${resp.code}", retryable)
                }
                val text = withContext(Dispatchers.IO) { resp.body?.string().orEmpty() }
                parseResponse(workDate, text)
            }
        } catch (e: IOException) {
            DayFetch.Failure(workDate, "网络错误：${e.javaClass.simpleName}", true)
        } catch (e: JsonParseException) {
            DayFetch.Failure(workDate, "响应解析失败", false)
        } catch (e: IllegalArgumentException) {
            // 账号含非法字符时 OkHttp 在构造请求头阶段抛出
            DayFetch.Failure(workDate, "账号格式不正确，请重新填写工资账号", false)
        }
        // CancellationException 不捕获，直接向上传播
    }

    private fun parseResponse(workDate: String, text: String): DayFetch {
        val resp = gson.fromJson(text, SalaryApiResponse::class.java)
            ?: return DayFetch.Failure(workDate, "响应为空", false)
        if (resp.opResult != "Y") {
            return DayFetch.Failure(workDate, "接口返回失败：${resp.errorMsg.orEmpty()}", false)
        }
        val data = resp.data
        val bills = data?.returnData.orEmpty()
        return DayFetch.Success(
            workDate = workDate,
            serverTime = resp.serverTime,
            apiTotalCents = toCents(data?.totalMoney),
            items = mapBills(workDate, bills)
        )
    }

    private val dateRegex = Regex("""\d{4}-\d{2}-\d{2}""")

    /** 接口账单 → 实体；主键相同的行（正常不应出现）金额合并，保证总额不丢。 */
    internal fun mapBills(queriedDate: String, bills: List<SalaryApiBill>): List<SalaryItemEntity> {
        val mapped = bills.mapIndexed { index, b ->
            SalaryItemEntity(
                billId = b.billId?.takeIf { it.isNotBlank() } ?: "noid-$queriedDate-$index",
                type = b.type.orEmpty(),
                workDate = b.workDate?.take(10)?.takeIf { dateRegex.matches(it) } ?: queriedDate,
                billName = b.billName.orEmpty(),
                typeName = b.typeName.orEmpty().ifBlank { "未知" },
                cents = toCents(b.money)
            )
        }
        return mapped.groupBy { Triple(it.billId, it.type, it.workDate) }
            .map { (key, rows) ->
                if (rows.size > 1) Log.w(TAG, "同一主键出现 ${rows.size} 行：billId=${key.first}，已合并金额")
                rows.first().copy(cents = rows.sumOf { it.cents })
            }
    }

    internal fun toCents(money: Double?): Long =
        if (money == null) 0L
        else BigDecimal.valueOf(money).movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong()

    // ---------------- 入库 ----------------

    private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    suspend fun saveDay(context: Context, ok: DayFetch.Success) {
        val day = SalaryDayEntity(
            workDate = ok.workDate,
            apiTotalCents = ok.apiTotalCents,
            queriedAt = ok.serverTime ?: LocalDateTime.now().format(timeFormat)
        )
        SalaryDatabase.get(context).salaryDao().replaceDay(day, ok.items)
    }

    // ---------------- 同步 ----------------

    /**
     * 计算需要查询的日期：范围内「还没成功查过」的 + 「今天及往前 N 天」中落在范围内的。
     * 纯函数，便于单独验证。
     */
    internal fun datesToSync(
        rangeStart: LocalDate,
        rangeEnd: LocalDate,
        queried: Set<String>,
        today: LocalDate,
        forceRefreshDays: Int = SalaryConfig.FORCE_REFRESH_DAYS
    ): List<String> {
        if (rangeStart.isAfter(rangeEnd)) return emptyList()
        val n = forceRefreshDays.coerceAtLeast(1)
        val forceStart = today.minusDays(n - 1L)
        val result = ArrayList<String>()
        var d = rangeStart
        while (!d.isAfter(rangeEnd)) {
            val key = d.toString()
            val forced = !d.isBefore(forceStart) && !d.isAfter(today)
            if (forced || key !in queried) result.add(key)
            d = d.plusDays(1)
        }
        return result
    }

    /** 日常同步窗口的起点：本月 1 日与「今天往前 N 天」中较早的一个。 */
    fun currentWindowStart(
        today: LocalDate = LocalDate.now(),
        forceRefreshDays: Int = SalaryConfig.FORCE_REFRESH_DAYS
    ): LocalDate {
        val n = forceRefreshDays.coerceAtLeast(1)
        val monthStart = today.withDayOfMonth(1)
        val forceStart = today.minusDays(n - 1L)
        return if (forceStart.isBefore(monthStart)) forceStart else monthStart
    }
    /** 日常同步：本月 1 日 ~ 今天，且至少覆盖「今天及往前 N 天」（月初会自然回溯到上月）。 */
    suspend fun syncCurrentWindow(
        context: Context,
        onProgress: ((done: Int, total: Int) -> Unit)? = null
    ): SyncSummary {
        val today = LocalDate.now()
        val n = PrefManager.getSalaryForceRefreshDays(context)
        return syncRange(context, currentWindowStart(today, n), today, onProgress)
    }

    /** 补查指定月份（查询栏选了没数据的月份时用）；未来的日期不查。 */
    suspend fun syncMonth(
        context: Context,
        month: YearMonth,
        onProgress: ((done: Int, total: Int) -> Unit)? = null
    ): SyncSummary {
        val today = LocalDate.now()
        val monthEnd = month.atEndOfMonth()
        val end = if (monthEnd.isAfter(today)) today else monthEnd
        if (month.atDay(1).isAfter(today)) return SyncSummary(0, 0, emptyList())
        return syncRange(context, month.atDay(1), end, onProgress)
    }

    /** 同步任意日期范围（未来的日期自动裁掉）；只补「没成功查过」的日期 + 最近 N 天强制刷新。 */
    suspend fun syncRange(
        context: Context,
        rangeStart: LocalDate,
        rangeEnd: LocalDate,
        onProgress: ((done: Int, total: Int) -> Unit)? = null
    ): SyncSummary {
        val today = LocalDate.now()
        val end = if (rangeEnd.isAfter(today)) today else rangeEnd
        val start = rangeStart
        if (start.isAfter(end)) return SyncSummary(0, 0, emptyList())
        if (!SalaryCredentials.isConfigured(context)) {
            return SyncSummary(0, 0, emptyList(), aborted = true, abortReason = "未设置工资账号（应用内 设置 → 工资账号）")
        }
        if (!syncMutex.tryLock()) {
            return SyncSummary(0, 0, emptyList(), skippedBecauseRunning = true)
        }
        try {
            val dao = SalaryDatabase.get(context).salaryDao()
            val queried = withContext(Dispatchers.IO) {
                dao.queriedDatesBetween(start.toString(), end.toString()).toSet()
            }
            val n = PrefManager.getSalaryForceRefreshDays(context)
            val targets = datesToSync(start, end, queried, LocalDate.now(), n)

            var succeeded = 0
            var consecutiveFailures = 0
            val failed = ArrayList<String>()

            for ((index, date) in targets.withIndex()) {
                coroutineContext.ensureActive()
                when (val r = fetchDay(context, date)) {
                    is DayFetch.Success -> {
                        saveDay(context, r)
                        succeeded++
                        consecutiveFailures = 0
                    }
                    is DayFetch.Failure -> {
                        failed.add(date)
                        consecutiveFailures++
                        Log.w(TAG, "[$date] 同步失败：${r.reason}")
                    }
                }
                onProgress?.invoke(index + 1, targets.size)

                if (consecutiveFailures >= SalaryConfig.MAX_CONSECUTIVE_FAILURES) {
                    return SyncSummary(
                        requested = targets.size,
                        succeeded = succeeded,
                        failedDates = failed,
                        aborted = true,
                        abortReason = SalaryCredentials.NEED_PARAMS_HINT
                    )
                }
                if (index < targets.lastIndex) delay(SalaryConfig.REQUEST_DELAY_MS)
            }
            return SyncSummary(targets.size, succeeded, failed)
        } finally {
            syncMutex.unlock()
        }
    }

    // ---------------- 读取（阻塞式：请在非主线程调用，如 RemoteViewsFactory.onDataSetChanged） ----------------

    fun dao(context: Context): SalaryDao = SalaryDatabase.get(context).salaryDao()
}
