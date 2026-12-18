package com.example.shipwidget

import android.content.Context
import android.content.res.Configuration

object ThemeUtils {

    /**
     * 返回当前是否为深色模式
     * 兼容 Android 10 以下（始终返回 false = 日间模式）
     */
    fun isDarkMode(context: Context): Boolean {
        val uiMode = context.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }
}
