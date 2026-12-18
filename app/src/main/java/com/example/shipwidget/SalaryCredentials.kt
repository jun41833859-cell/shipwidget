package com.example.shipwidget

import android.content.Context

/**
 * 工资账号（OPENID / UNIONID / 站点编号）——在应用界面里填写，保存在本机私有存储中。
 *
 * · 独立的 SharedPreferences 文件 salary_credentials，已在备份规则中排除（不上云、不随换机迁移）；
 * · 不写进源码，也不写进 [PrefManager] 的通用偏好文件。
 */
object SalaryCredentials {

    private const val FILE = "salary_credentials"
    private const val KEY_OPEN_ID = "open_id"
    private const val KEY_UNION_ID = "union_id"
    private const val KEY_STATION_NO = "station_no"

    /** 没填工资账号时给用户的统一提示。 */
    const val NEED_PARAMS_HINT = "请填写用户参数"
    data class Values(val openId: String, val unionId: String, val stationNo: String)

    fun get(context: Context): Values {
        val sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return Values(
            openId = sp.getString(KEY_OPEN_ID, "") ?: "",
            unionId = sp.getString(KEY_UNION_ID, "") ?: "",
            stationNo = (sp.getString(KEY_STATION_NO, "") ?: "").ifBlank { SalaryConfig.DEFAULT_STATION_NO }
        )
    }

    fun isConfigured(context: Context): Boolean {
        val v = get(context)
        return v.openId.isNotBlank() && v.unionId.isNotBlank()
    }

    /** 粘贴时常带空格/换行，统一去掉所有空白。 */
    fun clean(raw: String): String = raw.filter { !it.isWhitespace() }

    /** 返回 null 表示通过，否则是给用户看的错误提示。请求头只能是可见 ASCII 字符。 */
    fun validate(openId: String, unionId: String, stationNo: String): String? {
        val ascii = Regex("^[\\x21-\\x7E]+$")
        val o = clean(openId)
        val u = clean(unionId)
        val s = clean(stationNo)
        if (o.isEmpty()) return "请填写 OPENID"
        if (u.isEmpty()) return "请填写 UNIONID"
        if (!ascii.matches(o)) return "OPENID 含有不支持的字符，请检查是否复制完整"
        if (!ascii.matches(u)) return "UNIONID 含有不支持的字符，请检查是否复制完整"
        if (s.isNotEmpty() && !ascii.matches(s)) return "站点编号含有不支持的字符"
        return null
    }

    fun save(context: Context, openId: String, unionId: String, stationNo: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_OPEN_ID, clean(openId))
            .putString(KEY_UNION_ID, clean(unionId))
            .putString(KEY_STATION_NO, clean(stationNo))
            .apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
