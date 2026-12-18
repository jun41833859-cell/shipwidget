package com.example.shipwidget

/**
 * 「工资」功能集中配置（仿照 [DayPlanConfig]）。
 *
 * 账号（OPENID / UNIONID / 站点编号）不在这里：在应用主界面 设置 → 工资账号 里填写，
 * 保存在本机私有存储，见 [SalaryCredentials]。
 */
object SalaryConfig {
    /** 工资界面里展开的日期，无操作超过该时长后自动折叠。 */
    const val AUTO_COLLAPSE_MS = 15_000L
    /** 站点编号默认值，可在「工资账号」里改。 */
    const val DEFAULT_STATION_NO = "dl"

    const val URL = "https://api.shengmingroup.cn:8044/rosWeChatApi/api/empCenter/GetMySalary"

    // 与原 Python 脚本保持一致：服务端可能校验小程序环境
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/132.0.0.0 Safari/537.36 MicroMessenger/7.0.20.1781(0x6700143B) NetType/WIFI " +
            "MiniProgramEnv/Windows WindowsWechat/WMPF WindowsWechat(0x63090a13) " +
            "UnifiedPCWindowsWechat(0xf2541b37) XWEB/20089"
    const val REFERER = "https://servicewechat.com/wxef780bfc43e0b61d/36/page-frame.html"

    // 超时 / 重试（取自 config.json：重试 3 次、间隔 2 秒、请求间隔 0.5 秒、超时 15 秒）
    const val CONNECT_TIMEOUT_S = 10L
    const val READ_TIMEOUT_S = 15L
    const val CALL_TIMEOUT_S = 20L
    const val RETRY_TIMES = 3
    const val RETRY_DELAY_MS = 2_000L
    const val REQUEST_DELAY_MS = 500L

    /** 每次同步强制重查「今天及往前共 N 天」（当天数据可能还在变）。 */
    const val FORCE_REFRESH_DAYS = 3

    /** 连续失败达到该次数就中止本次同步（多半是凭证失效或断网）。 */
    const val MAX_CONSECUTIVE_FAILURES = 3
}
