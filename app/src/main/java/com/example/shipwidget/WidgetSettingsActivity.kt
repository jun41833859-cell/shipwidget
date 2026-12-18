package com.example.shipwidget

import android.os.Bundle

/**
 * 桌面 widget 顶栏设置图标的落点：透明、无界面的 Activity，只承载设置弹窗。
 * 弹窗全部关闭后自动退出，不会把主程序界面带到前台（独立任务栈，见 AndroidManifest 的 taskAffinity）。
 */
class WidgetSettingsActivity : SettingsDialogHost() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) showSettingsDialog()
    }

    override fun onSettingsDialogsClosed() {
        finish()
    }
}
