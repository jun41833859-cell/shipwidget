package com.example.shipwidget

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * 「下昼夜计划」抓取器（GET /DayPlan/Next）。
 *
 * 会话流程（ASP.NET）：
 *  1. GET 首页 `/?openid=...&hex=<缓存的 hex>`  -> 服务端 Set-Cookie: ASP.NET_SessionId
 *  2. GET `/DayPlan/Next`（带 Referer）        -> HTML
 *
 * hex 规则（规格 §五）：
 *  - 32 位有符号整数，用 [Random.nextInt] 生成，**不是**时间戳
 *  - 缓存 hex 与其生成时间；[DayPlanConfig.HEX_TTL_MS]（5 分钟）内复用，超时才重新生成
 *  - 绝不每次请求都换 hex
 *
 * Session 一律由 CookieJar 动态管理，不写死任何 SessionId。
 */
object NextDayPlanRepository {

    private const val TAG = "DayPlan"

    /** 会话 Cookie 常驻内存，跨请求复用；失效时整体清空重取。 */
    private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()

    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val list = cookieStore.getOrPut(url.host) { mutableListOf() }
            synchronized(list) {
                cookies.forEach { c ->
                    list.removeAll { it.name == c.name }
                    list.add(c)
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            cookieStore[url.host]?.toList() ?: emptyList()
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(DayPlanConfig.CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
        .readTimeout(DayPlanConfig.READ_TIMEOUT_S, TimeUnit.SECONDS)
        .callTimeout(DayPlanConfig.CALL_TIMEOUT_S, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .cookieJar(cookieJar)
        .build()

    /**
     * 拉取并解析下昼夜计划。
     * @return 解析成功且至少含一条船时返回结果；任何失败返回 null（调用方保留旧缓存）。
     */
    suspend fun fetch(context: Context): NextDayPlanResponse? = withContext(Dispatchers.IO) {
        try {
            Log.d(TAG, "开始请求下昼夜计划")
            val hex = currentHex(context)
            Log.d(TAG, "使用 hex=${maskHex(hex)}")

            var html = loadPage(hex)
            if (html == null || NextDayPlanParser.isLoginExpired(html)) {
                // 会话失效或异常：清 Cookie，重建会话后仅重试一次，避免请求循环
                Log.w(TAG, "会话失效，重建会话后重试一次")
                cookieStore.clear()
                clearHex(context) // 顺带换一个 hex
                val freshHex = currentHex(context)
                html = loadPage(freshHex)
            }
            if (html == null) {
                Log.w(TAG, "HTTP 请求失败")
                return@withContext null
            }
            if (NextDayPlanParser.isLoginExpired(html)) {
                Log.w(TAG, "登录态仍失效，放弃本次")
                return@withContext null
            }

            val plan = NextDayPlanParser.parse(html)
            if (plan.plans.isEmpty()) {
                Log.w(TAG, "解析结果为空")
                return@withContext null
            }
            Log.d(TAG, "解析到 ${plan.plans.size} 条计划")
            plan
        } catch (e: Exception) {
            Log.e(TAG, "fetch failed: ${e.message}")
            null
        }
    }

    /**
     * 取当前 hex：5 分钟内复用缓存，超时或不存在则重新生成 32 位随机有符号整数。
     * 由 [PrefManager] 持久化，避免每次请求（乃至每次 widget 刷新）都换值。
     */
    private fun currentHex(context: Context): Int {
        val cached = PrefManager.getDayPlanHex(context)
        val now = System.currentTimeMillis()
        if (cached != null && now - cached.second < DayPlanConfig.HEX_TTL_MS) {
            return cached.first
        }
        val hex = Random.nextInt() // 32 位有符号整数，可为负
        PrefManager.saveDayPlanHex(context, hex, now)
        Log.d(TAG, "生成新的 hex（有效期 ${DayPlanConfig.HEX_TTL_MS / 1000}s）")
        return hex
    }

    private fun clearHex(context: Context) {
        PrefManager.saveDayPlanHex(context, Random.nextInt(), System.currentTimeMillis())
    }

    /** 先 GET 首页建立会话，再 GET /DayPlan/Next。 */
    private fun loadPage(hex: Int): String? {
        var homeCode = -1
        val homeRequest = Request.Builder()
            .url(DayPlanConfig.homeUrlWith(hex))
            .header("User-Agent", DayPlanConfig.USER_AGENT)
            .build()
        client.newCall(homeRequest).execute().use { resp ->
            homeCode = resp.code
            resp.body?.string()
        }
        Log.d(TAG, "首页 HTTP $homeCode")

        val nextRequest = Request.Builder()
            .url(DayPlanConfig.NEXT_URL)
            .header("User-Agent", DayPlanConfig.USER_AGENT)
            .header("Referer", DayPlanConfig.refererWith(hex))
            .build()
        return client.newCall(nextRequest).execute().use { resp ->
            Log.d(TAG, "/DayPlan/Next HTTP ${resp.code}")
            if (!resp.isSuccessful) return@use null
            val body = resp.body?.string()
            Log.d(TAG, "HTML 长度 ${body?.length ?: 0}")
            body
        }
    }

    /** 日志中不输出完整 hex。 */
    private fun maskHex(hex: Int): String {
        val s = hex.toString()
        return if (s.length <= 2) "**" else s.take(1) + "***" + s.takeLast(1)
    }
}
