package com.example.shipwidget

import android.graphics.Color
import android.os.Build
import android.widget.RemoteViews
import androidx.annotation.ColorInt
import androidx.annotation.IdRes

/**
 * 深浅色“成对颜色”工具。
 *
 * 问题根源：RemoteViews.setTextColor(int) / setBackgroundColor(int) 写入的是“生成那一刻”的具体色值，
 * 系统切换深浅色时桌面只会重新解析 XML 资源，已写入的色值不会变，于是出现新旧主题混搭。
 *
 * 解决：API 34+ 用 setColorInt(viewId, method, 浅色, 深色)，由桌面在“应用时”按当前主题选择；
 * API 31–33 没有成对 API，只能写当前主题色（依赖下一次刷新跟上）。
 * 背景色一律改用 drawable（颜色写在 res/values 与 values-night 里），不再用 setBackgroundColor。
 */
data class TC(@ColorInt val light: Int, @ColorInt val dark: Int) {
    fun pick(night: Boolean): Int = if (night) dark else light
}

/** 用户自定义色：浅色 / 深色各一份，可能只设了其中一边 */
data class TCN(@ColorInt val light: Int?, @ColorInt val dark: Int?)

/** 有自定义色就用自定义色，否则用默认色（浅 / 深分别处理） */
fun TC.withCustom(c: TCN) = TC(c.light ?: light, c.dark ?: dark)

private fun parseHex(hex: String): Int = try {
    Color.parseColor(hex)
} catch (e: Exception) {
    Color.WHITE
}

/** 从 WidgetTheme 同时取出 Light / Dark 两份，例如 tc { it.TEXT_PRIMARY } */
fun tc(pick: (ITheme) -> String) = TC(
    parseHex(pick(WidgetTheme.Light)),
    parseHex(pick(WidgetTheme.Dark))
)

fun RemoteViews.setThemedTextColor(@IdRes id: Int, c: TC, night: Boolean) {
    if (Build.VERSION.SDK_INT >= 34) {
        setColorInt(id, "setTextColor", c.light, c.dark)
    } else {
        setTextColor(id, c.pick(night))
    }
}

fun RemoteViews.setThemedColorFilter(@IdRes id: Int, c: TC, night: Boolean) {
    if (Build.VERSION.SDK_INT >= 34) {
        setColorInt(id, "setColorFilter", c.light, c.dark)
    } else {
        setInt(id, "setColorFilter", c.pick(night))
    }
}

/** ShipWidget 主界面用到的固定成对颜色 */
object WC {
    val TEXT_PRIMARY = tc { it.TEXT_PRIMARY }
    val TEXT_SECONDARY = tc { it.TEXT_SECONDARY }
    val TEXT_TIMESTAMP = tc { it.TEXT_TIMESTAMP }
    val MENU_ITEM = tc { it.AREA_MENU_ITEM_TEXT }
    val SEG_ACTIVE_TEXT = tc { it.SEG_ACTIVE_TEXT }
}
