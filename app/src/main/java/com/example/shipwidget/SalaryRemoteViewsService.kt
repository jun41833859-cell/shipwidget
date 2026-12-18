package com.example.shipwidget

import android.content.Intent
import android.widget.RemoteViewsService

/** 「工资」专用列表服务：数据来自 Room（[SalaryDatabase]），与另两个标签的数据源完全分离。 */
class SalaryRemoteViewsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val widgetId = intent.getIntExtra(ShipWidget.EXTRA_WIDGET_ID, -1)
        return SalaryRemoteViewsFactory(applicationContext, widgetId)
    }
}
