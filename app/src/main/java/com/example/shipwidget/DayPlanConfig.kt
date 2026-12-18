package com.example.shipwidget

/**
 * 「明日计划」（下昼夜计划）集中配置。
 *
 * 规格要求：openid / URL / 超时 / hex 有效期等**只在此处定义**，
 * 不散落到 URL 拼接处；Session 一律由 CookieJar 动态管理，绝不写死。
 */
object DayPlanConfig {

    /**
     * 微信 openid。
     * ⚠️ 这是本功能**唯一需要手工维护**的参数：校验失效（页面返回"请先注册"）时，
     * 换成新的 openid 即可，其余代码无需改动。
     */
    const val OPEN_ID = "oVqPyjraqnZtKUMurJTCbdweqb4g"

    const val HOST = "http://wx.haitongauto.com"

    /** 首页：用于换取 ASP.NET_SessionId（hex 为占位参数，服务端不校验具体数值） */
    const val HOME_URL = "$HOST/"

    /** 下昼夜计划页面 */
    const val NEXT_URL = "$HOST/DayPlan/Next"

    /** hex 有效期：5 分钟。超时才重新生成，避免每次请求都换值。 */
    const val HEX_TTL_MS = 5 * 60 * 1000L

    // 超时：不无限等待
    const val CONNECT_TIMEOUT_S = 10L
    const val READ_TIMEOUT_S = 15L
    const val CALL_TIMEOUT_S = 20L

    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/154.0.0.0 Mobile Safari/537.36"

    /** 首页完整地址（带当前缓存的 hex）。 */
    fun homeUrlWith(hex: Int): String = "$HOME_URL?openid=$OPEN_ID&hex=$hex"

    /** 第二次请求应带的 Referer。 */
    fun refererWith(hex: Int): String = homeUrlWith(hex)
}
