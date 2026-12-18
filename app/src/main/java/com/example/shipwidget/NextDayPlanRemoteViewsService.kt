package com.example.shipwidget

import android.content.Intent
import android.widget.RemoteViewsService

/**
 * 「明日计划」专用列表服务。
 *
 * 与「全部」标签的 [ShipRemoteViewsService] 完全分离：
 * 数据来自 [PrefManager.getNextDayPlanResponse]（/DayPlan/Next 的富结构），
 * 渲染用的是「明日计划」专用布局，不复用 widget_row_item.xml。
 */
class NextDayPlanRemoteViewsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val widgetId = intent.getIntExtra(ShipWidget.EXTRA_WIDGET_ID, -1)
        return NextDayPlanRemoteViewsFactory(applicationContext, widgetId)
    }
}
